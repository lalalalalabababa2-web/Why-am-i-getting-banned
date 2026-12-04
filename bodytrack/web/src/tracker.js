// Multi-person tracking on top of per-frame poses (MediaPipe, or the crowd
// engine in crowd.js).
//
// The models return poses in no particular order. This keeps an identity for
// each person:
//  - every person (track) predicts where its points should be now;
//  - new poses are matched to tracks by an optimal assignment on a cost made
//    of how far the pose is from the prediction (in torso lengths) and how
//    different its clothing colours are (torso and upper-leg histograms);
//  - a new person is shown only after a second sighting, so one-frame ghost
//    detections never appear;
//  - a person who drops out keeps their slot for LOST_MS and is picked up
//    again by colour and position (re-identification), with the same label;
//  - left/right labels that flip in one frame (a common BlazePose error,
//    mostly legs) are swapped back so limbs don't jump across the body;
//  - two poses on one body (duplicate detections) are merged;
//  - in crowd mode each person is refreshed only a few times a second, and
//    not every part of the frame is scanned each time: the match gates widen
//    with the time since a person's last update, and people in parts that
//    weren't scanned (or too small for that pass) aren't counted as missing.

import { BASE_COUNT, STRIDE } from './skeleton.js';
import { PoseFilter, TUNING } from './filter.js';
import { REGION_BINS } from './appearance.js';

const RAW = 5; // x, y, z, visibility, presence per landmark from the worker
const LOST_MS = 2500; // keep a lost person this long for re-identification
const CONFIRM_HITS = 2;
const INFEASIBLE = 1e6;
const APPEARANCE_WEIGHT = 1.2;
const DUPLICATE = 0.22; // torsos: two poses this close are the same person
const AMBIGUOUS_FIT = 0.35; // torsos: a pose this far from its best track…
const AMBIGUOUS_RATIO = 2; // …and about as far from another is a mix of two people
const APPEARANCE_VETO = 0.25; // clothes this much worse than another person's match: not them
const CLOSE_FIT = 0.3; // torsos: closer than this to the prediction overrides the clothes
const RECENT_MS = 600; // a person lost this recently still counts as being there
const MISSED_HOLD_MS = 450; // longest a person looked for and not found stays drawn
const LOST_APPEARANCE = 0.1; // a lost track's clothes must match within this of the best match
const NO_SPAWN = 0.45; // torsos: a leftover pose this close to a matched one is a fragment

// Points used to compare bodies: nose, shoulders, elbows, wrists, hips, knees, ankles.
const CORE = [0, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28];

// Left/right pairs, in groups that BlazePose tends to flip together.
const SWAP_GROUPS = [
  [[1, 4], [2, 5], [3, 6], [7, 8], [9, 10]], // face
  [[11, 12], [13, 14], [15, 16], [17, 18], [19, 20], [21, 22]], // arms
  [[23, 24], [25, 26], [27, 28], [29, 30], [31, 32]], // legs
];

function torsoScale(raw, stride, aspect) {
  const p = (i, k) => raw[i * stride + k];
  const sx = (p(11, 0) + p(12, 0)) / 2, sy = (p(11, 1) + p(12, 1)) / 2;
  const hx = (p(23, 0) + p(24, 0)) / 2, hy = (p(23, 1) + p(24, 1)) / 2;
  const torso = Math.hypot((sx - hx) * aspect, sy - hy);
  const shoulders = Math.hypot((p(11, 0) - p(12, 0)) * aspect, p(11, 1) - p(12, 1));
  return Math.max(torso, shoulders * 1.4, 0.04);
}

/**
 * How far (torsos) a pose may be from a steady track's prediction, `gap`
 * seconds after its last update: the prediction carries the person's speed,
 * well for half a second (crowd mode at full speed), loosely after that
 * (crowd mode on a slow phone, about one result a second).
 */
function slowGate(gap) {
  return Math.min(3.5, 0.9 + 1.2 * gap + 1.3 * Math.max(0, gap - 0.5));
}

/** Mean distance between two poses over the core points, in torsos. */
function poseDistance(a, aStride, b, bStride, aspect, scale) {
  let sum = 0, weight = 0;
  for (const i of CORE) {
    const w = Math.max(0.15, Math.min(a[i * aStride + 3], b[i * bStride + 3]));
    const d = Math.hypot((a[i * aStride] - b[i * bStride]) * aspect, a[i * aStride + 1] - b[i * bStride + 1]);
    sum += w * d;
    weight += w;
  }
  return sum / weight / scale;
}

/**
 * 1 - Bhattacharyya coefficient of two clothing histograms (0 = same),
 * averaged over the body regions both saw; null when they share none.
 */
function appearanceDistance(a, b) {
  if (!a || !b) return null;
  let sum = 0, regions = 0;
  for (let base = 0; base < a.length; base += REGION_BINS) {
    let bc = 0, ta = 0, tb = 0;
    for (let i = base; i < base + REGION_BINS; i++) {
      bc += Math.sqrt(a[i] * b[i]);
      ta += a[i];
      tb += b[i];
    }
    if (ta < 0.5 || tb < 0.5) continue; // this region wasn't seen
    sum += 1 - Math.min(1, bc / Math.sqrt(ta * tb));
    regions++;
  }
  return regions ? sum / regions : null;
}

/** Blends a new clothing measurement into a track's, region by region. */
function blendAppearance(into, from) {
  for (let base = 0; base < from.length; base += REGION_BINS) {
    let tf = 0, ti = 0;
    for (let i = base; i < base + REGION_BINS; i++) {
      tf += from[i];
      ti += into[i];
    }
    if (tf < 0.5) continue; // not seen this time: keep what we had
    const rate = ti < 0.5 ? 1 : 0.1;
    for (let i = base; i < base + REGION_BINS; i++) into[i] += rate * (from[i] - into[i]);
  }
}

/**
 * Optimal assignment for a rows×cols cost matrix (Hungarian algorithm,
 * shortest augmenting paths). Returns the column for each row, or -1.
 */
function assign(cost, rows, cols) {
  const n = Math.max(rows, cols);
  const c = (i, j) => (i < rows && j < cols ? cost[i][j] : INFEASIBLE);
  const u = new Float64Array(n + 1), v = new Float64Array(n + 1);
  const p = new Int32Array(n + 1), way = new Int32Array(n + 1);
  for (let i = 1; i <= n; i++) {
    p[0] = i;
    let j0 = 0;
    const minv = new Float64Array(n + 1).fill(Infinity);
    const used = new Uint8Array(n + 1);
    do {
      used[j0] = 1;
      const i0 = p[j0];
      let delta = Infinity, j1 = 0;
      for (let j = 1; j <= n; j++) {
        if (used[j]) continue;
        const cur = c(i0 - 1, j - 1) - u[i0] - v[j];
        if (cur < minv[j]) {
          minv[j] = cur;
          way[j] = j0;
        }
        if (minv[j] < delta) {
          delta = minv[j];
          j1 = j;
        }
      }
      for (let j = 0; j <= n; j++) {
        if (used[j]) {
          u[p[j]] += delta;
          v[j] -= delta;
        } else {
          minv[j] -= delta;
        }
      }
      j0 = j1;
    } while (p[j0] !== 0);
    do {
      const j1 = way[j0];
      p[j0] = p[j1];
      j0 = j1;
    } while (j0);
  }
  const result = new Int32Array(rows).fill(-1);
  for (let j = 1; j <= n; j++) {
    const i = p[j] - 1;
    if (i >= 0 && i < rows && j - 1 < cols && cost[i][j - 1] < INFEASIBLE) result[i] = j - 1;
  }
  return result;
}

/**
 * The same optimal assignment, solved separately for each group of tracks
 * and poses linked by feasible pairs: in a crowd most groups are one track
 * and one pose, and the full O(n³) solve over 200 people would be slow.
 */
function assignByGroups(cost, rows, cols) {
  const parent = Array.from({ length: rows + cols }, (_, i) => i);
  const find = (i) => (parent[i] === i ? i : (parent[i] = find(parent[i])));
  for (let i = 0; i < rows; i++) {
    for (let j = 0; j < cols; j++) {
      if (cost[i][j] < INFEASIBLE) parent[find(i)] = find(rows + j);
    }
  }
  const groups = new Map();
  for (let i = 0; i < rows + cols; i++) {
    const root = find(i);
    if (!groups.has(root)) groups.set(root, { rows: [], cols: [] });
    if (i < rows) groups.get(root).rows.push(i);
    else groups.get(root).cols.push(i - rows);
  }
  const result = new Int32Array(rows).fill(-1);
  for (const group of groups.values()) {
    if (!group.rows.length || !group.cols.length) continue;
    const sub = group.rows.map((i) => group.cols.map((j) => cost[i][j]));
    const m = assign(sub, group.rows.length, group.cols.length);
    group.rows.forEach((i, a) => {
      if (m[a] >= 0) result[i] = group.cols[m[a]];
    });
  }
  return result;
}

let serial = 0; // every track gets its own id: labels are reused, ids are not

class Track {
  constructor(label, t, tuning) {
    this.label = label;
    this.id = ++serial;
    this.filter = new PoseFilter(tuning);
    this.hits = 0;
    this.misses = 0;
    this.streak = 0; // results in a row this person was found in
    this.confirmed = false;
    this.lastHit = t;
    this.appearance = null;
    this.expectedPose = new Float32Array(BASE_COUNT * STRIDE);
  }
}

export class PoseTracker {
  /**
   * @param {object} [options]
   * @param {object} [options.tuning] filter tuning (filter.js TUNING)
   * @param {boolean} [options.fixSwaps] undo one-frame left/right flips
   * @param {boolean} [options.appearance] use clothing colours for matching
   * @param {boolean} [options.crowdGuards] skip poses that mix two people
   */
  constructor({ tuning = TUNING, fixSwaps = true, appearance = true, crowdGuards = true } = {}) {
    this.tuning = tuning;
    this.useSwapFix = fixSwaps;
    this.useAppearance = appearance;
    this.useCrowdGuards = crowdGuards;
    this.tracks = [];
    this.maxPeople = 1;
    this.swaps = 0; // left/right flips corrected, for the stats
  }

  reset() {
    this.tracks = [];
  }

  setMaxPeople(n) {
    this.maxPeople = n;
  }

  // Smallest label not used by a living track, so labels stay short (P1, P2…).
  freeLabel() {
    const used = new Set(this.tracks.map((t) => t.label));
    let label = 1;
    while (used.has(label)) label++;
    return label;
  }

  /** Whether this result looked where `track`'s person is, at their size. */
  observed(track, regions) {
    if (!regions) return true;
    const p = track.expectedPose;
    const x = (p[23 * STRIDE] + p[24 * STRIDE]) / 2, y = (p[23 * STRIDE + 1] + p[24 * STRIDE + 1]) / 2;
    const height = track.filter.scale * 3.2; // torso → whole person, roughly
    return regions.some(
      ([x0, y0, x1, y1, smallest = 0, largest = Infinity]) =>
        x >= x0 && x <= x1 && y >= y0 && y <= y1 && height >= smallest && height <= largest,
    );
  }

  /** Swaps left/right groups of `raw` that match the track better swapped. */
  fixSwaps(raw, expected, aspect, scale) {
    for (const group of SWAP_GROUPS) {
      let straight = 0, crossed = 0, weight = 0;
      for (const [l, r] of group) {
        const w = Math.min(raw[l * RAW + 3], raw[r * RAW + 3], expected[l * STRIDE + 3], expected[r * STRIDE + 3]);
        if (w < 0.3) continue;
        const d = (a, b) =>
          Math.hypot((raw[a * RAW] - expected[b * STRIDE]) * aspect, raw[a * RAW + 1] - expected[b * STRIDE + 1]);
        straight += w * (d(l, l) + d(r, r));
        crossed += w * (d(l, r) + d(r, l));
        weight += w;
      }
      if (!weight) continue;
      straight /= weight * scale;
      crossed /= weight * scale;
      if (straight > 0.25 && crossed < straight * 0.45) {
        for (const [l, r] of group) {
          for (let k = 0; k < RAW; k++) {
            const tmp = raw[l * RAW + k];
            raw[l * RAW + k] = raw[r * RAW + k];
            raw[r * RAW + k] = tmp;
          }
        }
        this.swaps++;
      }
    }
  }

  /**
   * @param {Float32Array[]} poses each BASE_COUNT * 5 values from the worker
   * @param {(Float32Array|null)[]} appearances clothing histograms, or nulls
   * @param {number} t frame capture time, ms
   * @param {number} aspect frame width / height
   * @param {object|null} smoothing One Euro settings for the filters
   * @param {number} [arrived] when the result reached the page, ms
   * @param {number[][]|null} [regions] areas scanned for this result, as
   *   [x0, y0, x1, y1, smallest and largest person height found there]
   *   (normalized);
   *   a person outside all of them was not looked for, so is not missed.
   *   null: the whole frame, for everyone.
   */
  update(poses, appearances, t, aspect, smoothing, arrived = t, regions = null) {
    // Drop duplicate poses of one body (keep the more visible one).
    const keep = poses.map(() => true);
    const vis = poses.map((p) => CORE.reduce((s, i) => s + p[i * RAW + 3], 0));
    for (let i = 0; i < poses.length; i++) {
      for (let j = i + 1; j < poses.length; j++) {
        if (!keep[i] || !keep[j]) continue;
        const scale = (torsoScale(poses[i], RAW, aspect) + torsoScale(poses[j], RAW, aspect)) / 2;
        if (poseDistance(poses[i], RAW, poses[j], RAW, aspect, scale) < DUPLICATE) {
          keep[vis[i] >= vis[j] ? j : i] = false;
        }
      }
    }
    const found = poses.map((p, i) => ({ raw: p, appearance: appearances[i] ?? null })).filter((_, i) => keep[i]);

    // How far each pose is from where each track expects its person (in
    // torsos, Infinity outside the track's gate), and how different its
    // clothes look (null when unknown).
    const tracks = this.tracks;
    for (const track of tracks) track.filter.expected(t, track.expectedPose);
    // Cheap first cut for crowds: only compare poses whose hips are within
    // a few torsos of where a track expects its person.
    const hips = (pose, stride) => [(pose[23 * stride] + pose[24 * stride]) / 2, (pose[23 * stride + 1] + pose[24 * stride + 1]) / 2];
    const foundHips = found.map(({ raw }) => hips(raw, RAW));
    const close = tracks.map((track) => {
      const [tx, ty] = hips(track.expectedPose, STRIDE);
      const reach = Math.max(track.filter.scale, 0.04) * 8;
      return foundHips.map(([x, y]) => Math.hypot((x - tx) * aspect, y - ty) < reach);
    });
    const geo = tracks.map((track, k) => {
      const lostFor = Math.max(0, t - track.lastHit) / 1000;
      // Steady tracks must be close to their prediction, which gets less sure
      // the longer since the last update (crowd mode refreshes each person a
      // few times a second). Lost ones can have wandered off (but then their
      // clothes have to match), and people just found again have no speed
      // yet and often a partial first pose.
      const regained = track.confirmed && track.streak < 3;
      const gate = track.misses > 0 ? Math.min(3, 0.9 + 1.5 * lostFor) : Math.max(regained ? 1.4 : 0.9, slowGate(lostFor));
      return found.map(({ raw }, j) => {
        if (!close[k][j]) return Infinity;
        const scale = (track.filter.scale + torsoScale(raw, RAW, aspect)) / 2;
        const d = poseDistance(raw, RAW, track.expectedPose, STRIDE, aspect, Math.max(scale, 0.04));
        return d > gate ? Infinity : d;
      });
    });
    const near = tracks.map((track, k) =>
      found.map(({ raw }, j) => {
        if (!close[k][j] || !track.confirmed || t - track.lastHit > RECENT_MS) return Infinity;
        if (geo[k][j] < Infinity) return geo[k][j];
        const scale = (track.filter.scale + torsoScale(raw, RAW, aspect)) / 2;
        return poseDistance(raw, RAW, track.expectedPose, STRIDE, aspect, Math.max(scale, 0.04));
      }),
    );
    const app = tracks.map((track, k) =>
      found.map(({ appearance }, j) =>
        this.useAppearance && close[k][j] ? appearanceDistance(appearance, track.appearance) : null,
      ),
    );

    // Where two people overlap, MediaPipe sometimes returns one pose made of
    // both (hips of one, shoulders of the other). Such a pose is about as far
    // from both people's predictions (the one behind included, if just
    // hidden) and close to neither: it updates no one and starts no one, and
    // both tracks coast for the frame.
    const ambiguous = found.map((_, j) => {
      if (!this.useCrowdGuards) return false;
      const d = near.map((row) => row[j]).filter((v) => v < 1.5).sort((a, b) => a - b);
      return d.length >= 2 && d[0] > AMBIGUOUS_FIT && d[1] < d[0] * AMBIGUOUS_RATIO;
    });
    // The best clothing match each pose has among known people nearby.
    const bestApp = found.map((_, j) => {
      let best = Infinity;
      tracks.forEach((track, k) => {
        if (track.confirmed && app[k][j] !== null) best = Math.min(best, app[k][j]);
      });
      return best;
    });

    const cost = tracks.map((track, k) =>
      found.map((_, j) => {
        const g = geo[k][j], a = app[k][j];
        if (g === Infinity || ambiguous[j]) return INFEASIBLE;
        if (this.trace) this.trace.push(`${track.label}:${g.toFixed(2)}/${a === null ? '-' : a.toFixed(2)}`);
        if (a !== null) {
          // Someone else's clothes match far better: not this person,
          // unless the pose sits right where this person is expected.
          if (a - bestApp[j] > APPEARANCE_VETO && g > CLOSE_FIT) return INFEASIBLE;
          // A lost track takes only a pose that looks like it, about as well
          // as the pose looks like anyone else known.
          if (track.misses > 0 && g > CLOSE_FIT && a - bestApp[j] > LOST_APPEARANCE) return INFEASIBLE;
          if (track.misses > 0 && g > 0.9 && a > 0.35) return INFEASIBLE;
        }
        return g + (a === null ? 0 : APPEARANCE_WEIGHT * a);
      }),
    );
    const match = assignByGroups(cost, tracks.length, found.length);

    const taken = new Uint8Array(found.length);
    tracks.forEach((track, k) => {
      const j = match[k];
      if (j < 0) {
        if (!this.observed(track, regions)) return; // not looked for this time
        track.misses++;
        track.streak = 0;
        return;
      }
      taken[j] = 1;
      const { raw, appearance } = found[j];
      this.onMatch?.(track, raw, geo[k][j], app[k][j], bestApp[j], t); // debug hook for the simulations
      if (this.useSwapFix && track.confirmed && t - track.lastHit < 250) {
        this.fixSwaps(raw, track.expectedPose, aspect, Math.max(track.filter.scale, 0.04));
      }
      track.filter.update(raw, t, aspect, smoothing, arrived);
      track.hits++;
      track.streak++;
      track.misses = 0;
      track.lastHit = t;
      if (track.hits >= (this.maxPeople === 1 ? 1 : CONFIRM_HITS)) track.confirmed = true;
      if (appearance) {
        if (!track.appearance) track.appearance = Float32Array.from(appearance);
        else blendAppearance(track.appearance, appearance);
      }
    });

    // New people, from leftover poses that aren't a mix of two people or a
    // fragment of someone just matched.
    const matchedPoses = found.filter((_, j) => taken[j]);
    // How often people are being updated (crowd mode: a few times a second).
    const steady = tracks.filter((track) => track.confirmed);
    const typical = steady.length ? steady.reduce((s, track) => s + track.filter.interval, 0) / steady.length : 33;
    found.forEach(({ raw, appearance }, j) => {
      if (taken[j] || ambiguous[j]) return;
      const fragment = this.useCrowdGuards && matchedPoses.some(({ raw: other }) => {
        const scale = (torsoScale(raw, RAW, aspect) + torsoScale(other, RAW, aspect)) / 2;
        return poseDistance(raw, RAW, other, RAW, aspect, scale) < NO_SPAWN;
      });
      if (fragment) return;
      const track = new Track(this.freeLabel(), t, this.tuning);
      track.filter.update(raw, t, aspect, smoothing, arrived);
      track.filter.interval = typical; // until it has its own
      track.hits = 1;
      track.streak = 1;
      track.confirmed = this.maxPeople === 1;
      track.appearance = appearance ? Float32Array.from(appearance) : null;
      tracks.push(track);
    });

    // Forget unconfirmed one-offs at once, lost people after LOST_MS, and
    // the longest-lost ones when there are too many.
    this.tracks = tracks.filter((track) => (track.confirmed ? t - track.lastHit < LOST_MS : track.misses === 0));
    const limit = this.maxPeople * 2 + 1;
    if (this.tracks.length > limit) {
      this.tracks.sort((a, b) => b.lastHit - a.lastHit);
      this.tracks.length = limit;
    }
  }

  /** People to draw at time `now`: [{ label, id, pose }] (pose: BASE_COUNT * 4). */
  sample(now, predict) {
    const out = [];
    for (const track of this.tracks) {
      if (!track.confirmed) continue;
      // Looked for and not found: fade out sooner than someone just between
      // updates (crowd mode), the guess is getting worse.
      if (track.misses > 0 && now - track.filter.arrived > MISSED_HOLD_MS) continue;
      const pose = track.filter.sample(now, predict);
      if (pose) out.push({ label: track.label, id: track.id, pose });
    }
    out.sort((a, b) => a.label - b.label);
    return out;
  }
}
