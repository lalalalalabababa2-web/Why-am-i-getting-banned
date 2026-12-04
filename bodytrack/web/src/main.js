import '@fontsource-variable/manrope';
import '@fontsource/ibm-plex-mono/latin-400.css';
import '@fontsource/ibm-plex-mono/latin-500.css';
import './style.css';
import {
  Activity, Cpu, Crosshair, Image, Info, LockKeyhole, Maximize, PersonStanding,
  ScanLine, ShieldCheck, SlidersHorizontal, Timer, Users, Video, X, createIcons,
} from 'lucide';
import {
  BASE_CONNECTIONS, BASE_COUNT, DEMO_POSE, FULL_CONNECTIONS, SIDE, STRIDE,
  TOTAL_COUNT, expandPose,
} from './skeleton.js';
import { SMOOTHING } from './filter.js';
import { PoseTracker } from './tracker.js';
import TrackingWorker from './worker.js?worker';

createIcons({
  icons: {
    Activity, Cpu, Crosshair, Image, Info, LockKeyhole, Maximize, PersonStanding,
    ScanLine, ShieldCheck, SlidersHorizontal, Timer, Users, Video, X,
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

const params = new URLSearchParams(location.search);
const FORCE_VIDEO_PIPELINE = params.get('pipeline') === 'video';
// ?debug=1 exposes who is drawn where (label and mid-hip) for the tests.
const DEBUG = params.get('debug') === '1';
const FORCE_CPU = params.get('delegate') === 'cpu';
const FORCE_GPU = params.get('delegate') === 'gpu'; // testing: GPU even on software GL
const FALLBACK_MAX_SIDE = 960; // frames sent through the fallback path are scaled to this
const CPU_MAX_SIDE = Number(params.get('cpuMaxSide') ?? 960);

let mode = 'demo';
let cameraAbort;
let media;
let session;

// ---------- settings ----------

const SETTINGS_KEY = 'bodytrack.settings.v1';
const switches = { showPoints, showLines, extraPoints, predictToggle, mirrorToggle };
const selects = { facingSelect, modelSelect, smoothingSelect, peopleSelect };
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

/**
 * Draws people ([{ label, pose }], pose: BASE_COUNT points) and returns how
 * many points are visible in total.
 */
function draw(people, labelled = false) {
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
  const place = { left, top, drawWidth, drawHeight, r: Math.min(4.4, Math.max(2.4, width / 170)) };
  let visible = 0;
  if (people.length > CROWD_DRAW) return drawCrowd(people, place);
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

function drawPerson({ label, pose: base }, { left, top, drawWidth, drawHeight, r }, labelled) {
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
    // Name tag above the highest visible point.
    const text = `P${label}`;
    ctx.font = '500 11px "IBM Plex Mono", monospace';
    const w = ctx.measureText(text).width + 10;
    const x = headX - w / 2, y = headY - 26;
    ctx.fillStyle = palette[0].ring;
    ctx.beginPath();
    ctx.roundRect(x, y, w, 17, 4);
    ctx.fill();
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
}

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
  for (const el of [statFps, statLatency, statInfer, statCamera, statPeople]) setText(el, '—');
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
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: false,
      video: {
        facingMode: facing === 'environment' ? { exact: facing } : { ideal: facing },
        width: { ideal: 1280 },
        height: { ideal: 720 },
        // 60 is the sweet spot: higher rates force short exposures (dark,
        // noisy frames that track worse) and the model can't use them anyway.
        frameRate: { ideal: 60 },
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

  function render(now) {
    if (ended) return;
    animation = requestAnimationFrame(render);
    const people = tracker.sample(now, predictToggle.checked);
    if (people.length || drewPose) stats.visible = draw(people, maxPeople() > 1);
    drewPose = people.length > 0;
    if (DEBUG) {
      window.bodytrackPeople = people.map(({ label, pose }) => ({
        label,
        x: (pose[23 * STRIDE] + pose[24 * STRIDE]) / 2,
        y: (pose[23 * STRIDE + 1] + pose[24 * STRIDE + 1]) / 2,
      }));
    }

    if (now - stats.textSince >= 250) {
      stats.textSince = now;
      const total = pointTotal() * Math.max(1, people.length);
      setText(statPoints, `${people.length ? stats.visible : 0} / ${total}`);
      setText(statPeople, people.length);
    }
    const elapsed = now - stats.since;
    if (elapsed >= 1000) {
      setText(statCamera, Math.round((stats.cameraFrames * 1000) / elapsed));
      setText(statFps, `${Math.round((stats.results * 1000) / elapsed)} FPS`);
      if (stats.results) {
        setText(statLatency, `${Math.round(stats.latency / stats.results)} ms`);
        setText(statInfer, `${(stats.infer / stats.results).toFixed(1)} ms`);
      }
      stats.since = now;
      stats.results = 0;
      stats.latency = 0;
      stats.infer = 0;
      stats.cameraFrames = 0;
    }
  }

  s.run = () => {
    const track = media?.getVideoTracks()[0];
    s.pipeline = 'video';
    if (track && !FORCE_VIDEO_PIPELINE && canStreamFrames()) {
      try {
        streamTrack = track.clone();
        // eslint-disable-next-line no-undef
        const processor = new MediaStreamTrackProcessor({ track: streamTrack, maxBufferSize: 1 });
        worker.postMessage({ type: 'stream', readable: processor.readable }, [processor.readable]);
        s.pipeline = 'stream';
      } catch (error) {
        console.warn('Direct frame stream unavailable, using the video element', error);
        streamTrack?.stop();
        streamTrack = null;
      }
    }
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
