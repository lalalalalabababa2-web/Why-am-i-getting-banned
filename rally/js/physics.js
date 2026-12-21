// Rigid body on four sprung wheels, stepped at 480 Hz. Combined-slip tyres, turbo engine, six gears, 4WD.
(function (root) {
'use strict';
const { clamp, sstep } = Track, HZ = 480, DT = 1 / HZ, G = 9.81;
const M = 1280, IP = 1750, IY = 1900, IR = 560;                       // kg, pitch / yaw / roll inertia
const WR = .325, FZ = -1.27, RZ = 1.27, TW = .79, L0 = .24, ATT = -.17; // wheel radius, axles, half track, travel, mount height
const GEARS = [3.25, 2.25, 1.68, 1.32, 1.08, .90], FINAL = 4.75, REV = -3.4;
const MU = { tar: 1.10, water: .66, gravel: .80, grass: .58 }, DRAG = { tar: 0, water: 950, gravel: 160, grass: 620 };
const torque = r => 560 * sstep(900, 3400, r) * (1 - .42 * sstep(5200, 7900, r));

class Car {
  constructor(track) { this.T = track; this.q4 = [0, 1, 2, 3].map(() => ({ i: 0, s: 0, d: 0 })); this.pq = { i: 0, s: 0, d: 0 }; this.w = [0, 1, 2, 3].map(i => ({ x: i & 1 ? TW : -TW, z: i < 2 ? FZ : RZ, front: i < 2, om: 0, c: 0, load: 0, slip: 0, surf: 'tar', h: 0, nx: 0, ny: 1, nz: 0, spin: 0 })); this.place(6); }
  place(s, d) {
    const o = this.T.at(s, {}); d = d || 0; const x = o.x + Math.cos(o.h) * d, z = o.z + Math.sin(o.h) * d;
    this.p = [x, 0, z]; this.v = [0, 0, 0]; this.a = [0, 0, 0]; this.om = [0, 0, 0];
    this.q = [0, Math.sin(-o.h / 2), 0, Math.cos(-o.h / 2)];
    this.pq.i = s / Track.DS; this.q4.forEach(q => q.i = this.pq.i); this.p[1] = this.T.height(x, z, s, d) + .62;
    this.w.forEach(w => { w.om = 0; w.pc = null; }); this.steer = 0; this.rpm = 1100; this.gear = 1; this.shiftT = 0; this.boost = 0; this.speed = 0; this.hit = 0; this.acc = 0; this.air = 0; this.events = []; this.lim = 0;
    this.basis(); this.s = s; this.d = d;
  }
  basis() { const [x, y, z, w] = this.q; this.R = [1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w)]; this.U = [2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w)]; this.B = [2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y)]; }
  // in: steer -1..1, gas, brake, hand 0..1, hold (start line)
  update(dt, inp) {
    this.acc += Math.min(dt, .1); this.scan(inp);
    const v0 = this.v.slice(), n = Math.floor(this.acc * HZ); this.acc -= n * DT;
    for (let i = 0; i < n; i++) this.step(inp);
    if (n) { const k = 1 / (n * DT), a = [0, 1, 2].map(i => (this.v[i] - v0[i]) * k); this.gx = a[0] * this.R[0] + a[1] * this.R[1] + a[2] * this.R[2]; this.gy = a[0] * this.U[0] + a[1] * this.U[1] + a[2] * this.U[2]; this.gz = a[0] * this.B[0] + a[1] * this.B[1] + a[2] * this.B[2]; }
    this.collide();
  }
  scan(inp) { // once a frame: road under each wheel as a plane, the 480 Hz loop then samples heights
    const T = this.T, R = this.R, B = this.B, U = this.U, p = this.p;
    T.project(p[0], p[2], this.pq); this.s = this.pq.s; this.d = this.pq.d;
    this.w.forEach((w, i) => {
      const x = p[0] + R[0] * w.x + U[0] * ATT + B[0] * w.z, z = p[2] + R[2] * w.x + U[2] * ATT + B[2] * w.z, q = this.q4[i], e = .22;
      T.project(x, z, q); const h = T.height(x, z, q.s, q.d); T.at(q.s, this.o = this.o || {}); const ch = Math.cos(this.o.h), sh = Math.sin(this.o.h);
      const hs = T.height(x + sh * e, z - ch * e, q.s + e, q.d) - h, hd = T.height(x + ch * e, z + sh * e, q.s, q.d + e) - h;
      const gx = (hs * sh + hd * ch) / e, gz = (-hs * ch + hd * sh) / e, l = 1 / Math.hypot(gx, 1, gz); w.nx = -gx * l; w.ny = l; w.nz = -gz * l;
      const sf = T.surface(x, z, q.d); if (sf === 'water' && w.surf !== 'water' && this.speed > 7 && w.load > 200) this.events.push(['splash', w.x, this.speed]); w.surf = sf;
    });
  }
  step(inp) {
    const T = this.T, p = this.p, v = this.v, R = this.R, U = this.U, B = this.B, om = this.om;
    const vf = -(v[0] * B[0] + v[1] * B[1] + v[2] * B[2]), vr = v[0] * R[0] + v[1] * R[1] + v[2] * R[2]; this.speed = Math.hypot(v[0], v[1], v[2]);
    // steering: lock shrinks with speed, caster pulls the wheels towards where the car is going
    const lock = .60 / (1 + Math.max(0, vf) * .052), beta = vf > 4 ? Math.atan2(vr, vf) : 0;
    const want = clamp(inp.steer * lock + clamp(beta, -.5, .5) * .62, -.62, .62); this.steer += clamp(want - this.steer, -3.2 * DT, 3.2 * DT);
    // gearbox
    const gr = this.gear > 0 ? GEARS[this.gear - 1] : REV, ratio = gr * FINAL, wavg = (this.w[0].om + this.w[1].om + this.w[2].om + this.w[3].om) / 4;
    const locked = Math.abs(wavg * ratio) * 9.549, slipIn = this.gear === 1 || this.gear < 0; let gas = inp.gas, brake = inp.brake;
    if (this.gear < 0) { gas = inp.brake; brake = inp.gas; }
    const flare = slipIn ? 1100 + gas * 3300 * (1 - sstep(0, 11, Math.abs(vf))) : 1100, target = this.shiftT > 0 ? Math.max(1100, locked) : inp.hold ? 1100 + gas * 3600 : Math.max(flare, locked);
    this.rpm += (target - this.rpm) * Math.min(1, DT * 26);
    if (this.shiftT > 0) this.shiftT -= DT;
    else if (!inp.hold) {
      if (this.gear > 0) {
        const grounded = this.w[0].load + this.w[3].load > 500;
        if (locked > 7050 && this.gear < 6 && vf * 9.549 * ratio / WR > 6750) this.shift(1); else if (this.gear > 1 && vf / WR * 9.549 * ratio < (gas > .5 ? 4400 : 3700) && grounded) this.shift(-1);
        if (vf < 1 && inp.brake > .3 && inp.gas < .1) { this.revT = (this.revT || 0) + DT; if (this.revT > .35) { this.gear = -1; this.revT = 0; } } else this.revT = 0;
      } else if (inp.gas > .1 && vf > -1.5) { this.gear = 1; }
    }
    this.boost += ((gas > .2 && this.rpm > 2400 ? gas : 0) - this.boost) * DT * (gas > .2 ? 2.6 : 7);
    this.lim = this.rpm > 7500 ? 1 : 0;
    let drive = 0; if (this.shiftT <= 0 && !inp.hold) drive = this.lim ? 0 : gas * torque(this.rpm) * (.62 + .38 * this.boost) * ratio * .9 - (1 - gas) * 34 * Math.min(1, Math.abs(wavg) * .1) * Math.abs(ratio) * Math.sign(wavg || 1) * .9;
    let Fx = 0, Fy = -M * G, Fz = 0, tx = 0, ty = 0, tz = 0;
    // body roll stiffness between the wheels of an axle
    const W = this.w, arb = [(W[0].c - W[1].c) * 15000, (W[2].c - W[3].c) * 12500]; let ground = 0;
    for (let i = 0; i < 4; i++) {
      const w = W[i], rx = R[0] * w.x + U[0] * ATT + B[0] * w.z, ry = R[1] * w.x + U[1] * ATT + B[1] * w.z, rz = R[2] * w.x + U[2] * ATT + B[2] * w.z;
      const ax = p[0] + rx, ay = p[1] + ry, az = p[2] + rz, q = this.q4[i]; T.project(ax, az, q);
      const gh = T.height(ax, az, q.s, q.d), un = Math.max(.35, U[1]); let c = L0 + WR - (ay - gh) / un;
      const pc = w.pc == null ? c : w.pc; w.pc = c; if (c <= 0 || U[1] < .1) { w.c = 0; w.load = 0; w.slip = 0; w.om += (drive / 4) / 3 * DT; w.om *= 1 - DT * (.5 + brake * 30); w.spin += w.om * DT; continue; }
      ground++; const cd = clamp((c - pc) * HZ, -4, 4); w.c = c;
      let N = 41000 * c + (cd > 0 ? 3000 : 4300) * cd + (c > .19 ? (c - .19) * 190000 : 0) + (i & 1 ? -1 : 1) * arb[i >> 1]; N = clamp(N, 0, 26000); w.load = N;
      // wheel heading on the ground plane
      const st = w.front ? this.steer : 0, cs = Math.cos(st), sn = Math.sin(st); let fx = -B[0] * cs + R[0] * sn, fy = -B[1] * cs + R[1] * sn, fz = -B[2] * cs + R[2] * sn;
      const dn = fx * w.nx + fy * w.ny + fz * w.nz; fx -= w.nx * dn; fy -= w.ny * dn; fz -= w.nz * dn; const fl = 1 / Math.hypot(fx, fy, fz); fx *= fl; fy *= fl; fz *= fl;
      const sx = fy * w.nz - fz * w.ny, sy = fz * w.nx - fx * w.nz, sz = fx * w.ny - fy * w.nx;         // forward x normal = right
      // contact patch velocity
      const cx = rx - U[0] * (L0 + WR - c), cy = ry - U[1] * (L0 + WR - c), cz = rz - U[2] * (L0 + WR - c);
      const vx = v[0] + om[1] * cz - om[2] * cy, vy = v[1] + om[2] * cx - om[0] * cz, vz = v[2] + om[0] * cy - om[1] * cx;
      const vl = vx * fx + vy * fy + vz * fz, vs = vx * sx + vy * sy + vz * sz, ref = Math.max(Math.abs(vl), 3.2);
      const mu = MU[w.surf] * (1 - .000009 * (N - 3200)), kx = (w.om * WR - vl) / ref / .095, ky = -vs / ref / (w.front ? .155 : .138), k = Math.hypot(kx, ky) + 1e-5;
      const f = mu * N * Math.sin(1.52 * Math.atan(1.25 * k)) / k, fl_ = f * kx, fs = f * ky; w.slip = k > 1 ? (k - 1) * Math.min(1, (Math.abs(vs) + Math.abs(w.om * WR - vl)) / 5) : 0; w.vs = vs;
      const px = fx * fl_ + sx * fs + w.nx * N, py = fy * fl_ + sy * fs + w.ny * N, pz = fz * fl_ + sz * fs + w.nz * N;
      Fx += px; Fy += py; Fz += pz; const lift = .74; // forces act a little above the patch: soft roll centre, keeps the car on its wheels
      const lx = cx * 1, ly = cy * lift, lz = cz * 1; tx += ly * pz - lz * py; ty += lz * px - lx * pz; tz += lx * py - ly * px;
      // spin, brakes, handbrake on the rear
      let tq = drive * (w.front ? .235 : .265) - fl_ * WR; const ow = W[i ^ 1].om, oa = (W[0].om + W[1].om + W[2].om + W[3].om) / 4; tq += (ow - w.om) * 38 + (oa - w.om) * 26;
      const I = 1.35 + (this.shiftT > 0 || inp.hold ? 0 : .055 * ratio * ratio / 4); w.om += tq / I * DT;
      const slipping = -kx > 1.35 && Math.abs(vl) > 5, bt = (brake * (w.front ? 2700 : 1750) * (slipping ? .25 : 1) + (w.front ? 0 : inp.hand * 3600) + (inp.hold ? 4000 : 0) + 9) / I * DT; w.om = Math.abs(w.om) <= bt ? 0 : w.om - Math.sign(w.om) * bt;
      const dr = DRAG[w.surf] * Math.min(1, Math.abs(vl) / 6) * (w.surf === 'water' ? Math.min(1, Math.abs(vl) / 22) : 1); Fx -= fx * dr * Math.sign(vl); Fz -= fz * dr * Math.sign(vl);
      w.spin += w.om * DT;
    }
    this.air = ground ? 0 : this.air + DT;
    const sp = this.speed; Fx -= v[0] * sp * .52; Fy -= v[1] * sp * .3 + (ground ? sp * sp * .9 : 0); Fz -= v[2] * sp * .52;
    // to body axes for the inertia, plus a little yaw damping so a thumb can hold a slide
    let lp = tx * R[0] + ty * R[1] + tz * R[2], ly = tx * U[0] + ty * U[1] + tz * U[2], lr = tx * B[0] + ty * B[1] + tz * B[2];
    const wp = om[0] * R[0] + om[1] * R[1] + om[2] * R[2], wy = om[0] * U[0] + om[1] * U[1] + om[2] * U[2], wr = om[0] * B[0] + om[1] * B[1] + om[2] * B[2];
    if (ground) { ly -= wy * 1500 * (1 - .6 * inp.hand); } lp -= wp * 420 * (ground ? 1 : 3); lr -= wr * 320;
    lp /= IP; ly /= IY; lr /= IR;
    for (let i = 0; i < 3; i++) { om[i] += (R[i] * lp + U[i] * ly + B[i] * lr) * DT; v[i] += [Fx, Fy, Fz][i] / M * DT; p[i] += v[i] * DT; }
    if (inp.hold) { v[0] *= .98; v[2] *= .98; }
    const Q = this.q, h = DT / 2, [x, y, z, w_] = Q; Q[0] += h * (om[0] * w_ + om[1] * z - om[2] * y); Q[1] += h * (om[1] * w_ + om[2] * x - om[0] * z); Q[2] += h * (om[2] * w_ + om[0] * y - om[1] * x); Q[3] += h * (-om[0] * x - om[1] * y - om[2] * z);
    const l = 1 / Math.hypot(Q[0], Q[1], Q[2], Q[3]); Q[0] *= l; Q[1] *= l; Q[2] *= l; Q[3] *= l; this.basis();
    // belly on the ground
    const gh = T.height(p[0], p[2], this.pq.s, this.pq.d); if (p[1] < gh + .2) { p[1] = gh + .2; if (v[1] < 0) { if (v[1] < -2) this.thump(-v[1] * .4); v[1] *= -.15; } v[0] *= .995; v[2] *= .995; }
  }
  shift(d) { this.gear += d; this.shiftT = d > 0 ? .085 : .07; this.events.push([d > 0 ? 'up' : 'down']); }
  thump(k) { this.hit = Math.max(this.hit, k); this.events.push(['hit', k]); }
  collide() { // trunks and rocks as posts against a two-circle car
    const S = this.T.solid; let lo = 0, hi = S.length; const s0 = this.s - 14; while (lo < hi) { const m = lo + hi >> 1; if (S[m].s < s0) lo = m + 1; else hi = m; }
    for (let i = lo; i < S.length && S[i].s < this.s + 14; i++) for (const off of [-1.15, 0, 1.15]) {
      const o = S[i], cx = this.p[0] + this.B[0] * off, cz = this.p[2] + this.B[2] * off, dx = cx - o.x, dz = cz - o.z, r = .86 + o.r, d2 = dx * dx + dz * dz; if (d2 > r * r) continue;
      const d = Math.sqrt(d2) || .01, nx = dx / d, nz = dz / d, rx = cx - nx * .86 - this.p[0], rz = cz - nz * .86 - this.p[2];
      const vx = this.v[0] + this.om[1] * rz, vz = this.v[2] - this.om[1] * rx, vn = vx * nx + vz * nz; this.p[0] += nx * (r - d); this.p[2] += nz * (r - d); if (vn > 0) continue;
      const rn = rz * nx - rx * nz, j = -(1.18) * vn / (1 / M + rn * rn / IY), tx = -nz, tz = nx, vt = vx * tx + vz * tz, jt = -clamp(vt * M * .25, -j * .3, j * .3);
      this.v[0] += (nx * j + tx * jt) / M; this.v[2] += (nz * j + tz * jt) / M; this.om[1] += clamp((rz * (nx * j + tx * jt) - rx * (nz * j + tz * jt)) / IY, -2.5, 2.5); if (vn < -1) this.thump(Math.min(14, -vn));
    }
  }
}
// A driver for tests and for the menu background.
function bot(car, pace) {
  const T = car.T, o = {}, look = 7 + car.speed * .52; T.at(car.s + look, o); const dx = o.x - car.p[0], dz = o.z - car.p[2];
  const f = -(dx * car.B[0] + dz * car.B[2]), r = dx * car.R[0] + dz * car.R[2], ang = Math.atan2(r, f); let vmax = 58;
  for (let k = 0; k < 130; k += 4) { const i = Math.min(T.N - 1, (car.s + k) / Track.DS | 0), c = Math.abs(T.kap[i]) + 1e-4; vmax = Math.min(vmax, Math.sqrt(6.6 * pace / c + 2 * 5.2 * pace * k)); }
  const e = vmax - car.speed; return { steer: clamp(ang * 2.1 - car.om[1] * -.05, -1, 1), gas: clamp(e * .5, 0, 1), brake: clamp(-e * .35, 0, 1), hand: 0 };
}
root.Car = Car; root.bot = bot; root.WR = WR;
})(typeof window === 'undefined' ? globalThis : window);
