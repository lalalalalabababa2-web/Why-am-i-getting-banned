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

async function create(wantDelegate) {
  return PoseLandmarker.createFromOptions({ wasmLoaderPath, wasmBinaryPath }, {
    baseOptions: {
      modelAssetPath: `/models/pose_landmarker_${model}.task`,
      delegate: wantDelegate,
    },
    runningMode: 'VIDEO',
    numPoses: 1,
    minPoseDetectionConfidence: 0.5,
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
    delegate = pickDelegate();
    let made;
    try {
      made = await create(delegate);
    } catch (error) {
      if (delegate === 'CPU') throw error;
      delegate = 'CPU';
      made = await create(delegate);
    }
    if (loading !== job) {
      made.close();
      return;
    }
    landmarker = made;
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
  if (!landmarker || loading) return false;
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
  const points = result.landmarks[0];
  let data = null;
  if (points) {
    data = new Float32Array(BASE * 5);
    for (let i = 0; i < BASE; i++) {
      const p = points[i];
      data.set([p.x, p.y, p.z, p.visibility ?? 1, p.presence ?? 1], i * 5);
    }
  }
  self.postMessage(
    {
      type: 'pose',
      data,
      frameTime: frameTime + origin,
      readTime: started + origin,
      doneTime: done + origin,
      inferMs: done - started,
      width,
      height,
      delegate,
    },
    data ? [data.buffer] : [],
  );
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
      const k = cpuMaxSide > 0 && delegate === 'CPU' ? cpuMaxSide / Math.max(w, h) : 1;
      if (k < 1 && landmarker && !loading) {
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
    case 'load':
      if (Number.isFinite(msg.cpuMaxSide)) cpuMaxSide = msg.cpuMaxSide;
      forceGpu = Boolean(msg.forceGpu);
      // Once the GPU has failed at run time, later loads stay on the CPU.
      load(msg.model, forceCpu || Boolean(msg.forceCpu));
      break;
    case 'stream':
      pump(msg.readable);
      break;
    case 'frame': {
      const frame = msg.frame;
      try {
        const t = msg.frameTime - origin;
        if (!infer(frame, t, frame.width, frame.height)) {
          self.postMessage({ type: 'skipped' });
        }
      } catch (error) {
        self.postMessage({ type: 'error', fatal: true, message: String(error?.message ?? error) });
      } finally {
        frame.close();
      }
      break;
    }
    case 'stop':
      reader?.cancel().catch(() => {});
      break;
  }
};
