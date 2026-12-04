import '@fontsource-variable/manrope';
import '@fontsource/ibm-plex-mono/latin-400.css';
import '@fontsource/ibm-plex-mono/latin-500.css';
import './style.css';
import {
  Activity, Cpu, Crosshair, Flashlight, Gauge, Image, Info, LockKeyhole, Maximize, PersonStanding,
  ScanLine, ShieldCheck, SlidersHorizontal, Sun, Timer, UserCheck, Users, Video, X, createIcons,
} from 'lucide';
import {
  BASE_CONNECTIONS, BASE_COUNT, DEMO_POSE, FULL_CONNECTIONS, SIDE, STRIDE,
  TOTAL_COUNT, expandPose,
} from './skeleton.js';
import { SMOOTHING } from './filter.js';
import { Motion, TRAIL_MS, TRAIL_POINTS, jointAngles, toKmh } from './insight.js';
import { PoseTracker } from './tracker.js';
import TrackingWorker from './worker.js?worker';

createIcons({
  icons: {
    Activity, Cpu, Crosshair, Flashlight, Gauge, Image, Info, LockKeyhole, Maximize, PersonStanding,
    ScanLine, ShieldCheck, SlidersHorizontal, Sun, Timer, UserCheck, Users, Video, X,
  },
});

const $ = (id) => document.getElementById(id);
const viewfinder = $('viewfinder');
const demoImage = $('demo-image');
const video = $('camera-video');
const canvas = $('overlay');
const ctx = canvas.getContext('2d');
const demoButton = $('demo-button');
const cameraButton = $('camera-button');
const facingSelect = $('camera-facing');
const modelSelect = $('model');
const smoothingSelect = $('smoothing');
const peopleSelect = $('people');
const fullscreenButton = $('fullscreen-button');
const closeFullscreen = $('close-fullscreen');
const showPoints = $('show-landmarks');
const showLines = $('show-connections');
const extraPoints = $('extra-points');
const predictToggle = $('predict');
const mirrorToggle = $('mirror');
const feedStatus = $('feed-status');
const notice = $('camera-notice');
const resolution = $('resolution');
const engineLabel = $('engine');
const statPoints = $('landmarks');
const statPeople = $('people-count');
const statFps = $('fps');
const statLatency = $('latency');
const statInfer = $('infer');
const statCamera = $('camera-fps');
const statLight = $('light');
const statTopSpeed = $('top-speed');
const statSeen = $('people-seen');
const torchButton = $('torch-button');
const cameraModeSelect = $('camera-mode');
const trailsToggle = $('trails');
const personName = $('person-name');
const JOINTS = ['leftElbow', 'rightElbow', 'leftShoulder', 'rightShoulder', 'leftHip', 'rightHip', 'leftKnee', 'rightKnee'];
const cells = Object.fromEntries(['speed', 'hands', 'lean', 'time', ...JOINTS].map((k) => [k, $(`joint-${k}`)]));

const params = new URLSearchParams(location.search);
const FORCE_VIDEO_PIPELINE = params.get('pipeline') === 'video';
// ?debug=1 exposes who is drawn where (label and mid-hip) for the tests.
const DEBUG = params.get('debug') === '1';
const FORCE_CPU = params.get('delegate') === 'cpu';
const FORCE_GPU = params.get('delegate') === 'gpu'; // testing: GPU even on software GL
const FALLBACK_MAX_SIDE = 960; // frames sent through the fallback path are scaled to this
const CPU_MAX_SIDE = Number(params.get('cpuMaxSide') ?? 960);
const LIGHT_OFF = params.get('light') === 'off'; // testing: no low-light boost

let mode = 'demo';
let cameraAbort;
let media;
let session;

// ---------- settings ----------

const SETTINGS_KEY = 'bodytrack.settings.v1';
const switches = { showPoints, showLines, extraPoints, predictToggle, mirrorToggle, trailsToggle };
const selects = { facingSelect, modelSelect, smoothingSelect, peopleSelect, cameraModeSelect };
const maxPeople = () => Number(peopleSelect.value) || 1;
// More than 6 people: the crowd engine (one pass for everyone) replaces the
// detailed model, which runs once per person.
const CROWD_FROM = 7;
let detailModel = 'full';
const engineModel = () => (maxPeople() >= CROWD_FROM ? 'crowd' : modelSelect.value);

function syncModel() {
  if (maxPeople() >= CROWD_FROM) {
    if (modelSelect.value !== 'crowd') detailModel = modelSelect.value;
    modelSelect.value = 'crowd';
  } else if (modelSelect.value === 'crowd') {
    modelSelect.value = detailModel;
  }
}

function restoreSettings() {
  let saved = {};
  try {
    saved = JSON.parse(localStorage.getItem(SETTINGS_KEY)) ?? {};
  } catch {}
  for (const [key, input] of Object.entries(switches)) {
    if (typeof saved[key] === 'boolean') input.checked = saved[key];
  }
  for (const [key, select] of Object.entries(selects)) {
    if ([...select.options].some((o) => o.value === saved[key])) select.value = saved[key];
  }
  viewfinder.classList.toggle('mirrored', mirrorToggle.checked);
}

function saveSettings() {
  const out = {};
  for (const [key, input] of Object.entries(switches)) out[key] = input.checked;
  for (const [key, select] of Object.entries(selects)) out[key] = select.value;
  try {
    localStorage.setItem(SETTINGS_KEY, JSON.stringify(out));
  } catch {}
}

// ---------- small helpers ----------

function setText(el, value) {
  const text = String(value);
  if (el.textContent !== text) el.textContent = text;
}

function showNotice(text) {
  notice.hidden = false;
  notice.textContent = text;
}

function canStreamFrames() {
  if (typeof MediaStreamTrackProcessor !== 'function') return false;
  try {
    const probe = new ReadableStream();
    structuredClone(probe, { transfer: [probe] });
    return true;
  } catch {
    return false;
  }
}

// ---------- drawing ----------

// Per person: [centre line, person's left, person's right]. P1 keeps the
// original colours; others get their own hue, left a little warmer and
// stronger than right.
const FIRST_PALETTE = [
  { line: '#c8baff', ring: '#7154c4' },
  { line: '#ff9b78', ring: '#de4d2d' },
  { line: '#84e9ca', ring: '#25856e' },
];
const PERSON_HUES = [48, 200, 330, 100, 270, 20, 170];
function paletteFor(label) {
  if (label <= 1) return FIRST_PALETTE;
  const hue = PERSON_HUES[(label - 2) % PERSON_HUES.length];
  const tone = (shift, sat, light, ringLight) => ({
    line: `hsl(${hue + shift} ${sat}% ${light}%)`,
    ring: `hsl(${hue + shift} ${sat}% ${ringLight}%)`,
  });
  return [tone(0, 85, 76, 38), tone(14, 95, 64, 34), tone(-14, 70, 84, 42)];
}
const expanded = new Float32Array(TOTAL_COUNT * STRIDE);
const screenX = new Float32Array(TOTAL_COUNT);
const screenY = new Float32Array(TOTAL_COUNT);
const level = new Uint8Array(TOTAL_COUNT); // 0 hidden, 1 uncertain, 2 confident
let lastPlace = null; // where the frame was last drawn, for taps
let followed = null; // track id the person panel follows (null: the first person in view)

/**
 * Draws people ([{ label, id, pose }], pose: BASE_COUNT points) and returns
 * how many points are visible in total. With `motion` (insight.js), trails
 * and speeds are drawn too.
 */
function draw(people, labelled = false, motion = null, now = 0) {
  const width = viewfinder.clientWidth;
  const height = viewfinder.clientHeight;
  const dpr = window.devicePixelRatio || 1;
  const pixelWidth = Math.round(width * dpr);
  const pixelHeight = Math.round(height * dpr);
  if (canvas.width !== pixelWidth || canvas.height !== pixelHeight) {
    canvas.width = pixelWidth;
    canvas.height = pixelHeight;
  }
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, width, height);
  if (!people.length) return 0;

  const live = mode !== 'demo';
  const sourceWidth = live ? video.videoWidth : demoImage.naturalWidth;
  const sourceHeight = live ? video.videoHeight : demoImage.naturalHeight;
  if (!sourceWidth || !sourceHeight) return 0;
  const big = document.fullscreenElement === viewfinder || viewfinder.classList.contains('expanded');
  const contain = live || big;
  const k = (contain ? Math.min : Math.max)(width / sourceWidth, height / sourceHeight);
  const drawWidth = sourceWidth * k;
  const drawHeight = sourceHeight * k;
  const left = (width - drawWidth) / 2;
  const top = (height - drawHeight) * (contain ? 0.5 : 0.31);
  const place = { left, top, drawWidth, drawHeight, r: Math.min(4.4, Math.max(2.4, width / 170)), motion };
  lastPlace = place;
  let visible = 0;
  if (people.length > CROWD_DRAW) return drawCrowd(people, place);
  if (motion && trailsToggle.checked) drawTrails(people, place, labelled, now);
  for (const person of people) visible += drawPerson(person, place, labelled);
  ctx.globalAlpha = 1;
  return visible;
}

// Above this many people, everyone is drawn in a handful of batched paths
// (one per colour) instead of ~20 canvas calls each, without name tags. A
// person's colours come from their label, in CROWD_COLOURS groups.
const CROWD_DRAW = 12;
const CROWD_COLOURS = 8;
const CROWD_PALETTES = Array.from({ length: CROWD_COLOURS }, (_, g) => paletteFor(g + 1));
const crowdX = new Float32Array(TOTAL_COUNT);
const crowdY = new Float32Array(TOTAL_COUNT);
const crowdLevel = new Uint8Array(TOTAL_COUNT);

function drawCrowd(people, { left, top, drawWidth, drawHeight, r }) {
  const extra = extraPoints.checked;
  const count = extra ? TOTAL_COUNT : BASE_COUNT;
  const connections = extra ? FULL_CONNECTIONS : BASE_CONNECTIONS;
  const mirror = mirrorToggle.checked;
  const outline = new Path2D();
  const paths = () => [new Path2D(), new Path2D(), new Path2D()];
  const lines = Array.from({ length: CROWD_COLOURS }, paths);
  const points = Array.from({ length: CROWD_COLOURS }, paths);
  const used = new Uint8Array(CROWD_COLOURS);
  let visible = 0;
  const sizes = [];
  for (const { label, pose: base } of people) {
    const group = (label - 1) % CROWD_COLOURS;
    const pose = extra ? expandPose(base, expanded) : base;
    let minY = Infinity, maxY = -Infinity;
    for (let i = 0; i < count; i++) {
      const x = pose[i * STRIDE], y = pose[i * STRIDE + 1], v = pose[i * STRIDE + 3];
      const inside = x >= -0.01 && x <= 1.01 && y >= -0.01 && y <= 1.01;
      crowdLevel[i] = !inside || v < 0.5 ? 0 : 1;
      if (!crowdLevel[i]) continue;
      visible++;
      crowdX[i] = left + (mirror ? 1 - x : x) * drawWidth;
      crowdY[i] = top + y * drawHeight;
      if (crowdY[i] < minY) minY = crowdY[i];
      if (crowdY[i] > maxY) maxY = crowdY[i];
    }
    const height = maxY - minY;
    if (!(height > 0)) continue;
    sizes.push(height);
    used[group] = 1;
    // Points scale with the person: a far-away body gets small dots.
    const radius = Math.min(r, Math.max(1.1, height / 55));
    if (showLines.checked) {
      for (const [a, b] of connections) {
        if (!crowdLevel[a] || !crowdLevel[b]) continue;
        outline.moveTo(crowdX[a], crowdY[a]);
        outline.lineTo(crowdX[b], crowdY[b]);
        const side = SIDE[a] === SIDE[b] ? SIDE[a] : 0;
        lines[group][side].moveTo(crowdX[a], crowdY[a]);
        lines[group][side].lineTo(crowdX[b], crowdY[b]);
      }
    }
    if (showPoints.checked) {
      for (let i = 0; i < count; i++) {
        if (!crowdLevel[i]) continue;
        const pr = i < BASE_COUNT ? radius : radius * 0.7;
        points[group][SIDE[i]].moveTo(crowdX[i] + pr, crowdY[i]);
        points[group][SIDE[i]].arc(crowdX[i], crowdY[i], pr, 0, 2 * Math.PI);
      }
    }
  }
  sizes.sort((a, b) => a - b);
  const typical = sizes.length ? sizes[sizes.length >> 1] : 100;
  const width = Math.min(r * 0.53, Math.max(1, typical / 90));
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  ctx.globalAlpha = 1;
  if (showLines.checked) {
    ctx.strokeStyle = '#44251f9c';
    ctx.lineWidth = width * 2;
    ctx.stroke(outline);
    ctx.lineWidth = width;
    for (let g = 0; g < CROWD_COLOURS; g++) {
      if (!used[g]) continue;
      for (let side = 0; side < 3; side++) {
        ctx.strokeStyle = CROWD_PALETTES[g][side].line;
        ctx.stroke(lines[g][side]);
      }
    }
  }
  if (showPoints.checked) {
    ctx.fillStyle = '#fff6e9';
    ctx.lineWidth = Math.min(1.45, width);
    for (let g = 0; g < CROWD_COLOURS; g++) {
      if (!used[g]) continue;
      for (let side = 0; side < 3; side++) {
        ctx.fill(points[g][side]);
        ctx.strokeStyle = CROWD_PALETTES[g][side].ring;
        ctx.stroke(points[g][side]);
      }
    }
  }
  return visible;
}

// Trails behind hands and feet: each trail's segments go into one of a few
// age bands, one stroke per band, fading with age.
const TRAIL_BANDS = 4;

function drawTrails(people, { left, top, drawWidth, drawHeight, r, motion }, labelled, now) {
  const mirror = mirrorToggle.checked;
  const sx = (x) => left + (mirror ? 1 - x : x) * drawWidth;
  const sy = (y) => top + y * drawHeight;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  ctx.lineWidth = r * 0.85;
  for (const { label, pose } of people) {
    const m = motion.people.get(label);
    if (!m) continue;
    const bands = Array.from({ length: TRAIL_BANDS }, () => new Path2D());
    m.trails.forEach((trail, n) => {
      if (!trail.length) return;
      const i = TRAIL_POINTS[n];
      for (let k = 1; k <= trail.length; k++) {
        const a = trail[k - 1];
        // The last segment runs to where the point is drawn now.
        const b = k < trail.length ? trail[k] : pose[i * STRIDE + 3] >= 0.5 ? [pose[i * STRIDE], pose[i * STRIDE + 1]] : null;
        if (!b) break;
        const band = Math.min(TRAIL_BANDS - 1, Math.floor(((now - a[2]) / TRAIL_MS) * TRAIL_BANDS));
        bands[band].moveTo(sx(a[0]), sy(a[1]));
        bands[band].lineTo(sx(b[0]), sy(b[1]));
      }
    });
    ctx.strokeStyle = paletteFor(labelled ? label : 1)[1].line;
    bands.forEach((path, band) => {
      ctx.globalAlpha = 0.8 * (1 - band / TRAIL_BANDS);
      ctx.stroke(path);
    });
  }
  ctx.globalAlpha = 1;
}

function drawPerson({ label, id, pose: base }, { left, top, drawWidth, drawHeight, r, motion }, labelled) {
  const palette = paletteFor(labelled ? label : 1);
  const extra = extraPoints.checked;
  const pose = extra ? expandPose(base, expanded) : base;
  const count = extra ? TOTAL_COUNT : BASE_COUNT;
  const connections = extra ? FULL_CONNECTIONS : BASE_CONNECTIONS;
  const mirror = mirrorToggle.checked;
  let visible = 0;
  let headX = 0, headY = Infinity;
  for (let i = 0; i < count; i++) {
    const x = pose[i * STRIDE];
    const y = pose[i * STRIDE + 1];
    const v = pose[i * STRIDE + 3];
    const inside = x >= -0.01 && x <= 1.01 && y >= -0.01 && y <= 1.01;
    level[i] = !inside || v < 0.5 ? 0 : v < 0.8 ? 1 : 2;
    if (level[i]) visible++;
    screenX[i] = left + (mirror ? 1 - x : x) * drawWidth;
    screenY[i] = top + y * drawHeight;
    if (level[i] && screenY[i] < headY) {
      headY = screenY[i];
      headX = screenX[i];
    }
  }

  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  for (const confidence of [1, 2]) {
    ctx.globalAlpha = confidence === 2 ? 1 : 0.45;
    if (showLines.checked) {
      // Dark outline under every line of this confidence, then the colours.
      ctx.beginPath();
      for (const [a, b] of connections) {
        if (Math.min(level[a], level[b]) !== confidence) continue;
        ctx.moveTo(screenX[a], screenY[a]);
        ctx.lineTo(screenX[b], screenY[b]);
      }
      ctx.strokeStyle = '#44251f9c';
      ctx.lineWidth = r * 1.07;
      ctx.stroke();
      for (let side = 0; side < 3; side++) {
        ctx.beginPath();
        for (const [a, b] of connections) {
          if (Math.min(level[a], level[b]) !== confidence) continue;
          const lineSide = SIDE[a] === SIDE[b] ? SIDE[a] : 0;
          if (lineSide !== side) continue;
          ctx.moveTo(screenX[a], screenY[a]);
          ctx.lineTo(screenX[b], screenY[b]);
        }
        ctx.strokeStyle = palette[side].line;
        ctx.lineWidth = r * 0.53;
        ctx.stroke();
      }
    }
    if (showPoints.checked) {
      for (let side = 0; side < 3; side++) {
        ctx.beginPath();
        for (let i = 0; i < count; i++) {
          if (level[i] !== confidence || SIDE[i] !== side) continue;
          // Computed points are drawn smaller than detected ones.
          const radius = i < BASE_COUNT ? r : r * 0.7;
          ctx.moveTo(screenX[i] + radius, screenY[i]);
          ctx.arc(screenX[i], screenY[i], radius, 0, 2 * Math.PI);
        }
        ctx.fillStyle = '#fff6e9';
        ctx.fill();
        ctx.strokeStyle = palette[side].ring;
        ctx.lineWidth = 1.45;
        ctx.stroke();
      }
    }
  }
  ctx.globalAlpha = 1;
  if (labelled && visible && Number.isFinite(headY)) {
    // Name tag above the highest visible point, with the person's speed
    // when they're moving; the followed person's tag is outlined.
    const speed = motion ? motion.speedOf(label) : 0;
    const text = speed >= 0.25 ? `P${label} · ${Math.round(toKmh(speed))} km/h` : `P${label}`;
    ctx.font = '500 11px "IBM Plex Mono", monospace';
    const w = ctx.measureText(text).width + 10;
    const x = headX - w / 2, y = headY - 26;
    ctx.fillStyle = palette[0].ring;
    ctx.beginPath();
    ctx.roundRect(x, y, w, 17, 4);
    ctx.fill();
    if (id !== undefined && id === followed) {
      ctx.strokeStyle = '#fffaf2';
      ctx.lineWidth = 2;
      ctx.stroke();
    }
    ctx.fillStyle = '#fffaf2';
    ctx.textBaseline = 'middle';
    ctx.fillText(text, x + 5, y + 9);
  }
  return visible;
}

function pointTotal() {
  return extraPoints.checked ? TOTAL_COUNT : BASE_COUNT;
}

function drawDemo() {
  const visible = draw([{ label: 1, pose: DEMO_POSE }]);
  setText(statPoints, demoImage.naturalWidth ? `${visible} / ${pointTotal()}` : '—');
  const aspect = demoImage.naturalWidth ? demoImage.naturalWidth / demoImage.naturalHeight : 1;
  updatePanel([{ label: 1, pose: DEMO_POSE }], null, aspect, 0);
}

// ---------- the person panel ----------

const fmtAngle = (a) => (a === null ? '—' : `${Math.round(a)}°`);
function fmtSpeed(bodyHeights) {
  const kmh = toKmh(bodyHeights);
  return kmh < 0.5 ? 'still' : `≈ ${kmh < 10 ? kmh.toFixed(1) : Math.round(kmh)} km/h`;
}
function fmtDuration(ms) {
  const sec = Math.floor(ms / 1000);
  return sec < 60 ? `${sec} s` : `${Math.floor(sec / 60)}:${String(sec % 60).padStart(2, '0')}`;
}

/** Joint angles, speeds and time tracked for the followed (or first) person. */
function updatePanel(people, motion, aspect, now) {
  const person = followed === null ? people[0] : people.find((p) => p.id === followed);
  if (!person) {
    setText(personName, followed === null ? 'Selected person' : 'Selected person · out of view');
    for (const cell of Object.values(cells)) setText(cell, '—');
    return;
  }
  const name = person.id === undefined ? 'Demo pose' : `${followed === null ? 'Following' : 'Selected'} · P${person.label}`;
  setText(personName, name);
  const angles = jointAngles(person.pose, aspect);
  for (const k of JOINTS) setText(cells[k], fmtAngle(angles[k]));
  setText(cells.lean, fmtAngle(angles.lean));
  setText(cells.speed, motion ? fmtSpeed(motion.speedOf(person.label)) : '—');
  setText(cells.hands, motion ? fmtSpeed(motion.handPeakOf(person.label)) : '—');
  setText(cells.time, motion ? fmtDuration(motion.trackedFor(person.label, now)) : '—');
}

// Tap a person in the feed to follow them; tap empty space to go back to
// following whoever is first.
let shownPeople = [];
viewfinder.addEventListener('click', (event) => {
  if (mode !== 'live' || !lastPlace || event.target.closest('button, select, a')) return;
  const rect = viewfinder.getBoundingClientRect();
  const { left, top, drawWidth, drawHeight } = lastPlace;
  const tx = event.clientX - rect.left, ty = event.clientY - rect.top;
  // The person with a point or bone nearest the tap, if it's close enough
  // (a finger's width, or more for a big person).
  let best = null, bestDistance = Infinity;
  const sx = (pose, i) => left + (mirrorToggle.checked ? 1 - pose[i * STRIDE] : pose[i * STRIDE]) * drawWidth;
  const sy = (pose, i) => top + pose[i * STRIDE + 1] * drawHeight;
  for (const person of shownPeople) {
    const { pose } = person;
    let near = Infinity, y0 = Infinity, y1 = -Infinity;
    for (const [a, b] of BASE_CONNECTIONS) {
      if (pose[a * STRIDE + 3] < 0.5 || pose[b * STRIDE + 3] < 0.5) continue;
      const ax = sx(pose, a), ay = sy(pose, a), bx = sx(pose, b), by = sy(pose, b);
      const dx = bx - ax, dy = by - ay;
      const u = Math.max(0, Math.min(1, ((tx - ax) * dx + (ty - ay) * dy) / (dx * dx + dy * dy || 1)));
      near = Math.min(near, Math.hypot(tx - ax - u * dx, ty - ay - u * dy));
      y0 = Math.min(y0, ay, by);
      y1 = Math.max(y1, ay, by);
    }
    if (near <= Math.max(24, 0.12 * (y1 - y0)) && near < bestDistance) {
      best = person;
      bestDistance = near;
    }
  }
  followed = best ? best.id : null;
});

// ---------- mode and labels ----------

function updateResolution() {
  const live = mode === 'live';
  const w = live ? video.videoWidth : demoImage.naturalWidth;
  const h = live ? video.videoHeight : demoImage.naturalHeight;
  setText(resolution, w && h ? `${w} × ${h}` : '');
}

function setFeedLabel(text) {
  setText($('feed-label'), text);
}

function setMode(next) {
  mode = next;
  const live = mode === 'live';
  const loading = mode === 'loading';
  feedStatus.classList.toggle('live', live);
  viewfinder.classList.toggle('live', live);
  facingSelect.disabled = loading;
  modelSelect.disabled = loading;
  setFeedLabel(live ? 'Live camera' : loading ? 'Connecting…' : 'Demo mode');
  setText(
    $('source-name'),
    live ? (facingSelect.value === 'environment' ? 'REAR CAMERA' : 'FRONT CAMERA') : 'SAMPLE IMAGE',
  );
  setText($('camera-action'), live ? 'Stop camera' : loading ? 'Cancel' : 'Start camera');
  demoButton.setAttribute('aria-pressed', String(mode === 'demo'));
  video.hidden = !live;
  demoImage.hidden = live;
  updateResolution();
  if (mode === 'demo') drawDemo();
  else draw([]);
}

function resetStats() {
  for (const el of [statFps, statLatency, statInfer, statCamera, statPeople, statLight, statTopSpeed, statSeen]) setText(el, '—');
  setText(engineLabel, '');
}

function stopAll() {
  cameraAbort?.abort();
  cameraAbort = undefined;
  session?.end();
  session = undefined;
  media?.getTracks().forEach((track) => track.stop());
  media = undefined;
  video.srcObject = null;
  torchOn = false;
  torchButton.hidden = true;
  torchButton.setAttribute('aria-pressed', 'false');
  followed = null;
  shownPeople = [];
  resetStats();
  setMode('demo');
}

function cameraError(error, facing) {
  if (facing === 'environment' && ['NotFoundError', 'OverconstrainedError'].includes(error.name)) {
    return 'A rear camera could not be opened. Select Front camera to try the other lens.';
  }
  return (
    {
      NotAllowedError: 'Camera access was blocked. Allow camera access and try again.',
      NotFoundError: 'No camera was found. Connect a camera or try the demo image.',
      NotReadableError: 'The camera is unavailable. Close other apps using it and try again.',
      OverconstrainedError: 'The camera could not match the requested settings. Try another camera.',
    }[error.name] || 'The camera could not start. Try again, or use the demo image.'
  );
}

// ---------- camera ----------

// Frame rate is the main trade. 60 fps cuts the tracking error on very fast
// moves by about 40%, but only while the model keeps up (under ~22 ms a
// frame; slower, frames wait and it's worse than 30, tools/filter-sim.mjs),
// and it caps each exposure at 1/60 s: in a dim room, a dark, noisy picture.
// Fast motion holds 60, Low light holds 30 (the camera can then expose 1/30 s
// or longer) and brightens a stop; Auto starts at 30 and moves to 60 while
// the scene is bright and the model fast enough.
const BRIGHT = 0.36; // mean luma (worker 'light' messages) to try 60 fps
const DIM = 0.24; // at 60 fps, below this: back to 30
const FAST_MODEL_MS = 20; // model time per frame to try 60 fps
const SLOW_MODEL_MS = 26; // at 60 fps, above this: back to 30
let modelMs = Infinity; // mean model time over the last second
const camera = { fps: 30, changedAt: 0, brightSince: 0, dimSince: 0, retryAt: 0, backoff: 20000 };
let torchOn = false;
if (DEBUG) window.bodytrackCamera = camera;

const startFps = () => (cameraModeSelect.value === 'fast' ? 60 : 30);
const lightMode = () => (LIGHT_OFF ? 'off' : cameraModeSelect.value === 'low' ? 'low' : 'auto');

function videoConstraints(fps) {
  // Phones offer 60 fps at 720p at most; at 30, 1080p gives a sharper
  // preview and the crowd engine more pixels on far-away people.
  const hd = fps <= 30;
  return { width: { ideal: hd ? 1920 : 1280 }, height: { ideal: hd ? 1080 : 720 }, frameRate: { ideal: fps } };
}

/**
 * Applies the camera's settings: size and frame rate, continuous focus,
 * exposure and white balance where the camera lets the page choose, the
 * exposure compensation of the mode, and the flashlight.
 */
async function tuneCamera() {
  const track = media?.getVideoTracks()[0];
  if (!track) return;
  const caps = track.getCapabilities?.() ?? {};
  const advanced = [];
  for (const key of ['focusMode', 'exposureMode', 'whiteBalanceMode']) {
    if (caps[key]?.includes?.('continuous')) advanced.push({ [key]: 'continuous' });
  }
  const ev = caps.exposureCompensation;
  if (ev && Number.isFinite(ev.min) && Number.isFinite(ev.max)) {
    const want = cameraModeSelect.value === 'low' ? 1 : 0;
    const step = ev.step > 0 ? ev.step : 1 / 3;
    advanced.push({ exposureCompensation: Math.min(ev.max, Math.max(ev.min, Math.round(want / step) * step)) });
  }
  if (caps.torch) advanced.push({ torch: torchOn });
  torchButton.hidden = !caps.torch;
  try {
    // Every setting each time: applyConstraints replaces the whole set.
    await track.applyConstraints({ ...videoConstraints(camera.fps), advanced });
  } catch (error) {
    console.warn('Camera settings not applied', error);
  }
}

async function setCameraFps(fps) {
  if (camera.fps === fps || !media) return;
  camera.fps = fps;
  camera.changedAt = performance.now();
  camera.brightSince = camera.dimSince = 0;
  // The camera can only change its frame rate with no other copy of the
  // track open, so the direct frame stream pauses while it does.
  if (session) await session.whileStreamStopped(tuneCamera);
  else await tuneCamera();
}

/** A light level from the worker: the stat, and Auto's frame rate. */
function onLight({ mean, gain }) {
  const pct = Math.round(mean * 100);
  setText(statLight, gain > 1 ? `${pct}% · ×${gain.toFixed(1)}` : `${pct}% · none`);
  if (cameraModeSelect.value !== 'auto' || mode !== 'live') return;
  const now = performance.now();
  if (now - camera.changedAt < 1500) return; // exposure still settling
  if (camera.fps === 30) {
    camera.brightSince = mean > BRIGHT && modelMs <= FAST_MODEL_MS ? camera.brightSince || now : 0;
    if (camera.brightSince && now - camera.brightSince > 2000 && now >= camera.retryAt) setCameraFps(60);
  } else {
    camera.dimSince = mean < DIM || modelMs > SLOW_MODEL_MS ? camera.dimSince || now : 0;
    if (camera.dimSince && now - camera.dimSince > 1500) {
      // Dark (or slow) again soon after going to 60: it only works at 30, so
      // wait longer before trying again (no flip-flopping).
      if (now - camera.changedAt < 8000) camera.backoff = Math.min(camera.backoff * 2, 300000);
      camera.retryAt = now + camera.backoff;
      setCameraFps(30);
    }
  }
}

torchButton.addEventListener('click', () => {
  torchOn = !torchOn;
  torchButton.setAttribute('aria-pressed', String(torchOn));
  tuneCamera();
});

async function startCamera() {
  notice.hidden = true;
  if (!navigator.mediaDevices?.getUserMedia) {
    showNotice('Camera access requires a secure connection. You can still try the demo image.');
    return;
  }
  cameraAbort = new AbortController();
  const { signal } = cameraAbort;
  const facing = facingSelect.value;
  setMode('loading');
  modelMs = Infinity;
  Object.assign(camera, { fps: startFps(), changedAt: performance.now(), brightSince: 0, dimSince: 0, retryAt: 0, backoff: 20000 });
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: false,
      video: {
        facingMode: facing === 'environment' ? { exact: facing } : { ideal: facing },
        ...videoConstraints(startFps()),
      },
    });
    if (signal.aborted) {
      stream.getTracks().forEach((track) => track.stop());
      return;
    }
    media = stream;
    for (const track of media.getVideoTracks()) {
      track.addEventListener(
        'ended',
        () => {
          if (signal.aborted) return;
          stopAll();
          showNotice('The camera disconnected. Reconnect it and try again.');
        },
        { once: true },
      );
    }
    video.srcObject = media;
    await video.play();
    await tuneCamera();
  } catch (error) {
    if (signal.aborted) return;
    stopAll();
    showNotice(cameraError(error, facing));
    return;
  }
  if (!signal.aborted) await startTracking();
}

// ---------- tracking session ----------

function createSession() {
  const worker = new TrackingWorker({ name: 'pose-tracking' });
  const tracker = new PoseTracker();
  const motion = new Motion();
  tracker.setMaxPeople(maxPeople());
  const hasRvfc = typeof video.requestVideoFrameCallback === 'function';
  let ended = false;
  let inflight = false;
  let pendingLoad = null;
  let videoCallback = 0;
  let animation = 0;
  let streamTrack = null;
  let lastMediaTime = -1;
  let lastFrameNow = 0;
  let sentMediaTime = -1;
  let lastPresented;
  let drewPose = false;
  let checkedOrientation = false;

  const stats = {
    since: performance.now(),
    textSince: 0,
    results: 0,
    latency: 0,
    infer: 0,
    cameraFrames: 0,
    visible: 0,
  };

  const s = {
    pipeline: null,
    delegate: '',
    model: '',
    get ended() {
      return ended;
    },
  };

  function fail(message) {
    if (ended) return;
    console.error('Tracking failed:', message);
    stopAll();
    showNotice('Tracking stopped unexpectedly. Start the camera to try again.');
  }

  function updateEngine() {
    const parts = [s.delegate, s.model.toUpperCase(), s.pipeline === 'stream' ? 'DIRECT' : s.pipeline ? 'VIDEO' : ''];
    setText(engineLabel, parts.filter(Boolean).join(' · '));
  }

  function useVideoPipeline() {
    if (s.pipeline === 'video') return;
    worker.postMessage({ type: 'stop' });
    streamTrack?.stop();
    streamTrack = null;
    s.pipeline = 'video';
    inflight = false;
    tracker.reset();
    updateEngine();
  }

  function onPose(msg) {
    const frameTime = msg.frameTime - performance.timeOrigin;
    const doneTime = msg.doneTime - performance.timeOrigin;
    if (s.pipeline === 'stream' && !checkedOrientation && video.videoWidth) {
      checkedOrientation = true;
      // Frames from the track should match what the <video> shows. If they
      // come unrotated (portrait phone, landscape sensor), use the video path.
      const frameLandscape = msg.width > msg.height;
      const videoLandscape = video.videoWidth > video.videoHeight;
      if (msg.width !== msg.height && frameLandscape !== videoLandscape) {
        useVideoPipeline();
        return;
      }
    }
    const poses = [];
    const looks = [];
    const size = 33 * 5;
    for (let n = 0; n < msg.count; n++) {
      poses.push(msg.data.subarray(n * size, (n + 1) * size));
      looks.push(msg.appearance ? msg.appearance.subarray(n * msg.appearanceSize, (n + 1) * msg.appearanceSize) : null);
    }
    tracker.update(poses, looks, frameTime, msg.width / msg.height, SMOOTHING[smoothingSelect.value], doneTime, msg.regions ?? null);
    if (DEBUG) {
      window.bodytrackFound = poses.map((p) => ({ x: (p[23 * 5] + p[24 * 5]) / 2, vis: p[11 * 5 + 3] }));
      // Raw results, for replaying through the tracker offline (not crowds).
      const log = (window.bodytrackLog ??= []);
      if (log.length < 2000 && poses.length <= 12) {
        log.push({
          t: frameTime,
          arrived: doneTime,
          aspect: msg.width / msg.height,
          poses: poses.map((p) => Array.from(p)),
          looks: looks.map((l) => l && Array.from(l)),
        });
      }
    }
    stats.results++;
    stats.latency += doneTime - frameTime;
    stats.infer += msg.inferMs;
  }

  worker.onmessage = ({ data: msg }) => {
    if (ended) return;
    switch (msg.type) {
      case 'ready':
        s.delegate = msg.delegate;
        s.model = msg.model;
        tracker.reset();
        updateEngine();
        if (pendingLoad) {
          pendingLoad.resolve();
          pendingLoad = null;
        }
        if (mode === 'live') setFeedLabel('Live camera');
        break;
      case 'error':
        if (pendingLoad) {
          pendingLoad.reject(new Error(msg.message));
          pendingLoad = null;
        } else {
          fail(msg.message);
        }
        break;
      case 'rotated':
        useVideoPipeline();
        break;
      case 'skipped':
        inflight = false;
        sendNewestFrame();
        break;
      case 'light':
        onLight(msg);
        break;
      case 'pose':
        inflight = false;
        // Video path: hand the worker the newest frame right away instead of
        // waiting for the next frame callback.
        sendNewestFrame();
        onPose(msg);
        break;
    }
  };
  worker.onerror = (event) => {
    event.preventDefault();
    const error = new Error(event.message || 'Tracking worker stopped');
    if (pendingLoad) {
      pendingLoad.reject(error);
      pendingLoad = null;
    } else {
      fail(error.message);
    }
  };

  s.load = (model) =>
    new Promise((resolve, reject) => {
      pendingLoad?.reject(new Error('Model load replaced'));
      const timer = setTimeout(() => {
        if (pendingLoad?.resolve === done) {
          pendingLoad = null;
          reject(new Error('Model load timed out'));
        }
      }, 60000);
      const done = () => {
        clearTimeout(timer);
        resolve();
      };
      pendingLoad = {
        resolve: done,
        reject: (error) => {
          clearTimeout(timer);
          reject(error);
        },
      };
      worker.postMessage({
        type: 'load',
        model,
        people: maxPeople(),
        forceCpu: FORCE_CPU,
        forceGpu: FORCE_GPU,
        cpuMaxSide: CPU_MAX_SIDE,
        light: lightMode(),
      });
    });

  function scheduleVideoFrame() {
    videoCallback = hasRvfc
      ? video.requestVideoFrameCallback(onVideoFrame)
      : requestAnimationFrame(onVideoFrame);
  }

  function sendNewestFrame() {
    if (s.pipeline === 'video' && !inflight && !pendingLoad && !ended && lastMediaTime !== sentMediaTime) {
      sendFrame(lastFrameNow);
    }
  }

  async function sendFrame(now) {
    inflight = true;
    sentMediaTime = lastMediaTime;
    const w = video.videoWidth;
    const h = video.videoHeight;
    const k = Math.min(1, FALLBACK_MAX_SIDE / Math.max(w, h));
    try {
      const bitmap = await createImageBitmap(video, {
        resizeWidth: Math.round(w * k),
        resizeHeight: Math.round(h * k),
        resizeQuality: 'medium',
      });
      if (ended || s.pipeline !== 'video') {
        bitmap.close();
        inflight = false;
        return;
      }
      worker.postMessage({ type: 'frame', frame: bitmap, frameTime: now + performance.timeOrigin }, [bitmap]);
    } catch {
      inflight = false;
    }
  }

  function onVideoFrame(now, meta) {
    if (ended) return;
    scheduleVideoFrame();
    const mediaTime = meta?.mediaTime ?? video.currentTime;
    if (video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA || mediaTime === lastMediaTime) return;
    lastMediaTime = mediaTime;
    lastFrameNow = now;
    const presented = meta?.presentedFrames;
    stats.cameraFrames += presented !== undefined && lastPresented !== undefined ? presented - lastPresented : 1;
    lastPresented = presented;
    sendNewestFrame();
  }

  let followedGone = 0;

  function render(now) {
    if (ended) return;
    animation = requestAnimationFrame(render);
    const people = tracker.sample(now, predictToggle.checked);
    const aspect = video.videoWidth && video.videoHeight ? video.videoWidth / video.videoHeight : 16 / 9;
    motion.update(people, now, aspect, trailsToggle.checked && people.length <= CROWD_DRAW);
    shownPeople = people;
    if (people.length || drewPose) stats.visible = draw(people, maxPeople() > 1, motion, now);
    drewPose = people.length > 0;
    if (DEBUG) {
      window.bodytrackFollowed = followed;
      window.bodytrackPeople = people.map(({ label, id, pose }) => ({
        label,
        id,
        x: (pose[23 * STRIDE] + pose[24 * STRIDE]) / 2,
        y: (pose[23 * STRIDE + 1] + pose[24 * STRIDE + 1]) / 2,
      }));
    }

    if (now - stats.textSince >= 250) {
      stats.textSince = now;
      const total = pointTotal() * Math.max(1, people.length);
      setText(statPoints, `${people.length ? stats.visible : 0} / ${total}`);
      setText(statPeople, people.length);
      let top = 0, who = 0;
      for (const { label } of people) {
        const v = motion.speedOf(label);
        if (v > top) [top, who] = [v, label];
      }
      setText(statTopSpeed, people.length ? `${fmtSpeed(top)}${who && people.length > 1 ? ` · P${who}` : ''}` : '—');
      setText(statSeen, motion.seen.size);
      // A followed person out of view for 5 s: follow whoever is first again.
      if (followed !== null && !people.some((p) => p.id === followed)) {
        followedGone ||= now;
        if (now - followedGone > 5000) followed = null;
      } else followedGone = 0;
      updatePanel(people, motion, aspect, now);
    }
    const elapsed = now - stats.since;
    if (elapsed >= 1000) {
      setText(statCamera, Math.round((stats.cameraFrames * 1000) / elapsed));
      setText(statFps, `${Math.round((stats.results * 1000) / elapsed)} FPS`);
      if (stats.results) {
        setText(statLatency, `${Math.round(stats.latency / stats.results)} ms`);
        setText(statInfer, `${(stats.infer / stats.results).toFixed(1)} ms`);
      }
      modelMs = stats.results ? stats.infer / stats.results : Infinity;
      stats.since = now;
      stats.results = 0;
      stats.latency = 0;
      stats.infer = 0;
      stats.cameraFrames = 0;
    }
  }

  // Camera frames straight to the worker, from a copy of the camera track.
  function startStream() {
    const track = media?.getVideoTracks()[0];
    if (!track || FORCE_VIDEO_PIPELINE || !canStreamFrames()) return false;
    try {
      streamTrack = track.clone();
      // eslint-disable-next-line no-undef
      const processor = new MediaStreamTrackProcessor({ track: streamTrack, maxBufferSize: 1 });
      worker.postMessage({ type: 'stream', readable: processor.readable }, [processor.readable]);
      return true;
    } catch (error) {
      console.warn('Direct frame stream unavailable, using the video element', error);
      streamTrack?.stop();
      streamTrack = null;
      return false;
    }
  }

  s.run = () => {
    s.pipeline = startStream() ? 'stream' : 'video';
    updateEngine();
    scheduleVideoFrame();
    animation = requestAnimationFrame(render);
  };

  s.changeModel = (model) => {
    setFeedLabel('Loading model…');
    s.load(model).catch((error) => {
      if (!ended && error.message !== 'Model load replaced') fail(error.message);
    });
  };

  s.resetFilter = () => tracker.reset();

  s.setLight = (lightMode) => worker.postMessage({ type: 'light', mode: lightMode });

  // Runs `change` (a camera reconfiguration) with the direct stream's copy
  // of the track closed, then reopens it.
  s.whileStreamStopped = async (change) => {
    if (s.pipeline !== 'stream') return change();
    worker.postMessage({ type: 'stop' });
    streamTrack?.stop();
    streamTrack = null;
    try {
      await change();
    } finally {
      if (!ended && s.pipeline === 'stream' && !startStream()) useVideoPipeline();
    }
  };

  s.setPeople = (count) => {
    tracker.setMaxPeople(count);
    worker.postMessage({ type: 'people', count });
  };

  s.end = () => {
    if (ended) return;
    ended = true;
    if (hasRvfc) video.cancelVideoFrameCallback(videoCallback);
    else cancelAnimationFrame(videoCallback);
    cancelAnimationFrame(animation);
    pendingLoad?.reject(new DOMException('Tracking session ended', 'AbortError'));
    pendingLoad = null;
    streamTrack?.stop();
    worker.terminate();
  };

  return s;
}

async function startTracking() {
  session?.end();
  const s = createSession();
  session = s;
  setFeedLabel('Loading model…');
  try {
    await s.load(engineModel());
    if (s.ended) return;
    setMode('live');
    s.run();
  } catch (error) {
    if (s.ended) return;
    console.error('Could not load the tracking model', error);
    stopAll();
    showNotice('The tracking model could not load. Start the camera to retry.');
  }
}

// ---------- controls ----------

cameraButton.addEventListener('click', () => {
  if (mode === 'demo') startCamera();
  else stopAll();
});

demoButton.addEventListener('click', () => {
  stopAll();
  notice.hidden = true;
});

facingSelect.addEventListener('change', () => {
  saveSettings();
  if (mode === 'demo') notice.hidden = true;
  else {
    stopAll();
    startCamera();
  }
});

modelSelect.addEventListener('change', () => {
  // Picking the crowd engine means a crowd; picking a detailed model means
  // at most 6 people.
  if (modelSelect.value === 'crowd' && maxPeople() < CROWD_FROM) peopleSelect.value = '50';
  if (modelSelect.value !== 'crowd') {
    detailModel = modelSelect.value;
    if (maxPeople() >= CROWD_FROM) peopleSelect.value = '6';
  }
  saveSettings();
  session?.setPeople(maxPeople());
  if (mode === 'live' && session && session.model !== engineModel()) session.changeModel(engineModel());
});

peopleSelect.addEventListener('change', () => {
  syncModel();
  saveSettings();
  session?.setPeople(maxPeople());
  if (mode === 'live' && session && session.model !== engineModel()) session.changeModel(engineModel());
  if (mode === 'demo') drawDemo();
});

smoothingSelect.addEventListener('change', () => {
  saveSettings();
  session?.resetFilter();
});

cameraModeSelect.addEventListener('change', () => {
  saveSettings();
  session?.setLight(lightMode());
  if (mode !== 'live') return;
  camera.retryAt = 0;
  camera.backoff = 20000;
  // Fast motion: 60; Low light: 30; Auto keeps the current rate and lets the
  // light level decide.
  const fps = cameraModeSelect.value === 'auto' ? camera.fps : startFps();
  if (fps !== camera.fps) setCameraFps(fps);
  else tuneCamera(); // exposure compensation differs between modes
});

for (const input of Object.values(switches)) {
  input.addEventListener('change', () => {
    viewfinder.classList.toggle('mirrored', mirrorToggle.checked);
    saveSettings();
    if (mode === 'demo') drawDemo();
  });
}

function leaveFullscreen() {
  if (document.fullscreenElement === viewfinder) document.exitFullscreen();
  else {
    viewfinder.classList.remove('expanded');
    closeFullscreen.hidden = true;
    fullscreenButton.focus();
  }
}

fullscreenButton.addEventListener('click', async () => {
  try {
    await viewfinder.requestFullscreen();
  } catch {
    viewfinder.classList.add('expanded');
  }
  closeFullscreen.hidden = false;
  closeFullscreen.focus();
});
closeFullscreen.addEventListener('click', leaveFullscreen);
document.addEventListener('fullscreenchange', () => {
  closeFullscreen.hidden = document.fullscreenElement !== viewfinder;
  if (closeFullscreen.hidden) fullscreenButton.focus();
});
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape' && viewfinder.classList.contains('expanded')) leaveFullscreen();
});

demoImage.addEventListener('load', () => {
  updateResolution();
  if (mode === 'demo') drawDemo();
});
video.addEventListener('resize', updateResolution);
new ResizeObserver(() => {
  if (mode === 'demo') drawDemo();
}).observe(viewfinder);
window.addEventListener('pagehide', stopAll);
// Sent by the Android shell when the app goes to the background.
window.addEventListener('handtrack:background', stopAll);

restoreSettings();
if (modelSelect.value !== 'crowd') detailModel = modelSelect.value;
syncModel();
stopAll();
