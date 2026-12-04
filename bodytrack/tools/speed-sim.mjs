// usage: node tools/speed-sim.mjs SCENES_DIR/fast.json [results per s] [jitter]
// Feeds a scene's ground truth through Motion (insight.js) the way the app
// does: results at `rate` per second, held between results, drawn at 60 Hz,
// with optional jitter (fraction of body height). Compares the speed shown
// to the true mid-hip speed over the same span.
import { readFileSync } from 'node:fs';
import { Motion, toKmh } from '../web/src/insight.js';
import { STRIDE } from '../web/src/skeleton.js';

const [scene, rate = '30', jitter = '0'] = process.argv.slice(2);
const d = JSON.parse(readFileSync(scene, 'utf8'));
const { width: W, height: H, fps } = d;
const MAP = { 5: 11, 6: 12, 11: 23, 12: 24, 9: 15, 10: 16, 7: 13, 8: 14, 13: 25, 14: 26, 15: 27, 16: 28 };
let seed = 7;
const rand = () => ((seed = (seed * 16807) % 2147483647) / 2147483647);
const gauss = () => Math.sqrt(-2 * Math.log(rand() + 1e-12)) * Math.cos(2 * Math.PI * rand());
const motion = new Motion();
const shown = new Map(), truth = new Map();
const duration = d.frames.length / fps;
let held = null, nextResult = 0;
for (let t = 0; t < duration * 3; t += 1 / 60) {
  const f = Math.floor((t * fps) % d.frames.length);
  if (t >= nextResult) {
    nextResult += 1 / Number(rate);
    held = d.frames[f].map((p) => {
      const pose = new Float32Array(33 * STRIDE);
      const sd = Number(jitter) * p.h;
      for (const [c, b] of Object.entries(MAP)) {
        const [x, y, v] = p.kp[c];
        pose[b * STRIDE] = (x + sd * gauss()) / W;
        pose[b * STRIDE + 1] = (y + sd * gauss()) / H;
        pose[b * STRIDE + 3] = v ? 1 : 0;
        if (b >= 23 || b <= 12) pose[b * STRIDE + 3] = 1; // hips/shoulders always visible
      }
      return { label: p.id + 1, id: p.id + 1, pose };
    });
  }
  motion.update(held, t * 1000, W / H, false);
  if (t > duration) for (const p of held) {
    (shown.get(p.id) ?? shown.set(p.id, []).get(p.id)).push(motion.speedOf(p.label));
  }
}
// True speed per person: mean over the loop of |Δhip| / h.
const prev = new Map();
for (const frame of d.frames) for (const p of frame) {
  const hip = [(p.kp[11][0] + p.kp[12][0]) / 2, (p.kp[11][1] + p.kp[12][1]) / 2];
  const q = prev.get(p.id);
  if (q) (truth.get(p.id + 1) ?? truth.set(p.id + 1, []).get(p.id + 1)).push(Math.hypot(hip[0] - q[0], hip[1] - q[1]) * fps / p.h);
  prev.set(p.id, hip);
}
const mean = (a) => a.reduce((s, v) => s + v, 0) / a.length;
let errs = [];
for (const [id, v] of shown) {
  const tv = mean(truth.get(id)), sv = mean(v);
  errs.push(Math.abs(toKmh(sv) - toKmh(tv)));
  console.log(`P${id}: true ${toKmh(tv).toFixed(1)} km/h, shown ${toKmh(sv).toFixed(1)} km/h`);
}
console.log(`mean |error| ${mean(errs).toFixed(2)} km/h  (results ${rate}/s, jitter ${jitter})`);
