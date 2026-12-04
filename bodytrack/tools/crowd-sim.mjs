// Crowd engine, end to end, on rendered scenes with exact ground truth
// (tools/scenes.py): the app's own tiling, decoding, clothing colours,
// tracker and filters, with the real RTMO-t model (ONNX Runtime for Node).
//
// usage: node tools/crowd-sim.mjs SCENES_DIR [scene ...]
//          [--every N]    use every Nth camera frame (2 = 15 results/s, default)
//          [--threads N]  ONNX Runtime CPU threads (default 4)
//          [--tiles N]    tiles per frame besides the whole frame (default 3, as the app)
//          [--model FILE] default web/public/models/rtmo-t.onnx
//          [--oracle]     detections from the ground truth instead of the
//                         model (tests the tracker alone, same tile coverage)
//          [--no-light]   don't brighten dim frames (light.js) as the app does
//
// Per scene: how many visible people are drawn (recall), drawn skeletons
// that are no one (ghosts), keypoint error as % of the person's height,
// label changes per person per minute, and lasting (≥ 0.3 s) label changes
// split in two: swaps (the new label was someone else's: identities mixed)
// and restarts (a brand-new label: the person was dropped and found again).
// Then time per result.
import { createRequire } from 'node:module';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { readFrames, resizeRegion, resizeImage } from './lib/image.mjs';
import { CROWD_SIZE, CrowdSchedule, cocoTo33, decode, scannedRegions, writeInput } from '../web/src/crowd.js';
import { measureAppearance, APPEARANCE_SIZE } from '../web/src/appearance.js';
import { PoseTracker } from '../web/src/tracker.js';
import { SMOOTHING } from '../web/src/filter.js';
import { STRIDE } from '../web/src/skeleton.js';
import { LIGHT_W, applyBoost, lightBoost, measureLight } from '../web/src/light.js';

const here = fileURLToPath(new URL('.', import.meta.url));
const require = createRequire(new URL('../web/package.json', import.meta.url));
const ort = require('onnxruntime-node');

const args = process.argv.slice(2);
const option = (name, fallback) => {
  const i = args.indexOf(name);
  if (i < 0) return fallback;
  const value = args[i + 1];
  args.splice(i, 2);
  return value;
};
const every = Number(option('--every', 2));
const threads = Number(option('--threads', 4));
const perFrame = Number(option('--tiles', 3));
const oracle = args.includes('--oracle') && Boolean(args.splice(args.indexOf('--oracle'), 1));
const noLight = args.includes('--no-light') && Boolean(args.splice(args.indexOf('--no-light'), 1));
const modelFile = option('--model', `${here}../web/public/models/rtmo-t.onnx`);
const [dir, ...picked] = args;
const scenes = picked.length ? picked : ['few', 'crowd100', 'blocking', 'sun', 'half', 'everything'];

const COCO_FROM_BP = [0, 2, 5, 7, 8, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28];
const LATENCY_MS = 66; // result shown two camera frames after capture
const MATCH = 0.15; // mean keypoint distance, in person heights, to count as the same person

const session = await ort.InferenceSession.create(modelFile, { intraOpNumThreads: threads, graphOptimizationLevel: 'all' });

function greedyMatch(cost, limit) {
  const pairs = [];
  cost.forEach((row, i) => row.forEach((c, j) => c < limit && pairs.push([c, i, j])));
  pairs.sort((a, b) => a[0] - b[0]);
  const rows = new Map(), cols = new Set();
  for (const [, i, j] of pairs) {
    if (rows.has(i) || cols.has(j)) continue;
    rows.set(i, j);
    cols.add(j);
  }
  return rows;
}

/** Mean distance over the person's seen keypoints / height; poses in frame px. */
function distance(truth, points, stride, width, height) {
  let sum = 0, n = 0;
  truth.kp.forEach(([x, y, seen], c) => {
    if (!seen) return;
    const i = COCO_FROM_BP[c];
    sum += Math.hypot(points[i * stride] * width - x, points[i * stride + 1] * height - y);
    n++;
  });
  return n ? sum / n / truth.h : Infinity;
}

// Perfect detections of the people a pass could see: whole inside a scanned
// tile, big enough for it, with ≥ 6 keypoints showing; 0.5% height noise.
let noiseSeed = 1;
const noise = () => {
  noiseSeed = (noiseSeed * 16807) % 2147483647;
  return noiseSeed / 2147483647 - 0.5;
};
function oracleDetect(frame, tiles, width, height) {
  const out = [];
  for (const p of frame) {
    const seen = p.kp.filter((k) => k[2]);
    if (seen.length < 6) continue;
    const xs = p.kp.map((k) => k[0]), ys = p.kp.map((k) => k[1]);
    const box = [Math.min(...xs), Math.min(...ys) - 0.1 * p.h, Math.max(...xs), Math.max(...ys)];
    const hit = tiles.some((t) => {
      const inside = box[0] >= t.x && box[2] <= t.x + t.w && box[1] >= t.y && box[3] <= t.y + t.h;
      return (t.full || inside) && p.h * (CROWD_SIZE / t.h) >= 60;
    });
    if (!hit) continue;
    const k = new Float32Array(17 * 3);
    p.kp.forEach(([x, y, v], c) => k.set([x + noise() * 0.01 * p.h, y + noise() * 0.01 * p.h, v ? 0.9 : 0.2], c * 3));
    const raw = new Float32Array(33 * 5);
    cocoTo33(k, width, height, raw);
    out.push({ raw, box, score: 0.9 });
  }
  return out;
}

async function runScene(name) {
  const truth = JSON.parse(readFileSync(`${dir}/${name}.json`, 'utf8'));
  const { width, height, fps } = truth;
  const schedule = new CrowdSchedule(perFrame);
  const tracker = new PoseTracker();
  tracker.setMaxPeople(200);
  const stats = { boost: 0, visible: 0, drawn: 0, matched: 0, ghosts: 0, detected: 0, err: 0, errN: 0, ms: 0, results: 0, passes: 0 };
  const labelOf = new Map(); // truth id -> { last, stable, candidate, run }
  const owner = new Map(); // label -> truth id it was first drawn on
  let switches = 0, swaps = 0, restarts = 0;
  const hold = Math.max(2, Math.round((0.3 * fps) / every));
  let f = -1;
  for await (const rgba of readFrames(`${dir}/${name}.mjpeg`, width, height)) {
    f++;
    if (f % every) continue;
    const t = (f * 1000) / fps;
    const started = performance.now();
    const tiles = schedule.tiles(width, height);
    const boost = noLight ? null : lightBoost(measureLight(resizeImage(rgba, width, height, LIGHT_W).data));
    stats.boost += boost ? boost.gain : 1;
    const input = new Float32Array(tiles.length * 3 * CROWD_SIZE * CROWD_SIZE);
    tiles.forEach((tile, slot) => writeInput(applyBoost(resizeRegion(rgba, width, height, tile, CROWD_SIZE), boost), input, slot));
    const people = oracle
      ? oracleDetect(truth.frames[f], tiles, width, height)
      : await (async () => {
          const out = await session.run({ input: new ort.Tensor('float32', input, [tiles.length, 3, CROWD_SIZE, CROWD_SIZE]) });
          return decode(out.dets.data, out.keypoints.data, tiles.length, out.dets.dims[1], tiles, width, height);
        })();
    schedule.after(people);
    const small = resizeImage(rgba, width, height, 480);
    applyBoost(small.data, boost);
    const looks = measureAppearance(small.data, small.width, small.height, people.map((p) => p.raw));
    tracker.update(
      people.map((p) => p.raw),
      people.map((_, n) => looks.subarray(n * APPEARANCE_SIZE, (n + 1) * APPEARANCE_SIZE)),
      t, width / height, SMOOTHING.light, t + LATENCY_MS, scannedRegions(tiles, width, height),
    );
    stats.ms += performance.now() - started;
    stats.passes += tiles.length;
    stats.results++;

    // Score what is on screen when this result shows, against that frame.
    const shownFrame = Math.min(truth.frames.length - 1, f + Math.round((LATENCY_MS * fps) / 1000));
    const gt = truth.frames[shownFrame];
    const drawn = tracker.sample(t + LATENCY_MS, true).map(({ label, pose }) => ({ label, pose: Float32Array.from(pose) }));
    const visible = gt.filter((p) => p.kp.filter((k) => k[2]).length >= 6);
    const hidden = gt.filter((p) => !visible.includes(p));
    const cost = visible.map((p) => drawn.map((d) => distance(p, d.pose, STRIDE, width, height)));
    const match = greedyMatch(cost, MATCH);
    // Raw detections, before tracking, for comparison.
    const rawCost = visible.map((p) => people.map((d) => distance(p, d.raw, 5, width, height)));
    stats.detected += greedyMatch(rawCost, MATCH).size;
    stats.visible += visible.length;
    stats.drawn += drawn.length;
    stats.matched += match.size;
    const used = new Set(match.values());
    drawn.forEach((d, j) => {
      if (used.has(j)) return;
      // A skeleton kept on someone who is hidden right now isn't a ghost.
      const onHidden = hidden.some((p) => {
        const allKp = { ...p, kp: p.kp.map(([x, y]) => [x, y, 1]) };
        return distance(allKp, d.pose, STRIDE, width, height) < 0.3;
      });
      if (!onHidden) stats.ghosts++;
    });
    for (const [i, j] of match) {
      stats.err += cost[i][j];
      stats.errN++;
      const id = visible[i].id;
      const label = drawn[j].label;
      if (!owner.has(label)) owner.set(label, id);
      const s = labelOf.get(id) ?? { last: null, stable: null, candidate: null, run: 0 };
      if (s.last !== null && s.last !== label) switches++;
      s.last = label;
      s.run = s.candidate === label ? s.run + 1 : 1;
      s.candidate = label;
      if (s.run >= hold && s.stable !== label) {
        if (s.stable !== null) {
          if (owner.get(label) === id) restarts++;
          else swaps++;
        }
        s.stable = label;
      }
      labelOf.set(id, s);
    }
  }
  const n = stats.results;
  return {
    people: truth.frames[0].length,
    visible: stats.visible / n,
    recall: (100 * stats.matched) / stats.visible,
    detected: (100 * stats.detected) / stats.visible,
    ghosts: stats.ghosts / n,
    err: (100 * stats.err) / Math.max(1, stats.errN),
    switches: (switches / Math.max(1, labelOf.size)) * (60 / ((n * every) / fps)),
    swaps,
    restarts,
    tracked: labelOf.size,
    ms: stats.ms / n,
    passes: stats.passes / n,
    boost: stats.boost / n,
  };
}

console.log(`RTMO-t crowd engine, ${fps(every)} results/s, ONNX Runtime CPU ${threads} thread(s)\n`);
function fps(e) {
  return Math.round(30 / e);
}
const cols = [
  ['people', 'people', 0], ['visible', 'visible', 0], ['detected', 'found raw %', 1], ['recall', 'drawn %', 1],
  ['ghosts', 'ghosts/frame', 2], ['err', 'kp err %h', 1], ['switches', 'ID chg/p/min', 2], ['swaps', 'swaps', 0], ['restarts', 'restarts', 0],
  ['passes', 'passes', 1], ['boost', 'brighten ×', 2], ['ms', 'ms/result', 0],
];
console.log('scene'.padEnd(12) + cols.map(([, h]) => h.padStart(14)).join(''));
for (const name of scenes) {
  const r = await runScene(name);
  console.log(name.padEnd(12) + cols.map(([k, , d]) => r[k].toFixed(d).padStart(14)).join(''));
}
