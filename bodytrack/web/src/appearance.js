// Clothing colours per person, for telling people apart and re-identifying
// someone who was hidden or left and came back: hue/saturation histograms
// (with grey bins for unsaturated colours) of the torso and the upper legs.
// Shared by the worker and the Node simulations.

const RAW = 5; // per landmark: x, y, z, visibility, presence
const HUE_BINS = 8;
const SAT_BINS = 2;
const GRAY_BINS = 4;
export const REGION_BINS = HUE_BINS * SAT_BINS + GRAY_BINS;
const REGIONS = [
  [11, 12, 24, 23], // torso: left shoulder, right shoulder, right hip, left hip
  [23, 24, 26, 25], // upper legs: hips to knees
];
export const REGION_COUNT = REGIONS.length;
export const APPEARANCE_SIZE = REGION_BINS * REGION_COUNT;

/**
 * @param {Uint8ClampedArray|Uint8Array} pixels RGBA, w × h (a small copy of the frame)
 * @param {Float32Array[]} poses 33 × RAW each, normalized to the frame
 * @returns {Float32Array} poses.length × APPEARANCE_SIZE, each region
 *   normalized on its own (all zeros when that region could not be seen)
 */
export function measureAppearance(pixels, w, h, poses) {
  const out = new Float32Array(poses.length * APPEARANCE_SIZE);
  poses.forEach((points, p) => {
    REGIONS.forEach((quad, r) => {
      if (quad.some((i) => points[i * RAW + 3] < 0.5)) return;
      const q = quad.map((i) => ({ x: points[i * RAW], y: points[i * RAW + 1] }));
      const base = p * APPEARANCE_SIZE + r * REGION_BINS;
      let total = 0;
      // A 6×8 grid inside the quad, kept off its edges (arms, background).
      for (let a = 0; a < 6; a++) {
        const u = 0.2 + (0.6 * (a + 0.5)) / 6;
        const tx = q[0].x + (q[1].x - q[0].x) * u, ty = q[0].y + (q[1].y - q[0].y) * u;
        const bx = q[3].x + (q[2].x - q[3].x) * u, by = q[3].y + (q[2].y - q[3].y) * u;
        for (let b = 0; b < 8; b++) {
          const v = 0.1 + (0.8 * (b + 0.5)) / 8;
          const ix = Math.floor((tx + (bx - tx) * v) * w);
          const iy = Math.floor((ty + (by - ty) * v) * h);
          if (ix < 0 || iy < 0 || ix >= w || iy >= h) continue;
          const k = (iy * w + ix) * 4;
          const red = pixels[k], green = pixels[k + 1], blue = pixels[k + 2];
          const max = Math.max(red, green, blue), min = Math.min(red, green, blue);
          const value = max / 255;
          const sat = max ? (max - min) / max : 0;
          let bin;
          if (sat < 0.25 || value < 0.15) {
            bin = HUE_BINS * SAT_BINS + Math.min(GRAY_BINS - 1, Math.floor(value * GRAY_BINS));
          } else {
            const d = max - min;
            let hue = max === red ? (green - blue) / d : max === green ? 2 + (blue - red) / d : 4 + (red - green) / d;
            hue = (hue / 6 + 1) % 1;
            bin = Math.min(HUE_BINS - 1, Math.floor(hue * HUE_BINS)) * SAT_BINS + (sat < 0.6 ? 0 : 1);
          }
          out[base + bin]++;
          total++;
        }
      }
      if (total) for (let i = 0; i < REGION_BINS; i++) out[base + i] /= total;
    });
  });
  return out;
}
