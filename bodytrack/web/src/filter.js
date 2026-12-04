// Per-landmark One Euro filter with constant-velocity prediction.
//
// Speeds are measured in torso lengths per second (aspect-corrected), so the
// same settings behave the same whether you stand close or far from the camera.
// The filter cutoff rises with speed: still poses get heavy smoothing (no
// jitter), fast moves get almost none (no lag). Prediction then pushes each
// point forward by the time that has passed since its frame was captured, so
// the skeleton lines up with the live video instead of trailing it.

import { BASE_COUNT, STRIDE } from './skeleton.js';

const TAU = 2 * Math.PI;
const alpha = (cutoff, dt) => {
  const r = TAU * cutoff * dt;
  return r / (r + 1);
};
const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);

export const SMOOTHING = {
  off: null,
  light: { minCutoff: 0.9, beta: 4, dCutoff: 6 },
  strong: { minCutoff: 0.6, beta: 2, dCutoff: 6 },
};

// Picked with bodytrack/tools/filter-sim.mjs (grid search for the lowest
// error in motion at a given jitter at rest), backed off from the most
// aggressive values because real landmarks have outliers white noise lacks.
export const TUNING = {
  velocityCutoff: 12, // Hz, low-pass on the velocity used for prediction
  deadzone: 0.4, // torso/s below which nothing is predicted
  deadzoneRamp: 0.6, // torso/s over which prediction fades in
  maxPredictMs: 80,
};
const HOLD_MS = 160; // keep drawing a lost pose this long (at least)
const JUMP_TORSOS = 1.2; // a point moving further than this in one frame is re-seeded
const VISIBLE = 0.5;

export class PoseFilter {
  constructor(tuning = TUNING) {
    this.tuning = tuning;
    this.n = BASE_COUNT;
    this.pos = new Float32Array(this.n * 3);
    this.deriv = new Float32Array(this.n * 3);
    this.vel = new Float32Array(this.n * 3);
    this.vis = new Float32Array(this.n);
    this.out = new Float32Array(this.n * STRIDE);
    this.reset();
  }

  reset() {
    this.has = false;
    this.interval = 33; // ms between results, smoothed
    this.t = 0;
    this.seen = -Infinity;
    this.scale = 0.3;
    this.aspect = 1;
  }

  // Torso length (mid-shoulder to mid-hip) in frame-height units.
  measureScale(raw, aspect) {
    const p = (i, k) => raw[i * 5 + k];
    const minVis = Math.min(p(11, 3), p(12, 3), p(23, 3), p(24, 3));
    if (minVis < 0.3) {
      const shoulders = Math.hypot((p(11, 0) - p(12, 0)) * aspect, p(11, 1) - p(12, 1));
      return Math.min(p(11, 3), p(12, 3)) >= 0.3 ? shoulders * 1.6 : 0;
    }
    const sx = (p(11, 0) + p(12, 0)) / 2, sy = (p(11, 1) + p(12, 1)) / 2;
    const hx = (p(23, 0) + p(24, 0)) / 2, hy = (p(23, 1) + p(24, 1)) / 2;
    return Math.hypot((sx - hx) * aspect, sy - hy);
  }

  /**
   * @param {Float32Array} raw BASE_COUNT * 5 values: x, y, z, visibility, presence
   * @param {number} t capture time of the frame, ms (performance.now clock)
   * @param {number} aspect frame width / height
   * @param {{minCutoff:number,beta:number,dCutoff:number}|null} cfg
   */
  update(raw, t, aspect, cfg) {
    const { n, pos, deriv, vel, vis } = this;
    const measured = this.measureScale(raw, aspect);
    if (measured > 0.02) {
      this.scale = this.has ? this.scale + 0.2 * (measured - this.scale) : measured;
    }
    this.aspect = aspect;
    const fresh = !this.has || t - this.seen > this.hold() * 2 || t <= this.t;
    if (!fresh) this.interval += 0.1 * (Math.min(t - this.t, 1000) - this.interval);
    const dt = fresh ? 0 : clamp((t - this.t) / 1000, 0.001, 0.25);
    const scale = Math.max(this.scale, 0.04);

    for (let i = 0; i < n; i++) {
      const r = i * 5, o = i * 3;
      const v = raw[r + 3];
      const jump = Math.hypot((raw[r] - pos[o]) * aspect, raw[r + 1] - pos[o + 1]) / scale;
      if (fresh || jump > JUMP_TORSOS || (vis[i] < VISIBLE && v >= VISIBLE)) {
        pos[o] = raw[r];
        pos[o + 1] = raw[r + 1];
        pos[o + 2] = raw[r + 2];
        deriv.fill(0, o, o + 3);
        vel.fill(0, o, o + 3);
        vis[i] = v;
        continue;
      }

      let a = 1;
      if (cfg) {
        const ad = alpha(cfg.dCutoff, dt);
        for (let k = 0; k < 3; k++) {
          deriv[o + k] += ad * ((raw[r + k] - pos[o + k]) / dt - deriv[o + k]);
        }
        const speed = Math.hypot(deriv[o] * aspect, deriv[o + 1]) / scale;
        // Occluded points are noisier: smooth them harder.
        const trust = 0.4 + 0.6 * clamp(v, 0, 1);
        a = alpha((cfg.minCutoff + cfg.beta * speed) * trust, dt);
      }

      const av = alpha(this.tuning.velocityCutoff, dt);
      for (let k = 0; k < 3; k++) {
        const next = pos[o + k] + a * (raw[r + k] - pos[o + k]);
        vel[o + k] += av * ((next - pos[o + k]) / dt - vel[o + k]);
        pos[o + k] = next;
      }
      vis[i] += 0.5 * (v - vis[i]);
    }

    this.has = true;
    this.t = t;
    this.seen = t;
  }

  // A lost pose stays on screen for a few result intervals, so slow models
  // (heavy on CPU) don't flicker between results.
  hold() {
    return clamp(this.interval * 2.5, HOLD_MS, 700);
  }

  /**
   * Pose at time `now` (ms), predicted forward when `predict` is set.
   * Returns null when no pose was seen recently.
   */
  sample(now, predict) {
    if (!this.has || now - this.seen > this.hold()) return null;
    const { n, pos, vel, vis, out, aspect } = this;
    const scale = Math.max(this.scale, 0.04);
    const { deadzone, deadzoneRamp, maxPredictMs } = this.tuning;
    const h = predict ? clamp(now - this.t, 0, maxPredictMs) / 1000 : 0;
    const maxShift = 0.3 * scale;
    for (let i = 0; i < n; i++) {
      const o = i * 3, w = i * STRIDE;
      let dx = 0, dy = 0, dz = 0;
      if (h > 0) {
        const speed = Math.hypot(vel[o] * aspect, vel[o + 1]) / scale;
        // Dead zone: a still body stays perfectly still.
        const gain = clamp((speed - deadzone) / deadzoneRamp, 0, 1) * h;
        dx = vel[o] * gain;
        dy = vel[o + 1] * gain;
        dz = vel[o + 2] * gain;
        const shift = Math.hypot(dx * aspect, dy);
        if (shift > maxShift) {
          const s = maxShift / shift;
          dx *= s;
          dy *= s;
          dz *= s;
        }
      }
      out[w] = pos[o] + dx;
      out[w + 1] = pos[o + 1] + dy;
      out[w + 2] = pos[o + 2] + dz;
      out[w + 3] = vis[i];
    }
    return out;
  }
}
