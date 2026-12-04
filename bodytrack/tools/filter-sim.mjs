// Compares on-screen error of the original app's body filter and the new one.
// usage: [CAMERA_FPS=60] node filter-sim.mjs [model ms] [--search]
// A body moves left-right (still, 1 Hz and 2 Hz sines, a mixed natural sway,
// quick reaches that stop dead, a sprint back and forth at up to ~11 torso
// lengths/s); then the wrist alone throws fast punches (jabs out and back in
// a fifth of a second, the body still); a 30 fps
// camera feeds a model that takes INFER ms per frame and adds Gaussian noise;
// the overlay is drawn at 60 Hz. Error = drawn wrist x vs the true wrist x at
// draw time, in pixels of a 1280-wide frame.
import { PoseFilter, SMOOTHING, TUNING } from '../web/src/filter.js';

const INFER = Number(process.argv.find((a) => /^\d+$/.test(a)) ?? 30);
const CAMERA_FPS = Number(process.env.CAMERA_FPS ?? 30); // e.g. 60 for the Fast motion camera mode
const NOISE = 0.0025;
const W = 1280;
const ASPECT = 16 / 9;

let seed = 7;
const rand = () => ((seed = (seed * 16807) % 2147483647) / 2147483647);
const gauss = () => Math.sqrt(-2 * Math.log(rand() + 1e-12)) * Math.cos(2 * Math.PI * rand());

const smooth = (u) => (u <= 0 ? 0 : u >= 1 ? 1 : u * u * (3 - 2 * u));
function offsetAt(t) {
  // seconds → body x offset
  if (t >= 2 && t < 5) return 0.12 * Math.sin(2 * Math.PI * 1 * (t - 2));
  if (t >= 7 && t < 10) return 0.07 * Math.sin(2 * Math.PI * 2 * (t - 7));
  if (t >= 12 && t < 17) {
    const u = t - 12, fade = Math.min(1, u, 17 - t);
    return fade * (0.08 * Math.sin(2 * Math.PI * 0.4 * u) + 0.04 * Math.sin(2 * Math.PI * 1.1 * u + 1) + 0.02 * Math.sin(2 * Math.PI * 1.9 * u + 2));
  }
  if (t >= 19 && t < 23) {
    // reach out fast, hold, come back fast
    return 0.12 * (smooth((t - 19.5) / 0.3) - smooth((t - 21.5) / 0.3));
  }
  if (t >= 25 && t < 28.6) return 0.35 * Math.sin((2 * Math.PI * (t - 25)) / 1.2); // sprint
  return 0;
}
// The wrist on its own: jabs 0.15 frame widths out in 0.1 s, back in 0.12 s.
function punchAt(t) {
  if (t < 30 || t >= 33) return 0;
  const u = (t - 30) % 0.6;
  return 0.15 * (smooth(u / 0.1) - smooth((u - 0.2) / 0.12));
}
const MOTION = [[2, 5, 'sine 1 Hz'], [7, 10, 'sine 2 Hz'], [12, 17, 'natural sway'], [19, 23, 'quick reach'], [25, 28.6, 'sprint'], [30, 33, 'punches']];
const END = 34.5;
// Still periods count as jitter only once the body has been still for 0.8 s.
function phase(t) {
  for (const [a, b, name] of MOTION) if (t >= a && t < b) return name;
  if (MOTION.some(([, b]) => t >= b && t < b + 0.8)) return null;
  return 'still';
}

// A standing body: 33 points around x = 0.5, torso ~0.3 of frame height.
const BODY = Array.from({ length: 33 }, (_, i) => ({ x: 0.5 + ((i % 7) - 3) * 0.02, y: 0.1 + (i / 33) * 0.8 }));
BODY[11] = { x: 0.46, y: 0.3 }; BODY[12] = { x: 0.54, y: 0.3 };
BODY[23] = { x: 0.47, y: 0.6 }; BODY[24] = { x: 0.53, y: 0.6 };
const WRIST = 15;

function observe(t) {
  const off = offsetAt(t);
  const raw = new Float32Array(33 * 5);
  BODY.forEach((p, i) => raw.set([p.x + off + (i === WRIST ? punchAt(t) : 0) + NOISE * gauss(), p.y + NOISE * gauss(), 0, 0.99, 0.99], i * 5));
  return raw;
}

// ---- original Handtrack Studio 1.2 body filter (ported from the bundle) ----
const Ml = (f, dt) => { const n = 2 * Math.PI * f * dt; return n / (1 + n); };
function origUpdate(prev, raw, ts, seenAt) {
  const pts = Array.from({ length: 33 }, (_, i) => ({ x: raw[i * 5], y: raw[i * 5 + 1], visibility: raw[i * 5 + 3] }));
  const center = [11, 12, 23, 24].reduce((c, i) => ({ x: c.x + pts[i].x / 4, y: c.y + pts[i].y / 4 }), { x: 0, y: 0 });
  if (!prev || Math.hypot(center.x - prev.center.x, center.y - prev.center.y) > 0.23) {
    return { raw: pts, center, timestamp: ts, seenAt, points: pts, speeds: pts.map(() => ({ x: 0, y: 0 })) };
  }
  const s = Math.max(0.001, (ts - prev.timestamp) / 1000);
  const c = Ml(3.5, s);
  const speeds = pts.map((e, n) => {
    const r = prev.raw[n], i = prev.speeds[n];
    return { x: i.x + c * ((e.x - r.x) / s - i.x), y: i.y + c * ((e.y - r.y) / s - i.y) };
  });
  return {
    raw: pts, center, timestamp: ts, seenAt, speeds,
    points: pts.map((e, n) => {
      const r = prev.points[n], i = speeds[n], a = Ml(2.4 + 9 * Math.hypot(i.x, i.y), s);
      return r.visibility < 0.55 && e.visibility >= 0.55 ? e : { x: r.x + a * (e.x - r.x), y: r.y + a * (e.y - r.y), visibility: e.visibility };
    }),
  };
}
function origSample(e, t) {
  if (!e || t - e.seenAt > 115) return null;
  const n = Math.max(0, Math.min(0.026, (t - e.timestamp) / 1000));
  return e.points.map((p, r) => {
    const v = e.speeds[r], sp = Math.hypot(v.x, v.y), k = Math.max(0, sp - 0.07);
    if (k === 0) return p;
    const i = Math.min(n * k * 0.65, 0.018) / sp;
    return { x: p.x + v.x * i, y: p.y + v.y * i };
  });
}

// ---- simulation ----
function run(method) {
  const filter = new PoseFilter(method.tuning ?? TUNING);
  const smoothing = method.smoothingParams ?? SMOOTHING[method.smoothing];
  let orig = null;
  let latest = null; // raw result, no filter
  const events = [];
  // camera frames every 33.3 ms; the worker takes the newest frame when free
  let free = 0;
  const frames = [];
  for (let k = 0; k * (1000 / CAMERA_FPS) < END * 1000; k++) frames.push(k * (1000 / CAMERA_FPS));
  let next = 0;
  while (next < frames.length) {
    let k = next;
    while (k + 1 < frames.length && frames[k + 1] <= free) k++;
    const start = Math.max(free, frames[k]);
    const done = start + INFER + 1; // +1 ms for message hops
    events.push({ frameTime: frames[k], done });
    free = done;
    next = k + 1;
  }
  seed = 7;
  const errs = { still: [] };
  for (const [, , name] of MOTION) errs[name] = [];
  let e = 0;
  for (let T = 500; T < END * 1000; T += 1000 / 60) {
    while (e < events.length && events[e].done <= T) {
      const { frameTime, done } = events[e++];
      const raw = observe(frameTime / 1000);
      latest = raw;
      if (method.kind === 'orig') orig = origUpdate(orig, raw, frameTime, done);
      else filter.update(raw, frameTime, ASPECT, smoothing);
    }
    let x;
    if (method.kind === 'raw') x = latest?.[WRIST * 5];
    else if (method.kind === 'orig') x = origSample(orig, T)?.[WRIST].x;
    else x = filter.sample(T, method.predict)?.[WRIST * 4];
    const p = phase(T / 1000);
    if (x === undefined || !p) continue;
    const truth = BODY[WRIST].x + offsetAt(T / 1000) + punchAt(T / 1000);
    errs[p].push((x - truth) * W);
  }
  const rms = (a) => Math.sqrt(a.reduce((s, v) => s + v * v, 0) / a.length);
  const out = {};
  for (const [k, v] of Object.entries(errs)) out[k] = rms(v);
  out.motion = Math.sqrt(MOTION.reduce((s, [, , n]) => s + out[n] ** 2, 0) / MOTION.length);
  return out;
}

function table(rows) {
  const cols = ['still', ...MOTION.map(([, , n]) => n), 'motion'];
  console.log('method'.padEnd(32) + cols.map((c) => (c === 'still' ? 'jitter (still)' : c === 'motion' ? 'all motion' : c).padStart(15)).join(''));
  for (const [name, r] of rows) console.log(name.padEnd(32) + cols.map((c) => r[c].toFixed(1).padStart(15)).join(''));
}

console.log(`model time ${INFER} ms, ${CAMERA_FPS} fps camera, landmark noise σ=${(NOISE * W).toFixed(1)} px, 60 Hz display`);
console.log('RMS error of the drawn wrist vs where the wrist really is, px of a 1280-wide frame\n');

if (process.argv.includes('--search')) {
  // Best motion error for a given stillness budget (jitter at rest, px).
  const found = [];
  for (const minCutoff of [0.6, 0.9, 1.2, 1.8])
    for (const beta of [2, 4, 6, 8, 12])
      for (const dCutoff of [2, 4, 6, 8])
        for (const velocityCutoff of [6, 8, 12, 16])
          for (const deadzone of [0.2, 0.4, 0.8])
            for (const maxPredictMs of [60, 90, 130])
              for (const maxLimbShift of [0.3, 0.6, 1]) {
              const tuning = { ...TUNING, velocityCutoff, deadzone, deadzoneRamp: 0.6, maxPredictMs, maxLimbShift };
              const r = run({ kind: 'new', predict: true, tuning, smoothingParams: { minCutoff, beta, dCutoff } });
              found.push({ minCutoff, beta, dCutoff, velocityCutoff, deadzone, maxPredictMs, maxLimbShift, ...r });
            }
  const round = (f) => JSON.stringify(Object.fromEntries(Object.entries(f).map(([k, v]) => [k, Math.round(v * 100) / 100])));
  for (const budget of [1.0, 1.2, 1.5, 1.8, 2.2]) {
    const best = found.filter((f) => f.still <= budget).sort((a, b) => a.motion - b.motion).slice(0, 3);
    console.log(`jitter <= ${budget}:`);
    for (const f of best) console.log('  ' + round(f));
  }
} else {
  table([
    ['no filter, no prediction', run({ kind: 'raw' })],
    ['Handtrack Studio 1.2 filter', run({ kind: 'orig' })],
    ['new: light + compensation', run({ kind: 'new', smoothing: 'light', predict: true })],
    ['new: light, no compensation', run({ kind: 'new', smoothing: 'light', predict: false })],
    ['new: strong + compensation', run({ kind: 'new', smoothing: 'strong', predict: true })],
    ['new: off + compensation', run({ kind: 'new', smoothing: 'off', predict: true })],
  ]);
}
