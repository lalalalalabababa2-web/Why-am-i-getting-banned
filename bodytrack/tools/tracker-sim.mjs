// Multi-person tracking under the failures MediaPipe really produces.
// usage: node tracker-sim.mjs [seconds]
//
// Three people: A and B walk back and forth and cross in front of each other
// every 3 s (the one behind is mostly missed while they overlap), C stands at
// the side. The fake detector adds landmark noise, one-point glitches, legs
// with left/right flipped for a frame, one-frame ghost bodies, duplicate
// poses of one body, random dropouts, and shuffles its output order. While A
// and B overlap it sometimes returns one pose made of both (A's upper body on
// legs halfway to B's), as MediaPipe does, instead of A's.
// Compared: drawing MediaPipe's poses by output index (what a plain
// multi-pose app does), and the tracker with each of its parts switched off.
import { DEMO_POSE, STRIDE } from '../web/src/skeleton.js';
import { SMOOTHING, TUNING } from '../web/src/filter.js';
import { PoseTracker } from '../web/src/tracker.js';
import { PoseFilter } from '../web/src/filter.js';

const SECONDS = Number(process.argv[2] ?? 30);
const FPS = 30;
const ASPECT = 16 / 9;
const W = 1280;
const NOISE = 0.0025;
const LOOK = 40;

let seed = 1;
const rand = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
const gauss = () => Math.sqrt(-2 * Math.log(rand() + 1e-12)) * Math.cos(2 * Math.PI * rand());

// Demo pose relative to mid-hip, in frame-height units.
const hipX = (DEMO_POSE[23 * STRIDE] + DEMO_POSE[24 * STRIDE]) / 2;
const hipY = (DEMO_POSE[23 * STRIDE + 1] + DEMO_POSE[24 * STRIDE + 1]) / 2;
const TEMPLATE = Array.from({ length: 33 }, (_, i) => ({
  x: (DEMO_POSE[i * STRIDE] - hipX) * (941 / 1672) * 1.0,
  y: DEMO_POSE[i * STRIDE + 1] - hipY,
}));

function look() {
  const h = Array.from({ length: LOOK }, () => (rand() < 0.25 ? rand() : 0));
  const sum = h.reduce((a, b) => a + b, 0) || 1;
  return h.map((v) => v / sum);
}

const PEOPLE = [
  { name: 'A', look: look(), at: (t) => ({ x: 0.5 + 0.28 * Math.sin((2 * Math.PI * t) / 6), y: 0.55, s: 0.62, front: true }) },
  { name: 'B', look: look(), at: (t) => ({ x: 0.5 - 0.28 * Math.sin((2 * Math.PI * t) / 6), y: 0.57, s: 0.6, front: false }) },
  { name: 'C', look: look(), at: () => ({ x: 0.88, y: 0.5, s: 0.45, front: true }) },
];

// True pose of a person at time t: template placed, scaled, arms swinging.
function truth(person, t) {
  const { x, y, s } = person.at(t);
  const swing = 0.08 * Math.sin(2 * Math.PI * 1.3 * t + person.name.charCodeAt(0));
  return TEMPLATE.map((p, i) => {
    let px = p.x * s, py = p.y * s;
    if ([13, 15, 17, 19, 21].includes(i)) px += swing * s * (i === 13 ? 0.5 : 1);
    if ([14, 16, 18, 20, 22].includes(i)) px -= swing * s * (i === 14 ? 0.5 : 1);
    return { x: x + px / ASPECT, y: y + py };
  });
}

function toRaw(points, noise = NOISE) {
  const raw = new Float32Array(33 * 5);
  points.forEach((p, i) => raw.set([p.x + noise * gauss(), p.y + noise * gauss(), 0, 0.98, 0.98], i * 5));
  return raw;
}

function noisyLook(base) {
  const h = base.map((v) => Math.max(0, v + 0.01 * gauss()));
  const sum = h.reduce((a, b) => a + b, 0) || 1;
  return Float32Array.from(h.map((v) => v / sum));
}

const LEGS = [[23, 24], [25, 26], [27, 28], [29, 30], [31, 32]];

// One frame of fake detector output.
function detect(t, order) {
  const out = [];
  const truths = PEOPLE.map((p) => truth(p, t));
  const overlap = Math.abs(PEOPLE[0].at(t).x - PEOPLE[1].at(t).x) < 0.09;
  PEOPLE.forEach((person, k) => {
    if (rand() < 0.03) return; // dropout
    if (overlap && !person.at(t).front && rand() < 0.85) return; // hidden behind A
    const near = Math.abs(PEOPLE[0].at(t).x - PEOPLE[1].at(t).x) < 0.14;
    if (k === 0 && near && rand() < 0.3) {
      // one pose mixed from A and B, with A's clothes
      const mixed = truths[0].map((p, i) => (i < 23 ? { ...p } : { x: (p.x + truths[1][i].x) / 2, y: (p.y + truths[1][i].y) / 2 }));
      mixed.forEach((p) => (p.x += 0.35 * (truths[1][24].x - truths[0][24].x)));
      out.push({ raw: toRaw(mixed), look: noisyLook(person.look), who: -1 });
      return;
    }
    const raw = toRaw(truths[k]);
    if (rand() < 0.04) {
      // glitch: one limb point lands far off
      const i = [13, 14, 15, 16, 25, 26, 27, 28][Math.floor(rand() * 8)];
      const torso = 0.3 * person.at(t).s;
      const a = rand() * 2 * Math.PI, d = torso * (0.6 + rand());
      raw[i * 5] += (Math.cos(a) * d) / ASPECT;
      raw[i * 5 + 1] += Math.sin(a) * d;
    }
    if (rand() < 0.03) {
      // legs labelled left/right the wrong way round
      for (const [l, r] of LEGS) for (let c = 0; c < 5; c++) {
        const tmp = raw[l * 5 + c];
        raw[l * 5 + c] = raw[r * 5 + c];
        raw[r * 5 + c] = tmp;
      }
    }
    out.push({ raw, look: noisyLook(person.look), who: k });
    if (rand() < 0.02) out.push({ raw: toRaw(truths[k].map((p) => ({ x: p.x + 0.01, y: p.y + 0.008 }))), look: noisyLook(person.look), who: -1 });
  });
  if (rand() < 0.03) {
    // ghost body somewhere random
    const fake = { at: () => ({ x: 0.15 + 0.7 * rand(), y: 0.55, s: 0.5 }), name: 'G' };
    out.push({ raw: toRaw(truth(fake, t)), look: Float32Array.from(look()), who: -1 });
  }
  // MediaPipe's order is mostly stable but changes on re-detection.
  if (rand() < 0.1) order.sort(() => rand() - 0.5);
  return out.sort((a, b) => order.indexOf(a.who) - order.indexOf(b.who));
}

function hipCentre(pose, stride) {
  return { x: (pose[23 * stride] + pose[24 * stride]) / 2, y: (pose[23 * stride + 1] + pose[24 * stride + 1]) / 2 };
}

function run(kind, options = {}) {
  seed = 12345;
  const order = [0, 1, 2, -1];
  const tracker = kind === 'tracker' ? new PoseTracker(options) : null;
  if (tracker) tracker.setMaxPeople(4);
  const naive = [];
  const labelOf = PEOPLE.map(() => null);
  // Lasting swaps: a label held for HOLD frames becomes the person's label;
  // a different label held that long afterwards is a swap you can see.
  const HOLD = Math.round(0.3 * FPS);
  const stable = PEOPLE.map(() => ({ label: null, candidate: null, run: 0 }));
  let lasting = 0;
  let switches = 0, ghosts = 0, missing = 0, shown = 0;
  let err = 0, errN = 0, limbErr = 0, limbN = 0;
  const LIMBS = [13, 14, 15, 16, 25, 26, 27, 28];
  for (let f = 0; f < SECONDS * FPS; f++) {
    const t = 0.5 + f / FPS;
    const found = detect(t, order);
    const ms = t * 1000;
    const smoothing = SMOOTHING.light;
    let people;
    if (tracker) {
      tracker.update(found.map((d) => d.raw), found.map((d) => d.look), ms, ASPECT, smoothing);
      people = tracker.sample(ms + 30, true);
    } else {
      // Plain multi-pose: output index n is "person n".
      found.forEach((d, n) => {
        naive[n] ??= new PoseFilter(options.tuning ?? TUNING);
        naive[n].update(d.raw, ms, ASPECT, smoothing);
      });
      people = naive.map((filter, n) => ({ label: n + 1, pose: filter.sample(ms + 30, true) && Float32Array.from(filter.sample(ms + 30, true)) })).filter((p) => p.pose);
    }
    shown += people.length;
    const tNow = t + 0.03;
    const truths = PEOPLE.map((p) => truth(p, tNow));
    // One-to-one match of visible people to drawn people, nearest first. A
    // person hidden behind another is left out: nothing can be scored
    // against them, and a skeleton still drawn where they are isn't a ghost.
    const hiddenNow = PEOPLE.map(
      (person) => Math.abs(PEOPLE[0].at(tNow).x - PEOPLE[1].at(tNow).x) < 0.09 && !person.at(tNow).front,
    );
    const pairs = [];
    PEOPLE.forEach((person, k) => {
      if (hiddenNow[k]) return;
      const c = hipCentre(truths[k].flatMap((p) => [p.x, p.y, 0, 1]), 4);
      const torso = 0.3 * person.at(tNow).s;
      for (const p of people) {
        const h = hipCentre(p.pose, STRIDE);
        const d = Math.hypot((h.x - c.x) * ASPECT, h.y - c.y) / torso;
        if (d < 0.6) pairs.push({ k, p, d });
      }
    });
    pairs.sort((a, b) => a.d - b.d);
    const used = new Set();
    const matched = new Map();
    for (const { k, p } of pairs) {
      if (matched.has(k) || used.has(p)) continue;
      matched.set(k, p);
      used.add(p);
    }
    PEOPLE.forEach((person, k) => {
      if (hiddenNow[k]) return;
      const best = matched.get(k);
      if (!best) {
        missing++;
        return;
      }
      if (labelOf[k] !== null && labelOf[k] !== best.label) switches++;
      labelOf[k] = best.label;
      const st = stable[k];
      st.run = st.candidate === best.label ? st.run + 1 : 1;
      st.candidate = best.label;
      if (st.run >= HOLD && st.label !== best.label) {
        if (st.label !== null) lasting++;
        st.label = best.label;
      }
      truths[k].forEach((p, i) => {
        const e = Math.hypot((best.pose[i * STRIDE] - p.x) * ASPECT, best.pose[i * STRIDE + 1] - p.y) * (W / ASPECT);
        err += e * e;
        errN++;
        if (LIMBS.includes(i)) {
          limbErr += e * e;
          limbN++;
        }
      });
    });
    const nearHidden = (p) =>
      PEOPLE.some((person, k) => {
        if (!hiddenNow[k]) return false;
        const c = hipCentre(truths[k].flatMap((q) => [q.x, q.y, 0, 1]), 4);
        const h = hipCentre(p.pose, STRIDE);
        return Math.hypot((h.x - c.x) * ASPECT, h.y - c.y) / (0.3 * person.at(tNow).s) < 0.6;
      });
    ghosts += people.filter((p) => !used.has(p) && !nearHidden(p)).length;
  }
  const frames = SECONDS * FPS;
  return {
    switches,
    lasting,
    ghostFrames: ghosts,
    missedFrames: missing,
    pointErr: Math.sqrt(err / errN),
    limbErr: Math.sqrt(limbErr / limbN),
    shownPerFrame: shown / frames,
  };
}

const rows = [
  ['MediaPipe order (plain multi-pose)', run('naive')],
  ['tracker, everything off', run('tracker', { appearance: false, fixSwaps: false, crowdGuards: false, tuning: { ...TUNING, glitchFrames: 0 } })],
  ['tracker, no mixed-pose guard', run('tracker', { crowdGuards: false })],
  ['tracker, no clothing colours', run('tracker', { appearance: false })],
  ['tracker, no left/right fix', run('tracker', { fixSwaps: false })],
  ['tracker, no glitch rejection', run('tracker', { tuning: { ...TUNING, glitchFrames: 0 } })],
  ['tracker, full', run('tracker')],
];
console.log(`${SECONDS} s at ${FPS} fps, 3 people (2 crossing every 3 s), errors in px of a 1280-wide frame\n`);
const cols = [['switches', 'ID switches'], ['lasting', 'lasting swaps'], ['ghostFrames', 'ghost frames'], ['missedFrames', 'missed frames'], ['pointErr', 'point err'], ['limbErr', 'limb err']];
console.log('method'.padEnd(38) + cols.map(([, h]) => h.padStart(14)).join(''));
for (const [name, r] of rows) {
  console.log(name.padEnd(38) + cols.map(([k]) => (Number.isInteger(r[k]) ? String(r[k]) : r[k].toFixed(1)).padStart(14)).join(''));
}
