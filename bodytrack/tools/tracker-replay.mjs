// Replays raw results recorded in the browser (?debug=1, tests/crowd.cjs with
// RECORD=file) through the tracker, and prints what it did on each frame.
// usage: node tracker-replay.mjs log.json [from-ms] [to-ms]
import { readFileSync } from 'node:fs';
import { PoseTracker } from '../web/src/tracker.js';
import { SMOOTHING } from '../web/src/filter.js';

const [file, from = '-Infinity', to = 'Infinity'] = process.argv.slice(2);
const log = JSON.parse(readFileSync(file, 'utf8'));
const tracker = new PoseTracker();
tracker.setMaxPeople(3);
const t0 = log[0].t;
const hip = (p, s) => ((p[23 * s] + p[24 * s]) / 2).toFixed(2);
for (const frame of log) {
  const poses = frame.poses.map((p) => Float32Array.from(p));
  const looks = frame.looks.map((l) => l && Float32Array.from(l));
  tracker.trace = [];
  tracker.update(poses, looks, frame.t, frame.aspect, SMOOTHING.light, frame.arrived);
  tracker.debug = tracker.trace.join(' ');
  const rel = frame.t - t0;
  if (rel < Number(from) || rel > Number(to)) continue;
  const found = frame.poses.map((p) => hip(p, 5)).join(' ');
  const tracks = tracker.tracks
    .map((k) => `${k.label}${k.confirmed ? '' : '?'}@${hip(k.filter.pos, 3)}${k.misses ? `-${k.misses}` : ''}`)
    .join(' ');
  console.log(`${rel.toFixed(0).padStart(6)}  found ${found.padEnd(16)}  tracks ${tracks}${tracker.debug ? `  ${tracker.debug}` : ''}`);
}

// Summary for the crowd video (tests/make-crowd-video.sh): labels used, and
// whether the walkers kept their labels through each crossing.
{
  const MEET = (300 + 183) / 1280;
  const replay = new PoseTracker();
  replay.setMaxPeople(3);
  const labels = new Set();
  const stretches = [];
  let apart = false;
  for (const frame of log) {
    replay.update(
      frame.poses.map((p) => Float32Array.from(p)),
      frame.looks.map((l) => l && Float32Array.from(l)),
      frame.t, frame.aspect, SMOOTHING.light, frame.arrived,
    );
    const people = replay.sample(frame.arrived, true).map(({ label, pose }) => ({ label, x: Number(hip(pose, 4)) }));
    for (const p of people) labels.add(p.label);
    const walkers = people.filter((p) => p.x <= 0.7).sort((a, b) => a.x - b.x);
    if (walkers.some((w) => Math.abs(w.x - MEET) < 0.05)) apart = false;
    else if (walkers.length === 2 && walkers[1].x - walkers[0].x > 0.15) {
      if (!apart) stretches.push(walkers[0].label);
      apart = true;
    }
  }
  let swaps = 0;
  for (let i = 1; i < stretches.length; i++) if (stretches[i] === stretches[i - 1]) swaps++;
  console.log(`\nframes ${log.length}, labels ${[...labels].sort().join(',')}, crossings ${Math.max(0, stretches.length - 1)}, walker ID swaps ${swaps}, swaps fixed ${replay.swaps}`);
}
