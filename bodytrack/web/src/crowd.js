// Crowd engine: RTMO-t (one-stage multi-person pose, OpenMMLab, Apache-2.0).
// One model pass finds every person in its input, so the cost does not grow
// with the number of people. Small people need more pixels than a whole-frame
// pass gives them, so the frame is also scanned in tiles, as a pyramid sized
// to who is where: 4×2 tiles where people are mid-sized, 6×3 tiles where they
// are small, plus a couple of tiles each round to discover newcomers. A few
// passes run per frame, as one batch.
//
// Pure functions, shared by the worker and the Node simulations.

export const CROWD_SIZE = 416; // model input, square
export const RAW = 5; // per landmark: x, y, z, visibility, presence (like MediaPipe)
const BASE = 33;
const BOX_MIN = 0.3; // detection score to keep a person
const POINT_MIN = 0.3; // keypoint score that counts as seen
const EDGE = 0.012; // fraction of a tile: boxes this close to an inner edge are cut off
const MIN_KEEP = 0.75; // of CROWD_MIN_PX: smaller boxes are left to a finer tile

/** An nx × ny grid of overlapping tiles over the frame, in frame pixels. */
export function grid(width, height, nx, ny, overlap = 1.25) {
  const tw = Math.min(width, Math.round((width / nx) * overlap));
  const th = Math.min(height, Math.round((height / ny) * overlap));
  const tiles = [];
  for (let iy = 0; iy < ny; iy++) {
    for (let ix = 0; ix < nx; ix++) {
      const x = nx > 1 ? Math.round(((width - tw) * ix) / (nx - 1)) : 0;
      const y = ny > 1 ? Math.round(((height - th) * iy) / (ny - 1)) : 0;
      tiles.push({ x, y, w: tw, h: th, full: false });
    }
  }
  return tiles;
}

/** RGBA pixels (CROWD_SIZE²) into slot `slot` of a [B,3,S,S] input, BGR, 0–255. */
export function writeInput(pixels, input, slot) {
  const n = CROWD_SIZE * CROWD_SIZE;
  const base = slot * 3 * n;
  for (let i = 0, k = 0; i < n; i++, k += 4) {
    input[base + i] = pixels[k + 2];
    input[base + n + i] = pixels[k + 1];
    input[base + 2 * n + i] = pixels[k];
  }
}

// COCO-17 (RTMO) to the 33-point MediaPipe layout the rest of the app uses.
const FROM_COCO = { 0: 0, 2: 1, 5: 2, 7: 3, 8: 4, 11: 5, 12: 6, 13: 7, 14: 8, 15: 9, 16: 10, 23: 11, 24: 12, 25: 13, 26: 14, 27: 15, 28: 16 };

/**
 * Fills `out` (33 × RAW, normalized to the frame) from one COCO pose `k`
 * (17 × [x, y, score] in frame pixels). Eyes' inner/outer corners and the
 * mouth are placed from the eyes and nose; hands and feet are not detected
 * by the model and are left hidden.
 */
export function cocoTo33(k, width, height, out) {
  out.fill(0);
  const set = (i, x, y, v) => {
    out[i * RAW] = x / width;
    out[i * RAW + 1] = y / height;
    out[i * RAW + 3] = v;
    out[i * RAW + 4] = v;
  };
  for (const [to, from] of Object.entries(FROM_COCO)) set(Number(to), k[from * 3], k[from * 3 + 1], k[from * 3 + 2]);
  const lx = k[3], ly = k[4], rx = k[6], ry = k[7];
  const ev = Math.min(k[5], k[8]);
  set(1, lx + 0.3 * (rx - lx), ly + 0.3 * (ry - ly), ev); // left eye inner
  set(3, lx - 0.3 * (rx - lx), ly - 0.3 * (ry - ly), ev); // left eye outer
  set(4, rx + 0.3 * (lx - rx), ry + 0.3 * (ly - ry), ev); // right eye inner
  set(6, rx - 0.3 * (lx - rx), ry - 0.3 * (ly - ry), ev); // right eye outer
  // Mouth corners: below the nose by 0.45 of the eyes-to-nose drop.
  const ex = (lx + rx) / 2, ey = (ly + ry) / 2, nx = k[0], ny = k[1];
  const mx = nx + 0.45 * (nx - ex), my = ny + 0.45 * (ny - ey);
  const mv = Math.min(ev, k[2]);
  set(9, mx + 0.25 * (lx - rx), my + 0.25 * (ly - ry), mv);
  set(10, mx - 0.25 * (lx - rx), my - 0.25 * (ly - ry), mv);
  // Hands and feet: at the wrist/ankle, hidden.
  for (const [i, from] of [[17, 15], [19, 15], [21, 15], [18, 16], [20, 16], [22, 16], [29, 27], [31, 27], [30, 28], [32, 28]]) {
    out[i * RAW] = out[from * RAW];
    out[i * RAW + 1] = out[from * RAW + 1];
  }
}

function iou(a, b) {
  const w = Math.min(a[2], b[2]) - Math.max(a[0], b[0]);
  const h = Math.min(a[3], b[3]) - Math.max(a[1], b[1]);
  if (w <= 0 || h <= 0) return 0;
  const inter = w * h;
  return inter / ((a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter);
}

/** Mean distance of the keypoints both poses see, over the taller box height. */
function keypointGap(a, b) {
  let sum = 0, n = 0;
  for (let i = 0; i < 17; i++) {
    if (a.k[i * 3 + 2] < POINT_MIN || b.k[i * 3 + 2] < POINT_MIN) continue;
    sum += Math.hypot(a.k[i * 3] - b.k[i * 3], a.k[i * 3 + 1] - b.k[i * 3 + 1]);
    n++;
  }
  if (n < 3) return Infinity;
  return sum / n / Math.max(a.box[3] - a.box[1], b.box[3] - b.box[1], 1);
}

/**
 * Model outputs → people, in frame coordinates, duplicates across tiles
 * merged. `dets` [B, N, 5] (x0, y0, x1, y1, score in input px), `kps`
 * [B, N, 17, 3]. Returns [{ raw: Float32Array(33 × RAW), score, box }].
 */
export function decode(dets, kps, batch, perImage, tiles, width, height) {
  const found = [];
  for (let b = 0; b < batch; b++) {
    const tile = tiles[b];
    const sx = tile.w / CROWD_SIZE, sy = tile.h / CROWD_SIZE;
    for (let n = 0; n < perImage; n++) {
      const d = (b * perImage + n) * 5;
      const score = dets[d + 4];
      if (!(score >= BOX_MIN)) continue;
      const box = [dets[d] * sx + tile.x, dets[d + 1] * sy + tile.y, dets[d + 2] * sx + tile.x, dets[d + 3] * sy + tile.y];
      // Too small for this pass to place reliably: a finer tile covers them.
      if ((box[3] - box[1]) / sy < CROWD_MIN_PX * MIN_KEEP) continue;
      if (!tile.full) {
        // Cut off by an inner tile edge: the neighbouring tile or the whole
        // frame has this person whole.
        const ex = EDGE * tile.w, ey = EDGE * tile.h;
        if ((box[0] < tile.x + ex && tile.x > 0) || (box[1] < tile.y + ey && tile.y > 0)) continue;
        if ((box[2] > tile.x + tile.w - ex && tile.x + tile.w < width) || (box[3] > tile.y + tile.h - ey && tile.y + tile.h < height)) continue;
      }
      const k = new Float32Array(17 * 3);
      for (let i = 0; i < 17; i++) {
        const p = ((b * perImage + n) * 17 + i) * 3;
        k[i * 3] = kps[p] * sx + tile.x;
        k[i * 3 + 1] = kps[p + 1] * sy + tile.y;
        k[i * 3 + 2] = kps[p + 2];
      }
      // A small person is placed better by a tile (more pixels) than by the
      // whole frame; prefer the finer pass when the two disagree.
      const scale = Math.min(sx, sy);
      found.push({ k, box, score, rank: score - 0.1 * scale * (tile.full ? 1 : 0) });
    }
  }
  found.sort((a, b) => b.rank - a.rank);
  const kept = [];
  for (const p of found) {
    if (kept.some((q) => iou(p.box, q.box) > 0.6 || keypointGap(p, q) < 0.08)) continue;
    kept.push(p);
  }
  return kept.map(({ k, box, score }) => {
    const raw = new Float32Array(BASE * RAW);
    cocoTo33(k, width, height, raw);
    return { raw, score, box };
  });
}

export const CROWD_MIN_PX = 90; // people shorter than this in the model input are not found
const CROWD_SURE_PX = 125; // people this tall are found nearly always; not finding them means something

// Which tiles a person belongs to, by their height as a fraction of the frame:
// a person is found best at roughly a third of the model input's height.
const MID = 0.55; // shorter than this: a 4×2 tile
const SMALL = 0.3; // shorter than this: a 6×3 tile

/**
 * Which regions to scan for each frame. Every frame: the whole frame, plus up
 * to `tilesPerFrame` tiles from this round's list. A round's list is built
 * from where the previous round found people (each in the tile that suits
 * their size) plus two discovery tiles, one of each grid, taken in turns, so
 * newcomers anywhere are found within a few rounds.
 */
export class CrowdSchedule {
  /** @param {number} [tilesPerFrame] tiles besides the whole frame per frame */
  constructor(tilesPerFrame = 3) {
    this.tilesPerFrame = tilesPerFrame;
    this.reset();
  }

  reset() {
    this.queue = [];
    this.found = [];
    this.last = [];
    this.explore = 0;
    this.size = '';
  }

  plan(width, height) {
    const size = `${width}x${height}`;
    if (size !== this.size) {
      this.size = size;
      this.mid = grid(width, height, 4, 2);
      this.small = grid(width, height, 6, 3);
    }
    const marked = new Set();
    const home = (tiles, cx, cy) => {
      // the tile whose centre is nearest, among those holding the point
      let best = null, bestD = Infinity;
      for (const t of tiles) {
        if (cx < t.x || cx > t.x + t.w || cy < t.y || cy > t.y + t.h) continue;
        const d = Math.hypot(cx - (t.x + t.w / 2), cy - (t.y + t.h / 2));
        if (d < bestD) {
          bestD = d;
          best = t;
        }
      }
      return best;
    };
    for (const { box } of this.last) {
      const h = (box[3] - box[1]) / height;
      const cx = (box[0] + box[2]) / 2, cy = (box[1] + box[3]) / 2;
      if (h < SMALL) marked.add(home(this.small, cx, cy));
      else if (h < MID) marked.add(home(this.mid, cx, cy));
    }
    marked.delete(null);
    this.explore++;
    marked.add(this.mid[this.explore % this.mid.length]);
    marked.add(this.small[(this.explore * 7) % this.small.length]);
    this.queue = [...marked];
  }

  tiles(width, height) {
    if (!this.queue.length) this.plan(width, height);
    const take = this.queue.splice(0, this.tilesPerFrame);
    return [{ x: 0, y: 0, w: width, h: height, full: true }, ...take];
  }

  /** Call with what this frame's passes found. */
  after(people) {
    for (const p of people) if (this.found.length < 600) this.found.push({ box: p.box });
    if (this.queue.length) return;
    this.last = this.found; // the round is done
    this.found = [];
  }
}

/**
 * Where a person of a given size would have been found by these tiles:
 * [x0, y0, x1, y1, smallest height, largest height], normalized (for
 * PoseTracker.update).
 */
export function scannedRegions(tiles, width, height) {
  return tiles.map((t) => [
    t.x / width, t.y / height, (t.x + t.w) / width, (t.y + t.h) / height,
    ((CROWD_SURE_PX / CROWD_SIZE) * t.h) / height, // smaller people are not found reliably
    t.full ? Infinity : (0.85 * t.h) / height, // bigger ones are cut by the tile edges
  ]);
}
