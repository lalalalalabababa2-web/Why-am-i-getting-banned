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
const BODY = [11, 12, 23, 24]; // shoulders and hips: where the body is going
const MAX_DRIFT = 2; // torsos the whole body may be carried on past its last result

export const TUNING = {
  velocityCutoff: 12, // Hz, low-pass on the velocity used for prediction
  deadzone: 0.8, // torso/s below which nothing is predicted
  deadzoneRamp: 0.6, // torso/s over which prediction fades in
  maxPredictMs: 80, // limbs (motion relative to the body) are predicted this far at most
  maxLimbShift: 0.3, // torsos: and moved this far at most
  // Glitch rejection: a point that lands further from where it was heading
  // than a body part can move (glitchSpeed torso/s, at least glitchMin
  // torsos) while the rest of the body agrees with its prediction is a
  // misdetection. It is held on its prediction for up to glitchFrames
  // results; if it is still there after that, it was real and the point
  // jumps to it. glitchFrames 0 turns this off.
  glitchSpeed: 12,
  glitchMin: 0.45,
  glitchFrames: 2,
};
const HOLD_MS = 160; // keep drawing a lost pose this long (at least)
const VISIBLE = 0.5;

export class PoseFilter {
  constructor(tuning = TUNING) {
    this.tuning = tuning;
    this.n = BASE_COUNT;
    this.pos = new Float32Array(this.n * 3);
    this.deriv = new Float32Array(this.n * 3);
    this.vel = new Float32Array(this.n * 3);
    this.vis = new Float32Array(this.n);
    this.glitch = new Uint8Array(this.n);
    this.jumps = new Float32Array(this.n);
    this.out = new Float32Array(this.n * STRIDE);
    this.reset();
  }

  reset() {
    this.has = false;
    this.interval = 33; // ms between results, smoothed
    this.updates = 0; // results since the last fresh start
    this.t = 0;
    this.seen = -Infinity;
    this.arrived = -Infinity;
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
   * @param {number} [arrived] when the result reached the page, ms; the hold
   *   on screen counts from here, so slow multi-person frames don't flicker
   */
  update(raw, t, aspect, cfg, arrived = t) {
    const { n, pos, deriv, vel, vis } = this;
    const measured = this.measureScale(raw, aspect);
    if (measured > 0.02) {
      this.scale = this.has ? this.scale + 0.2 * (measured - this.scale) : measured;
    }
    this.aspect = aspect;
    // Start over after a long gap. Crowd tracks are refreshed only every few
    // results by design, so a gap under a second keeps the speed.
    const fresh = !this.has || t - this.seen > Math.max(this.hold() * 2, 1500) || t <= this.t;
    if (!fresh) {
      const gap = Math.min(t - this.t, 1500);
      this.interval = this.updates === 1 ? Math.max(this.interval, gap) : this.interval + 0.2 * (gap - this.interval);
    }
    this.updates = fresh ? 1 : this.updates + 1;
    const dt = fresh ? 0 : clamp((t - this.t) / 1000, 0.001, 1);
    const scale = Math.max(this.scale, 0.04);
    const { glitch, jumps } = this;

    // How far each point landed from where it was heading, in torsos.
    let counted = 0;
    for (let i = 0; i < n; i++) {
      const r = i * 5, o = i * 3;
      jumps[i] = fresh
        ? 0
        : Math.hypot((raw[r] - pos[o] - vel[o] * dt) * aspect, raw[r + 1] - pos[o + 1] - vel[o + 1] * dt) / scale;
      if (raw[r + 3] >= VISIBLE) counted++;
    }
    const { glitchSpeed, glitchMin, glitchFrames } = this.tuning;
    const limit = Math.max(glitchMin, glitchSpeed * dt);
    // The body as a whole agrees with its prediction when the median visible
    // point does; then a lone far-off point is a glitch, not a move.
    let bodySteady = false;
    if (!fresh && counted >= 8) {
      const visible = [];
      for (let i = 0; i < n; i++) if (raw[i * 5 + 3] >= VISIBLE) visible.push(jumps[i]);
      visible.sort((a, b) => a - b);
      bodySteady = visible[visible.length >> 1] < limit * 0.35;
    }

    for (let i = 0; i < n; i++) {
      const r = i * 5, o = i * 3;
      const v = raw[r + 3];
      if (!fresh && bodySteady && jumps[i] > limit && glitch[i] < glitchFrames && vis[i] >= VISIBLE) {
        // Hold on the prediction, and trust this point a little less.
        glitch[i]++;
        for (let k = 0; k < 3; k++) {
          pos[o + k] += vel[o + k] * dt * 0.5;
          vel[o + k] *= 0.5;
        }
        vis[i] *= 0.85;
        continue;
      }
      if (fresh || jumps[i] > limit || (vis[i] < VISIBLE && v >= VISIBLE)) {
        pos[o] = raw[r];
        pos[o + 1] = raw[r + 1];
        pos[o + 2] = raw[r + 2];
        deriv.fill(0, o, o + 3);
        vel.fill(0, o, o + 3);
        vis[i] = v;
        glitch[i] = 0;
        continue;
      }
      glitch[i] = 0;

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
    this.arrived = arrived;
  }

  /**
   * Where each point should be at time t (ms) by its velocity alone, for
   * matching new detections to this body. Fills `out` with x, y, z, visibility.
   */
  expected(t, out = new Float32Array(this.n * STRIDE)) {
    const { n, pos, vel, vis } = this;
    const h = clamp(t - this.t, 0, 600) / 1000;
    for (let i = 0; i < n; i++) {
      const o = i * 3, w = i * STRIDE;
      out[w] = pos[o] + vel[o] * h;
      out[w + 1] = pos[o + 1] + vel[o + 1] * h;
      out[w + 2] = pos[o + 2] + vel[o + 2] * h;
      out[w + 3] = vis[i];
    }
    return out;
  }

  // A lost pose stays on screen for a few result intervals, so slow models
  // (heavy on CPU) don't flicker between results.
  hold() {
    return clamp(this.interval * 2.5, HOLD_MS, 1200);
  }

  /**
   * Pose at time `now` (ms), predicted forward when `predict` is set.
   * Returns null when no pose was seen recently.
   */
  sample(now, predict) {
    if (!this.has || now - this.arrived > this.hold()) return null;
    const { n, pos, vel, vis, out, aspect } = this;
    const scale = Math.max(this.scale, 0.04);
    const { deadzone, deadzoneRamp, maxPredictMs, maxLimbShift } = this.tuning;
    const ahead = predict ? Math.max(0, now - this.t) / 1000 : 0;
    const h = Math.min(ahead, maxPredictMs / 1000);
    // Two parts. The whole body (mean of shoulders and hips) is carried on at
    // its own speed for the whole time since the result: a runner covers a
    // torso length or more in the latency, and a body's path is predictable.
    // Each point's motion relative to the body (limbs) is predicted only a
    // short way and capped: a punch or a kick stops dead.
    let bvx = 0, bvy = 0, bvz = 0, used = 0;
    for (const i of BODY) {
      if (vis[i] < VISIBLE) continue;
      bvx += vel[i * 3];
      bvy += vel[i * 3 + 1];
      bvz += vel[i * 3 + 2];
      used++;
    }
    if (used >= 2) {
      bvx /= used;
      bvy /= used;
      bvz /= used;
    } else {
      bvx = bvy = bvz = 0;
    }
    let bx = 0, by = 0, bz = 0;
    if (ahead > 0 && used >= 2) {
      const speed = Math.hypot(bvx * aspect, bvy) / scale;
      // Dead zone: a still body stays perfectly still.
      const gain = clamp((speed - deadzone) / deadzoneRamp, 0, 1) * ahead;
      bx = bvx * gain;
      by = bvy * gain;
      bz = bvz * gain;
      const shift = Math.hypot(bx * aspect, by);
      if (shift > MAX_DRIFT * scale) {
        const k = (MAX_DRIFT * scale) / shift;
        bx *= k;
        by *= k;
        bz *= k;
      }
    }
    const maxShift = maxLimbShift * scale;
    for (let i = 0; i < n; i++) {
      const o = i * 3, w = i * STRIDE;
      let dx = 0, dy = 0, dz = 0;
      if (h > 0) {
        const rx = vel[o] - bvx, ry = vel[o + 1] - bvy, rz = vel[o + 2] - bvz;
        const speed = Math.hypot(rx * aspect, ry) / scale;
        const gain = clamp((speed - deadzone) / deadzoneRamp, 0, 1) * h;
        dx = rx * gain;
        dy = ry * gain;
        dz = rz * gain;
        const shift = Math.hypot(dx * aspect, dy);
        if (shift > maxShift) {
          const k = maxShift / shift;
          dx *= k;
          dy *= k;
          dz *= k;
        }
      }
      out[w] = pos[o] + dx + bx;
      out[w + 1] = pos[o + 1] + dy + by;
      out[w + 2] = pos[o + 2] + dz + bz;
      out[w + 3] = vis[i];
    }
    return out;
  }
}
