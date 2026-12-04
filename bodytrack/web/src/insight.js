// What the app reads off the tracked people beyond the points themselves:
// how fast each person moves, the angles of their main joints, and short
// trails behind their hands and feet. Works on drawn poses (BASE_COUNT
// points, STRIDE values each, normalized to the frame).

import { STRIDE } from './skeleton.js';

const VISIBLE = 0.5;
const ASSUMED_HEIGHT_M = 1.7; // for the km/h estimate: an adult of average height
export const TRAIL_MS = 600;
const TRAIL_STEP_MS = 25; // trail points at most this often (drawing cost)
const SEEN_AFTER_MS = 1000;
const HAND_PEAK_MS = 2000;
// Speeds are distance over a short window, not frame to frame: tracking
// jitter never sums to distance, real motion does. Long enough to cancel
// jitter, short enough to follow a sprint that turns every half second.
const BODY_WINDOW_MS = 300;
const HAND_WINDOW_MS = 100;
const HISTORY_MS = 350; // hand speed shown: the peak over this long
// Hands and feet: wrists, ankles (and the hips, for crowds' whole-body paths).
export const TRAIL_POINTS = [15, 16, 27, 28];

const point = (pose, i) => ({ x: pose[i * STRIDE], y: pose[i * STRIDE + 1], v: pose[i * STRIDE + 3] });

/** Mid-hip, and the body's height in frame heights (from the torso). */
function body(pose, aspect) {
  const ls = point(pose, 11), rs = point(pose, 12), lh = point(pose, 23), rh = point(pose, 24);
  const hip = { x: (lh.x + rh.x) / 2, y: (lh.y + rh.y) / 2 };
  const shoulder = { x: (ls.x + rs.x) / 2, y: (ls.y + rs.y) / 2 };
  const torso = Math.hypot((shoulder.x - hip.x) * aspect, shoulder.y - hip.y);
  const ok = Math.min(ls.v, rs.v, lh.v, rh.v) >= VISIBLE && torso > 0.01;
  // Shoulder joints sit at about 0.82 of a person's height and hip joints at
  // 0.53 (Drillis & Contini), so crown to soles is about 3.45 torso lengths.
  return ok ? { hip, height: torso * 3.45 } : null;
}

/** Angle at b (degrees) between b→a and b→c, in the image plane. */
function angle(pose, a, b, c, aspect) {
  const pa = point(pose, a), pb = point(pose, b), pc = point(pose, c);
  if (Math.min(pa.v, pb.v, pc.v) < VISIBLE) return null;
  const ux = (pa.x - pb.x) * aspect, uy = pa.y - pb.y;
  const vx = (pc.x - pb.x) * aspect, vy = pc.y - pb.y;
  const d = Math.hypot(ux, uy) * Math.hypot(vx, vy);
  if (!d) return null;
  return (Math.acos(Math.max(-1, Math.min(1, (ux * vx + uy * vy) / d))) * 180) / Math.PI;
}

/** Main joint angles (degrees; null where not seen) and trunk lean from upright. */
export function jointAngles(pose, aspect) {
  const ls = point(pose, 11), rs = point(pose, 12), lh = point(pose, 23), rh = point(pose, 24);
  let lean = null;
  if (Math.min(ls.v, rs.v, lh.v, rh.v) >= VISIBLE) {
    const dx = ((ls.x + rs.x) / 2 - (lh.x + rh.x) / 2) * aspect;
    const dy = (lh.y + rh.y) / 2 - (ls.y + rs.y) / 2;
    lean = (Math.atan2(Math.abs(dx), dy) * 180) / Math.PI;
  }
  return {
    leftElbow: angle(pose, 11, 13, 15, aspect),
    rightElbow: angle(pose, 12, 14, 16, aspect),
    leftShoulder: angle(pose, 23, 11, 13, aspect),
    rightShoulder: angle(pose, 24, 12, 14, aspect),
    leftHip: angle(pose, 11, 23, 25, aspect),
    rightHip: angle(pose, 12, 24, 26, aspect),
    leftKnee: angle(pose, 23, 25, 27, aspect),
    rightKnee: angle(pose, 24, 26, 28, aspect),
    lean,
  };
}

/** Speed in body heights per second → an estimated km/h. */
export const toKmh = (bodyHeights) => bodyHeights * ASSUMED_HEIGHT_M * 3.6;

/** The history entry closest to `ago` ms before the newest, at least half as old. */
function entryAgo(history, now, ago) {
  let best = null;
  for (const e of history) {
    if (now - e.t < ago / 2) break;
    if (!best || Math.abs(now - e.t - ago) < Math.abs(now - best.t - ago)) best = e;
  }
  return best;
}

/**
 * Per-person speed and trails, fed the drawn people every display frame.
 * Speed is the mid-hip's motion over the last 0.3 s, in the person's own
 * body heights per second (so near and far people compare). Hand speed is
 * the faster wrist's over 0.1 s, kept as a peak over the last two seconds so
 * a punch can be read.
 */
export class Motion {
  constructor() {
    // label -> { id, born, t, speed, hand, history: [{t, hip, hands, height}], peaks: [[t, v]...], trails }
    this.people = new Map();
    this.seen = new Set(); // track ids shown for a second or more since reset
  }

  reset() {
    this.people.clear();
    this.seen.clear();
  }

  update(people, now, aspect, wantTrails) {
    const live = new Set();
    for (const { label, id, pose } of people) {
      live.add(label);
      let p = this.people.get(label);
      if (!p || (id !== undefined && p.id !== id)) {
        // A new person (or a reused label): start from scratch.
        p = { id, born: now, t: now, speed: 0, hand: 0, history: [], peaks: [], trails: TRAIL_POINTS.map(() => []) };
        this.people.set(label, p);
      }
      const b = body(pose, aspect);
      if (b) {
        const frameDt = Math.max(0, now - p.t) / 1000;
        const hands = [15, 16].map((i) => {
          const w = point(pose, i);
          return w.v >= VISIBLE ? { x: w.x, y: w.y } : null;
        });
        const history = p.history;
        history.push({ t: now, hip: b.hip, hands, height: b.height });
        while (now - history[0].t > HISTORY_MS) history.shift();
        const then = entryAgo(history, now, BODY_WINDOW_MS);
        if (then) {
          const dt = (now - then.t) / 1000;
          const height = (b.height + then.height) / 2;
          const moved = Math.hypot((b.hip.x - then.hip.x) * aspect, b.hip.y - then.hip.y) / height / dt;
          p.speed += (1 - Math.exp(-frameDt / 0.2)) * (Math.min(moved, 20) - p.speed);
        }
        const before = entryAgo(history, now, HAND_WINDOW_MS);
        if (before) {
          const dt = (now - before.t) / 1000;
          let hand = 0;
          hands.forEach((w, n) => {
            const last = before.hands[n];
            if (w && last) hand = Math.max(hand, Math.hypot((w.x - last.x) * aspect, w.y - last.y) / b.height / dt);
          });
          p.hand = Math.min(hand, 40);
          // A decreasing run of (time, speed): the front is the window's peak.
          while (p.peaks.length && p.peaks[p.peaks.length - 1][1] <= p.hand) p.peaks.pop();
          p.peaks.push([now, p.hand]);
        }
        while (p.peaks.length && now - p.peaks[0][0] > HAND_PEAK_MS) p.peaks.shift();
        p.t = now;
        // Counted as seen once tracked for a second: a track that breaks and
        // restarts within that doesn't add a person.
        if (now - p.born >= SEEN_AFTER_MS) this.seen.add(id ?? label);
      }
      if (wantTrails) {
        TRAIL_POINTS.forEach((i, n) => {
          const trail = p.trails[n];
          const last = trail[trail.length - 1];
          if (pose[i * STRIDE + 3] < VISIBLE) trail.length = 0;
          else if (!last || now - last[2] >= TRAIL_STEP_MS) trail.push([pose[i * STRIDE], pose[i * STRIDE + 1], now]);
          while (trail.length && now - trail[0][2] > TRAIL_MS) trail.shift();
        });
      }
    }
    for (const [label, p] of this.people) {
      if (!live.has(label) && now - p.t > 1000) this.people.delete(label);
    }
  }

  speedOf(label) {
    return this.people.get(label)?.speed ?? 0;
  }

  /** How long this person has been tracked, ms. */
  trackedFor(label, now) {
    const p = this.people.get(label);
    return p ? now - p.born : 0;
  }

  /** Fastest hand over the last two seconds, body heights per second. */
  handPeakOf(label) {
    return this.people.get(label)?.peaks[0]?.[1] ?? 0;
  }
}
