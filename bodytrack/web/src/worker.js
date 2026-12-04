// Pose inference, off the main thread.
//
// Preferred input: the camera track's ReadableStream of VideoFrames
// (MediaStreamTrackProcessor), transferred here, so frames never touch the
// main thread or the <video> element. The stream holds one frame; when
// inference finishes, the next read returns the newest frame and older ones
// have already been dropped. Fallback input: ImageBitmaps posted by the page.

import { PoseLandmarker } from '@mediapipe/tasks-vision';
// Classic-worker build of the runtime (loaded with importScripts). 1.x ships
// SIMD only; every WebView since Chrome 91 has WebAssembly SIMD.
import wasmLoaderPath from '../node_modules/@mediapipe/tasks-vision/wasm/vision_wasm_internal.js?url';
import wasmBinaryPath from '../node_modules/@mediapipe/tasks-vision/wasm/vision_wasm_internal.wasm?url';
// The WebGPU build uses ONNX Runtime's native WebGPU backend; the default
// build's JS WebGPU kernels scramble RTMO's boxes and keypoints.
import * as ort from 'onnxruntime-web/webgpu';
import { APPEARANCE_SIZE, measureAppearance } from './appearance.js';
import { CROWD_SIZE, CrowdSchedule, decode, scannedRegions, writeInput } from './crowd.js';

const BASE = 33;
const origin = performance.timeOrigin;

let landmarker = null;
let delegate = 'GPU';
let model = 'full';
let forceCpu = false;
let forceGpu = false;
let loading = null;
let lastTs = 0;
let reader = null;
// On the CPU delegate, the frame is copied into the graph's image buffers;
// a 720p frame costs noticeably more than a 960-wide one and gains nothing
// once the model crops and resizes to 256x256.
let cpuMaxSide = 960;
let numPoses = 1;
let configuring = false;

// Clothing colours per person (appearance.js), sampled from a small copy of
// the frame: wider for crowds, where people are only a few pixels across.
let sampler = null;
let samplerContext = null;

function sampleFrame(source, width, height, sampleWidth) {
  const h = Math.max(1, Math.round((sampleWidth * height) / width));
  if (!sampler || sampler.width !== sampleWidth || sampler.height !== h) {
    sampler = new OffscreenCanvas(sampleWidth, h);
    samplerContext = sampler.getContext('2d', { willReadFrequently: true });
  }
  samplerContext.drawImage(source, 0, 0, sampleWidth, h);
  return { pixels: samplerContext.getImageData(0, 0, sampleWidth, h).data, w: sampleWidth, h };
}

// Arrival-time estimate for stream frames: VideoFrame.timestamp runs on its
// own clock, so track the smallest (read time - timestamp) seen recently.
// That gap belongs to a frame read the moment it arrived; adding it to any
// frame's timestamp gives when that frame arrived, even if it waited.
const offsets = new Float64Array(90).fill(Infinity);
let offsetIndex = 0;
function arrivalTime(frame, readAt) {
  if (frame.timestamp == null) return readAt;
  offsets[offsetIndex] = readAt - frame.timestamp / 1000;
  offsetIndex = (offsetIndex + 1) % offsets.length;
  let min = Infinity;
  for (const value of offsets) if (value < min) min = value;
  return Math.min(readAt, frame.timestamp / 1000 + min);
}

function pickDelegate() {
  if (forceCpu) return 'CPU';
  if (forceGpu) return 'GPU';
  try {
    const gl = new OffscreenCanvas(1, 1).getContext('webgl2');
    if (!gl) return 'CPU';
    const info = gl.getExtension('WEBGL_debug_renderer_info');
    const renderer = String(gl.getParameter(info?.UNMASKED_RENDERER_WEBGL ?? gl.RENDERER));
    gl.getExtension('WEBGL_lose_context')?.loseContext();
    return /swiftshader|llvmpipe|software/i.test(renderer) ? 'CPU' : 'GPU';
  } catch {
    return 'CPU';
  }
}

// With several people, accept weaker detections (people further away); the
// page only shows a person after a second sighting, so ghosts don't show.
function peopleOptions() {
  return { numPoses, minPoseDetectionConfidence: numPoses > 1 ? 0.4 : 0.5 };
}

async function setPeople(count) {
  numPoses = count;
  if (crowd || !landmarker || loading) return; // the running load picks it up
  configuring = true;
  try {
    await landmarker.setOptions(peopleOptions());
    self.postMessage({ type: 'ready', model, delegate, loadMs: 0 });
  } catch {
    load(model);
  } finally {
    configuring = false;
  }
}

async function create(wantDelegate) {
  return PoseLandmarker.createFromOptions({ wasmLoaderPath, wasmBinaryPath }, {
    baseOptions: {
      modelAssetPath: `/models/pose_landmarker_${model}.task`,
      delegate: wantDelegate,
    },
    runningMode: 'VIDEO',
    ...peopleOptions(),
    minPosePresenceConfidence: 0.5,
    // Below this the detector re-runs; 0.5 keeps the cheaper tracking path
    // through fast moves without holding on to a lost body.
    minTrackingConfidence: 0.5,
    outputSegmentationMasks: false,
  });
}

function load(nextModel, cpu = forceCpu) {
  model = nextModel;
  forceCpu = cpu;
  const job = (async () => {
    const started = performance.now();
    try {
      landmarker?.close();
    } catch {}
    landmarker = null;
    session?.release?.().catch?.(() => {});
    session = null;
    crowd = model === 'crowd';
    const make = crowd ? createCrowd : create;
    delegate = crowd ? pickCrowdDelegate() : pickDelegate();
    let made;
    try {
      made = await make(delegate);
    } catch (error) {
      if (delegate === 'CPU') throw error;
      delegate = 'CPU';
      made = await make(delegate);
    }
    if (loading !== job) {
      if (crowd) made.release?.();
      else made.close();
      return;
    }
    if (crowd) {
      session = made;
      schedule.reset();
      schedule.tilesPerFrame = MIN_TILES;
      passMs = 0;
    } else {
      landmarker = made;
    }
    loading = null;
    self.postMessage({ type: 'ready', model, delegate, loadMs: performance.now() - started });
  })();
  loading = job;
  job.catch((error) => {
    if (loading !== job) return; // superseded by a newer load
    loading = null;
    self.postMessage({ type: 'error', fatal: true, message: String(error?.message ?? error) });
  });
  return job;
}

function infer(source, frameTime, width, height) {
  if (crowd) return inferCrowd(source, frameTime, width, height);
  if (!landmarker || loading || configuring) return false;
  // VIDEO mode needs strictly increasing timestamps (ms).
  const ts = Math.max(frameTime, lastTs + 0.001);
  lastTs = ts;
  const started = performance.now();
  let result;
  try {
    result = landmarker.detectForVideo(source, ts);
  } catch (error) {
    if (delegate === 'CPU') throw error;
    // GPU path failed at run time (lost context, driver bug): continue on CPU.
    load(model, true);
    return false;
  }
  const done = performance.now();
  const poses = result.landmarks;
  const count = poses.length;
  const data = new Float32Array(count * BASE * 5);
  poses.forEach((points, n) => {
    for (let i = 0; i < BASE; i++) {
      const p = points[i];
      data.set([p.x, p.y, p.z, p.visibility ?? 1, p.presence ?? 1], (n * BASE + i) * 5);
    }
  });
  post(source, frameTime, width, height, started, done, count, data, numPoses > 1, null);
  return true;
}

// Sends one result to the page. Colours are only measured when there can be
// several people to tell apart.
function post(source, frameTime, width, height, started, done, count, data, wantLooks, regions) {
  let looks = null;
  let lookMs = 0;
  if (wantLooks && count) {
    try {
      const { pixels, w, h } = sampleFrame(source, width, height, crowd ? 480 : 96);
      const poses = [];
      for (let n = 0; n < count; n++) poses.push(data.subarray(n * BASE * 5, (n + 1) * BASE * 5));
      looks = measureAppearance(pixels, w, h, poses);
      lookMs = performance.now() - done;
    } catch {
      looks = null;
    }
  }
  self.postMessage(
    {
      type: 'pose',
      count,
      data,
      appearance: looks,
      appearanceSize: APPEARANCE_SIZE,
      regions,
      frameTime: frameTime + origin,
      readTime: started + origin,
      doneTime: performance.now() + origin,
      inferMs: done - started,
      lookMs,
      width,
      height,
      delegate,
    },
    looks ? [data.buffer, looks.buffer] : [data.buffer],
  );
}

// ---- Crowd engine (crowd.js): RTMO-t through ONNX Runtime, WebGPU or WASM.

let crowd = false;
let session = null;
const schedule = new CrowdSchedule();
// Tiles per frame: at least 3; more when a fast GPU would otherwise sit idle
// until the next camera frame (each person is then refreshed more often).
const MIN_TILES = 3;
const MAX_TILES = 7;
const FRAME_MS = 33;
let passMs = 0; // smoothed time per pass, tile preparation included
let tileCanvas = null;
let tileContext = null;

// The runtime's .wasm (WASM CPU + WebGPU) is emitted by Vite into /assets.
ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.min(4, navigator.hardwareConcurrency || 1) : 1;
ort.env.wasm.proxy = false;

async function createCrowd(wantDelegate) {
  const options = { graphOptimizationLevel: 'all' };
  if (wantDelegate === 'GPU') {
    const adapter = await navigator.gpu?.requestAdapter();
    if (!adapter) throw new Error('no WebGPU adapter');
    options.executionProviders = ['webgpu'];
  } else {
    options.executionProviders = ['wasm'];
  }
  const made = await ort.InferenceSession.create('/models/rtmo-t.onnx', options);
  // First run compiles the GPU shaders; do it now, not on the first frame.
  // On the GPU it is also a self-test: the demo photo has one person, and a
  // driver that computes this model wrong finds several (or none).
  const input = new Float32Array(3 * CROWD_SIZE * CROWD_SIZE);
  if (wantDelegate === 'GPU') {
    const photo = await createImageBitmap(await (await fetch('/demo-body.webp')).blob());
    const canvas = new OffscreenCanvas(CROWD_SIZE, CROWD_SIZE);
    const context = canvas.getContext('2d', { willReadFrequently: true });
    context.drawImage(photo, 0, 0, CROWD_SIZE, CROWD_SIZE);
    photo.close();
    writeInput(context.getImageData(0, 0, CROWD_SIZE, CROWD_SIZE).data, input, 0);
  }
  const out = await made.run({ input: new ort.Tensor('float32', input, [1, 3, CROWD_SIZE, CROWD_SIZE]) });
  if (wantDelegate === 'GPU') {
    const dets = out.dets.data;
    let found = 0;
    for (let i = 4; i < dets.length; i += 5) if (dets[i] > 0.5) found++;
    if (found !== 1) {
      made.release?.();
      throw new Error(`WebGPU self-test found ${found} people in the demo photo, not 1`);
    }
  }
  return made;
}

function pickCrowdDelegate() {
  if (forceCpu) return 'CPU';
  if (forceGpu) return 'GPU';
  return 'gpu' in navigator ? 'GPU' : 'CPU';
}

async function inferCrowd(source, frameTime, width, height) {
  if (!session || loading) return false;
  const started = performance.now();
  const tiles = schedule.tiles(width, height);
  if (!tileCanvas) {
    tileCanvas = new OffscreenCanvas(CROWD_SIZE, CROWD_SIZE);
    tileContext = tileCanvas.getContext('2d', { willReadFrequently: true });
  }
  const input = new Float32Array(tiles.length * 3 * CROWD_SIZE * CROWD_SIZE);
  tiles.forEach((tile, slot) => {
    tileContext.drawImage(source, tile.x, tile.y, tile.w, tile.h, 0, 0, CROWD_SIZE, CROWD_SIZE);
    writeInput(tileContext.getImageData(0, 0, CROWD_SIZE, CROWD_SIZE).data, input, slot);
  });
  let out;
  try {
    out = await session.run({ input: new ort.Tensor('float32', input, [tiles.length, 3, CROWD_SIZE, CROWD_SIZE]) });
  } catch (error) {
    if (delegate === 'CPU') throw error;
    load(model, true); // GPU failed at run time: continue on the CPU
    return false;
  }
  const done = performance.now();
  const people = decode(out.dets.data, out.keypoints.data, tiles.length, out.dets.dims[1], tiles, width, height);
  out.dets.dispose?.();
  out.keypoints.dispose?.();

  schedule.after(people);
  const perPass = (done - started) / tiles.length;
  passMs = passMs ? passMs + 0.2 * (perPass - passMs) : perPass;
  schedule.tilesPerFrame = Math.max(MIN_TILES, Math.min(MAX_TILES, Math.floor(FRAME_MS / passMs) - 1));

  const count = people.length;
  const data = new Float32Array(count * BASE * 5);
  people.forEach((p, n) => data.set(p.raw, n * BASE * 5));
  // Where a person of a given size would have been found this frame, so the
  // tracker doesn't count people in unscanned tiles as lost.
  const regions = scannedRegions(tiles, width, height);
  post(source, frameTime, width, height, started, done, count, data, true, regions);
  return true;
}

async function pump(readable) {
  reader = readable.getReader();
  for (;;) {
    let chunk;
    try {
      chunk = await reader.read();
    } catch {
      break;
    }
    if (chunk.done) break;
    const frame = chunk.value;
    const readAt = performance.now();
    if ((frame.rotation ?? 0) !== 0 || frame.flip === true) {
      // Pixels are not in display orientation; the page's video path is.
      frame.close();
      self.postMessage({ type: 'rotated' });
      reader.cancel().catch(() => {});
      break;
    }
    try {
      const t = arrivalTime(frame, readAt);
      const w = frame.displayWidth, h = frame.displayHeight;
      const k = cpuMaxSide > 0 && delegate === 'CPU' && !crowd ? cpuMaxSide / Math.max(w, h) : 1;
      if (crowd) {
        await infer(frame, t, w, h);
      } else if (k < 1 && landmarker && !loading) {
        const small = await createImageBitmap(frame, {
          resizeWidth: Math.round(w * k),
          resizeHeight: Math.round(h * k),
          resizeQuality: 'medium',
        });
        try {
          infer(small, t, small.width, small.height);
        } finally {
          small.close();
        }
      } else {
        infer(frame, t, w, h);
      }
    } catch (error) {
      self.postMessage({ type: 'error', fatal: true, message: String(error?.message ?? error) });
    } finally {
      frame.close();
    }
  }
  reader = null;
}

self.onmessage = ({ data: msg }) => {
  switch (msg.type) {
    case 'people':
      setPeople(msg.count);
      break;
    case 'load':
      if (Number.isFinite(msg.cpuMaxSide)) cpuMaxSide = msg.cpuMaxSide;
      if (Number.isFinite(msg.people)) numPoses = msg.people;
      forceGpu = Boolean(msg.forceGpu);
      // Once the GPU has failed at run time, later loads stay on the CPU.
      load(msg.model, forceCpu || Boolean(msg.forceCpu));
      break;
    case 'stream':
      pump(msg.readable);
      break;
    case 'frame': {
      const frame = msg.frame;
      (async () => {
        try {
          const t = msg.frameTime - origin;
          if (!(await infer(frame, t, frame.width, frame.height))) {
            self.postMessage({ type: 'skipped' });
          }
        } catch (error) {
          self.postMessage({ type: 'error', fatal: true, message: String(error?.message ?? error) });
        } finally {
          frame.close();
        }
      })();
      break;
    }
    case 'stop':
      reader?.cancel().catch(() => {});
      break;
  }
};
