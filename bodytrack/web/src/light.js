// Low light: how bright the scene is, and how much to brighten what the
// models see when it is dim (the preview is left alone). Pose models are
// trained on well-exposed photos; a dark, flat frame loses people that the
// same frame, brightened, still shows. Brightening is a plain gain with a
// little contrast (CSS `brightness()` then `contrast()`), so the worker can
// do it while drawing a frame (canvas filter, on the GPU) and the Node
// simulations can do exactly the same on pixels.
//
// Shared by the worker and the simulations.

export const LIGHT_W = 32; // thumbnail measured for the light level
export const LIGHT_H = 18;
const TARGET = 0.35; // mean brightness the models get, at most
const MAX_GAIN = 4;
// Below this, leave the frame alone: an ordinary indoor scene (mean ~0.3)
// gains nothing from brightening and gets a few more false detections.
const MIN_GAIN = 1.5;

/**
 * Mean and 95th percentile of the luma of an RGBA thumbnail, 0–1.
 * @param {Uint8ClampedArray|Uint8Array} pixels
 */
export function measureLight(pixels) {
  const n = pixels.length / 4;
  const hist = new Uint32Array(64);
  let sum = 0;
  for (let k = 0; k < pixels.length; k += 4) {
    const y = 0.299 * pixels[k] + 0.587 * pixels[k + 1] + 0.114 * pixels[k + 2];
    sum += y;
    hist[Math.min(63, y >> 2)]++;
  }
  let seen = 0, p95 = 1;
  for (let i = 0; i < 64; i++) {
    seen += hist[i];
    if (seen >= 0.95 * n) {
      p95 = (i + 1) / 64;
      break;
    }
  }
  return { mean: sum / n / 255, p95 };
}

/**
 * How to brighten a frame of this light level, or null to leave it.
 * `strength` 1 is the default; the Low light camera mode uses more.
 * A bright lamp in the picture (high 95th percentile) limits the gain, so
 * the scene isn't burnt out around it.
 */
export function lightBoost({ mean, p95 }, strength = 1) {
  const gain = Math.min(MAX_GAIN * strength, (TARGET * Math.min(strength, 1.25)) / Math.max(mean, 0.01), 1.15 / Math.max(p95, 0.05));
  if (!(gain >= MIN_GAIN)) return null;
  // A little contrast back: gain alone leaves a dark scene grey and flat.
  return { gain: Math.round(gain * 20) / 20, contrast: 1.1 };
}

/** Canvas filter for a boost (CanvasRenderingContext2D.filter). */
export function boostFilter(boost) {
  return boost ? `brightness(${boost.gain}) contrast(${boost.contrast})` : 'none';
}

/** The same as boostFilter, on RGBA pixels in place (for the simulations). */
export function applyBoost(pixels, boost) {
  if (!boost) return pixels;
  const lut = new Uint8ClampedArray(256);
  for (let v = 0; v < 256; v++) {
    const b = Math.min(1, (v / 255) * boost.gain);
    lut[v] = Math.round(255 * ((b - 0.5) * boost.contrast + 0.5));
  }
  for (let k = 0; k < pixels.length; k += 4) {
    pixels[k] = lut[pixels[k]];
    pixels[k + 1] = lut[pixels[k + 1]];
    pixels[k + 2] = lut[pixels[k + 2]];
  }
  return pixels;
}
