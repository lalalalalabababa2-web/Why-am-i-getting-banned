// Damage. The body is a lattice of nodes joined by beams that yield and stay bent. Trees have the bending strength
// of real wood, so thin ones snap and thick ones stop the car. Snapped trees and torn-off panels are rigid bodies.
(function (root) {
'use strict';
const { clamp, sstep } = Track, HZ = 480, DT = 1 / HZ, G = 9.81;
const NX = 7, NY = 4, NZ = 14, N = NX * NY * NZ, LO = [-.96, .18, -1.93], HI = [.96, 1.66, 2.03], OFF = -.663; // model y 0 = the ground at rest
const CELL = [(HI[0] - LO[0]) / (NX - 1), (HI[1] - LO[1]) / (NY - 1), (HI[2] - LO[2]) / (NZ - 1)], id = (x, y, z) => x + NX * (y + NY * z);
const RX = new Float32Array(N * 3), YF = new Float32Array(N), ON = new Uint8Array(N), MOB = new Float32Array(N), HULL = [];
for (let z = 0; z < NZ; z++) for (let y = 0; y < NY; y++) for (let x = 0; x < NX; x++) {
  const i = id(x, y, z), px = LO[0] + x * CELL[0], py = LO[1] + y * CELL[1], pz = LO[2] + z * CELL[2]; RX.set([px, py + OFF, pz], i * 3);
  ON[i] = y < 2 || (y === 2 && pz > -.7 && pz < 1.95) || (y === 3 && pz > -.25 && pz < 1.85 && x > 0 && x < NX - 1) ? 1 : 0;
  const front = pz < -1.05, bay = pz < -.6, rear = pz > 1.45; YF[i] = front ? 19e3 : bay ? 46e3 : rear ? 21e3 : y === 0 ? 95e3 : y === 3 ? 44e3 : 56e3; MOB[i] = front || rear ? 1 : bay ? .6 : .32;
  if (ON[i] && (x === 0 || x === 3 || x === 6 || y === 3 || (y === 2 && z % 2)) && (z % 2 || z === 0 || y === 3)) HULL.push(i);
}
const BM = []; for (let z = 0; z < NZ; z++) for (let y = 0; y < NY; y++) for (let x = 0; x < NX; x++) for (const [a, b, c] of [[1, 0, 0], [0, 1, 0], [0, 0, 1], [1, 0, 1], [1, 0, -1], [1, 1, 0], [1, -1, 0], [0, 1, 1], [0, 1, -1]]) { const X = x + a, Y = y + b, Z = z + c; if (X < NX && Y >= 0 && Y < NY && Z >= 0 && Z < NZ) BM.push(id(x, y, z), id(X, Y, Z)); }
const B1 = new Uint16Array(BM), BL = new Float32Array(B1.length / 2).map((_, k) => { const a = B1[k * 2] * 3, b = B1[k * 2 + 1] * 3; return Math.hypot(RX[a] - RX[b], RX[a + 1] - RX[b + 1], RX[a + 2] - RX[b + 2]); });
// box in model space, mass, and how far its mounts may move before it lets go
const PARTS = { hood: [-.66, .93, -1.82, .65, 1.02, -.89, 16, .46], wing: [-.54, 1.5, 1.35, .54, 1.66, 1.81, 6, .09], mirrorL: [-.88, 1.06, -.56, -.72, 1.15, -.45, 1, .045], mirrorR: [.72, 1.06, -.56, .87, 1.15, -.45, 1, .045], exhaust: [-.14, .25, 1.36, .14, .39, 2.19, 6, .22], grille: [-.76, .3, -1.88, .75, .84, -1.76, 4, .36], bumper: [-.97, .2, -1.96, .96, .66, -1.47, 9, .24] };

const axes = (q, o) => { const [x, y, z, w] = q; o.R = [1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w)]; o.U = [2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w)]; o.B = [2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y)]; };
// a free rigid body: fallen tree, panel, wheel. pts are [x, y, z, radius] in its own frame
class Loose {
  constructor(o) { Object.assign(this, { v: [0, 0, 0], w: [0, 0, 0], q: [0, 0, 0, 1], t: 0, rest: 0, mu: .55, drag: .02, spin: .4 }, o); this.pq = this.pts.map(() => ({ i: this.i0 || 0, s: 0, d: 0 })); axes(this.q, this); }
  at(p) { const { R, U, B } = this; return [R[0] * p[0] + U[0] * p[1] + B[0] * p[2], R[1] * p[0] + U[1] * p[1] + B[1] * p[2], R[2] * p[0] + U[2] * p[1] + B[2] * p[2]]; }
  imp(r, j) { const v = this.v, w = this.w; for (let i = 0; i < 3; i++) v[i] += j[i] / this.m; w[0] += (r[1] * j[2] - r[2] * j[1]) / this.I; w[1] += (r[2] * j[0] - r[0] * j[2]) / this.I; w[2] += (r[0] * j[1] - r[1] * j[0]) / this.I; this.rest = 0; }
  step(T, h, ev) {
    if (this.rest > .8) return; this.t += h; const { v, w, p, q } = this; v[1] -= G * h; const sp = Math.hypot(v[0], v[1], v[2]), k = Math.max(0, 1 - this.drag * sp * h), wd = Math.max(0, 1 - this.spin * h * (1 + Math.hypot(w[0], w[1], w[2]) * .6)); let hit = 0;
    for (let i = 0; i < 3; i++) { v[i] *= k; w[i] *= wd; }
    this.pts.forEach((a, n) => {
      const r = this.at(a), x = p[0] + r[0], z = p[2] + r[2], Q = this.pq[n]; T.project(x, z, Q); const pen = T.height(x, z, Q.s, Q.d) + a[3] - p[1] - r[1]; if (pen < 0) return; r[1] -= a[3] * .8; hit++;
      const vy = v[1] + w[2] * r[0] - w[0] * r[2], vx = v[0] + w[1] * r[2] - w[2] * r[1], vz = v[2] + w[0] * r[1] - w[1] * r[0], iv = 1 / this.m + (r[0] * r[0] + r[2] * r[2]) / this.I;
      p[1] += Math.min(pen, .3) * .12; if (vy >= 0) return; if (vy < -2.5 && this.m > 30) ev.push(['thud', -vy, this.m]);
      const j = -vy * (vy < -1.5 ? 1.18 : 1) / iv, vt = Math.hypot(vx, vz) + 1e-6, it = 1 / this.m + (r[1] * r[1] + r[0] * r[0] + r[2] * r[2]) * .6 / this.I, f = Math.min(this.mu * j, vt / it) / vt, rs = this.rest; this.imp(r, [-vx * f, j, -vz * f]); this.rest = rs;
    });
    for (let i = 0; i < 3; i++) p[i] += v[i] * h; const [x, y, z, s] = q, g = h / 2; q[0] += g * (w[0] * s + w[1] * z - w[2] * y); q[1] += g * (w[1] * s + w[2] * x - w[0] * z); q[2] += g * (w[2] * s + w[0] * y - w[1] * x); q[3] += g * (-w[0] * x - w[1] * y - w[2] * z); const l = 1 / Math.hypot(...q); for (let i = 0; i < 4; i++) q[i] *= l; axes(q, this);
    if (hit) for (let i = 0; i < 3; i++) w[i] *= 1 - 2.2 * h; if (hit && Math.hypot(...v) < .25 && Math.hypot(...w) < .25) this.rest += h; else this.rest = 0; if (this.t > 14) this.rest = 1;
  }
}

class Crash {
  constructor(car, K) { this.car = car; this.K = K; this.T = car.T; this.u = new Float32Array(N * 3); this.obs = []; this.rods = []; this.loose = []; this.ver = 0; this.n = 0; this.posts = null; this.broken = []; this.repair(); }
  repair() { this.u.fill(0); this.ver++; this.dirty = 0; this.hot = 0; this.kick = 0; this.kt = 0; this.peak = 0; this.parts = {}; for (const k in PARTS) this.parts[k] = 1; this.hood = 0; this.hoodV = 0; this.hoodPop = 0; this.glass = { wind: 0, left: 0, right: 0, rear: 0 }; this.front = 0; this.power = 1; this.smoke = 0; this.dead = 0; this.total = 0; this.car.w.forEach(w => { w.off = 0; w.flat = 0; w.toe = 0; w.camb = 0; w.ux = w.uy = w.uz = 0; }); }
  restage() { this.broken.forEach(o => { o.broken = 0; o.shake = 0; }); this.broken = []; this.rods = []; this.loose = []; this.repair(); if (this.posts) this.posts.forEach(p => p.down = 0); this.fresh = 1; }
  // displacement at a point given in model space
  disp(x, y, z, o) {
    const f = [(x - LO[0]) / CELL[0], (y - LO[1]) / CELL[1], (z - LO[2]) / CELL[2]], a = clamp(Math.floor(f[0]), 0, NX - 2), b = clamp(Math.floor(f[1]), 0, NY - 2), c = clamp(Math.floor(f[2]), 0, NZ - 2), p = clamp(f[0] - a, 0, 1), q = clamp(f[1] - b, 0, 1), r = clamp(f[2] - c, 0, 1); o = o || [0, 0, 0]; o[0] = o[1] = o[2] = 0;
    for (let k = 0; k < 8; k++) { const i = id(a + (k & 1), b + (k >> 1 & 1), c + (k >> 2)) * 3, w = (k & 1 ? p : 1 - p) * (k & 2 ? q : 1 - q) * (k & 4 ? r : 1 - r); o[0] += this.u[i] * w; o[1] += this.u[i + 1] * w; o[2] += this.u[i + 2] * w; } return o;
  }
  // once a frame: what could be touched, and what the damage does to the car
  near(dt) {
    const c = this.car, S = this.T.solid, p = c.p, s0 = c.s - 16; let lo = 0, hi = S.length; while (lo < hi) { const m = lo + hi >> 1; if (S[m].s < s0) lo = m + 1; else hi = m; }
    this.obs.length = 0; for (let i = lo; i < S.length && S[i].s < c.s + 16; i++) { const o = S[i]; if (!o.broken && Math.hypot(o.x - p[0], o.z - p[2]) < 5) this.obs.push(o); }
    this.rods.forEach(o => { if (Math.hypot(o.p[0] - p[0], o.p[2] - p[2]) < o.h * .7 + 3) this.obs.push(o); });
    const dv = this.kick / this.K.M; this.kick = 0; this.kt -= dt; if (dv > .12 && (this.kt <= 0 || dv > this.peak * 1.6)) { this.peak = dv; this.kt = .22; const k = Math.min(16, dv * 5.5); c.hit = k; c.events.push(['hit', k]); if (this.yielded) c.events.push(['crunch', k]); if (k > 8 && !this.glass.wind) { this.glass.wind = 1; c.events.push(['glass', 'wind']); } } this.yielded = 0; if (this.kt < -.3) this.peak = 0; this.hot = Math.max(0, this.hot - dt);
    if (this.posts) for (const o of this.posts) if (!o.down && Math.abs(o.s - c.s) < 6) { const dx = o.x - p[0], dz = o.z - p[2], x = dx * c.R[0] + dz * c.R[2], z = dx * c.B[0] + dz * c.B[2]; if (Math.abs(x) < .98 && Math.abs(z) < 2.02 && c.speed > 2) { o.down = 1; for (let i = 0; i < 3; i++) c.v[i] *= .988; c.events.push(['post', o]); if (this.loose.length < 22) this.loose.push(new Loose({ kind: 'post', len: o.h, p: [o.x, o.y + o.h * .6, o.z], v: [c.v[0] * .8, 2 + c.speed * .12, c.v[2] * .8], w: [c.v[2] * .4, (Math.random() - .5) * 6, -c.v[0] * .4], m: 5, I: .8, pts: [[0, -o.h / 2, 0, .05], [0, o.h / 2, 0, .05]], i0: c.pq.i })); } }
    if (this.checked !== this.ver) { this.checked = this.ver; this.assess(); }
    // bonnet: pops, then flaps in the wind until the hinges give up
    if (this.hoodPop && this.parts.hood) { const lift = .0042 * c.speed * c.speed * Math.sin(this.hood + .12) - 5.5 * Math.cos(this.hood); this.hoodV += (lift + (c.gz || 0) * -.25 - this.hoodV * 1.6) * dt; this.hood += this.hoodV * dt; if (this.hood < .10) { this.hood = .10; this.hoodV = Math.abs(this.hoodV) * .3 + Math.random() * c.speed * .012; } if (this.hood > 1.35) { if (this.hoodV > 3.2) this.tear('hood'); this.hood = 1.35; this.hoodV *= -.3; } }
    const h = 1 / 120; this.acc = Math.min(.05, (this.acc || 0) + dt); while (this.acc >= h) { this.acc -= h; for (const o of this.rods) o.step(this.T, h, c.events); for (const o of this.loose) o.step(this.T, h, c.events); }
    this.loose = this.loose.filter(o => o.p[1] > -90 && (o.rest <= .8 || Math.hypot(o.p[0] - p[0], o.p[2] - p[2]) < 90)); if (this.rods.length > 14) this.rods.shift();
    for (const o of S === this.T.solid ? this.obs : []) if (o.shake) o.shake = o.shake > .002 ? o.shake * Math.exp(-dt * 1.5) : 0;
  }
  assess() {
    const c = this.car, u = this.u, m = (x, y, z) => Math.hypot(...this.disp(x, y, z)); let tot = 0; const fr = []; for (let i = 0; i < N; i++) { const l = Math.hypot(u[i * 3], u[i * 3 + 1], u[i * 3 + 2]); tot += l; if (ON[i] && RX[i * 3 + 2] < -.95) fr.push(l); } fr.sort((a, b) => b - a); const n3 = fr.length / 3 | 0; this.front = fr.slice(0, n3).reduce((a, b) => a + b, 0) / n3; this.total = tot / N;
    for (const k in PARTS) if (this.parts[k]) { const b = PARTS[k], z = (b[2] + b[5]) / 2, y = (b[1] + b[4]) / 2; const l = Math.max(m(b[0], y, z), m((b[0] + b[3]) / 2, y, k === 'hood' ? -1.5 : z), m(b[3], y, z)); if (k === 'hood' && l > .13 && !this.hoodPop) { this.hoodPop = 1; this.hoodV = 2.4; c.events.push(['part', 'pop']); } if (l > b[7]) this.tear(k); }
    const g = this.glass, brk = (k, v, lim) => { if (!g[k] && v > lim) { g[k] = 1; c.events.push(['glass', k]); } }; brk('wind', Math.max(m(-.5, 1.2, -.55), m(.5, 1.2, -.55), m(0, 1.5, -.1), m(0, 1.0, -.8)), .05); brk('left', Math.max(m(-.8, 1.1, 0), m(-.8, 1.1, .6), m(-.6, 1.5, .3)), .07); brk('right', Math.max(m(.8, 1.1, 0), m(.8, 1.1, .6), m(.6, 1.5, .3)), .07); brk('rear', Math.max(m(-.5, 1.2, 1.7), m(.5, 1.2, 1.7), m(0, 1.5, 1.5)), .07);
    c.w.forEach((w, i) => { const d = this.disp(w.x, .33, w.z), l = Math.hypot(...d), sd = i & 1 ? 1 : -1; w.ux = d[0]; w.uy = d[1] * .5; w.uz = d[2]; w.toe = clamp(d[2] * sd * .55 - d[0] * .5, -.45, .45); w.camb = clamp(d[0] * 1.1, -.5, .5); if (l > .15 && !w.flat) { w.flat = 1; c.events.push(['burst', i]); } if (l > .40 && !w.off) this.wheelOff(i); });
    this.power = 1 - .85 * sstep(.16, .52, this.front); this.smoke = sstep(.10, .40, this.front); if (this.front > .56 && !this.dead) { this.dead = 1; c.events.push(['dead']); }
  }
  spawn(kind, b, m, r) { const c = this.car, x = (b[0] + b[3]) / 2, y = (b[1] + b[4]) / 2 + OFF, z = (b[2] + b[5]) / 2, hx = (b[3] - b[0]) / 2, hy = (b[4] - b[1]) / 2, hz = (b[5] - b[2]) / 2, { R, U, B } = c, off = [0, 1, 2].map(i => R[i] * x + U[i] * y + B[i] * z), a = () => Math.random() - .5, pts = []; for (const [i, j, k] of [[-1, -1, -1], [1, -1, 1], [1, 1, -1], [-1, 1, 1], [1, -1, -1], [-1, 1, -1]]) pts.push([hx * i, hy * j, hz * k, r || .015]);
    const v = [0, 1, 2].map(i => c.v[i] * .9 + off[i] * (1 + Math.random()) + a() * 1.5 + (i === 1 ? 1.6 + Math.random() * 2 : 0) + (c.om[(i + 1) % 3] * off[(i + 2) % 3] - c.om[(i + 2) % 3] * off[(i + 1) % 3])); const o = new Loose({ kind, c: [x, y, z], p: off.map((q, i) => q + c.p[i]), q: c.q.slice(), v, w: [a() * 9, a() * 7, a() * 9], m, I: Math.max(.02, m * (hx * hx + hy * hy + hz * hz) * .4), pts, drag: .03, i0: c.pq.i, u: this.u.slice() }); this.loose.push(o); return o; }
  tear(k) { if (!this.parts[k]) return; this.parts[k] = 0; const b = PARTS[k]; this.spawn(k, b, b[6]); this.car.events.push(['part', k]); }
  wheelOff(i) { const c = this.car, w = c.w[i], y = -.333 - OFF; w.off = 1; const o = this.spawn('wheel', [w.x - .12, y - .33, w.z - .33, w.x + .12, y + .33, w.z + .33], 19); o.pts = [0, 1, 2, 3, 4, 5, 6, 7].map(k => [k & 1 ? .1 : -.1, Math.cos(k * .785) * .31, Math.sin(k * .785) * .31, .02]); o.pq = o.pts.map(() => ({ i: c.pq.i, s: 0, d: 0 })); o.I = 1.1; o.side = i & 1 ? 1 : -1; o.w = [c.R[0] * -w.om * .7, 0, c.R[2] * -w.om * .7]; c.events.push(['part', 'wheel']); }

  // every 1/480 s, after the car has moved
  step() {
    const c = this.car, { R, U, B, p, v, om } = c, wh = c.w, low = U[1] < .9 || c.air > 0 || wh[0].off + wh[1].off + wh[2].off + wh[3].off || c.w.some(w => w.c > .2); if (!this.obs.length && !low) return;
    const { M, IP, IY, IR } = this.K, dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2], lv = [dot(v, R), dot(v, U), dot(v, B)], lw = [dot(om, R), dot(om, U), dot(om, B)], u = this.u; let hits = 0, push = [0, 0, 0];
    const node = (i, nx, ny, nz, pen, ob, mu, y0) => {
      const k = i * 3, x = RX[k] + u[k], y = RX[k + 1] + u[k + 1], z = RX[k + 2] + u[k + 2]; let vx = lv[0] + lw[1] * z - lw[2] * y, vy = lv[1] + lw[2] * x - lw[0] * z, vz = lv[2] + lw[0] * y - lw[1] * x, r = null, W;
      const a = y * nz - z * ny, b = z * nx - x * nz, d = x * ny - y * nx; let inv = 1 / M + a * a / IP + b * b / IY + d * d / IR;
      if (ob && ob.m) { W = [0, 1, 2].map(q => p[q] + R[q] * x + U[q] * y + B[q] * z); r = [W[0] - ob.p[0], W[1] - ob.p[1], W[2] - ob.p[2]]; const o = ob.w, ov = [ob.v[0] + o[1] * r[2] - o[2] * r[1], ob.v[1] + o[2] * r[0] - o[0] * r[2], ob.v[2] + o[0] * r[1] - o[1] * r[0]]; vx -= dot(ov, R); vy -= dot(ov, U); vz -= dot(ov, B); inv += 1 / ob.m + dot(r, r) * .7 / ob.I; }
      const vn = vx * nx + vy * ny + vz * nz, defo = Math.hypot(u[k], u[k + 1], u[k + 2]), F = YF[i] * (y0 || 1) * (1 + 3.2 * defo); hits++;
      if (vn > 0) { push[0] += nx * pen * .02; push[1] += ny * pen * .02; push[2] += nz * pen * .02; return; }
      const want = -1.07 * vn / inv, J = Math.min(F * DT, want), tx = vx - nx * vn, ty = vy - ny * vn, tz = vz - nz * vn, vt = Math.hypot(tx, ty, tz) + 1e-6, Jt = -Math.min(mu * J, vt / (inv * 1.6)) / vt, jx = nx * J + tx * Jt, jy = ny * J + ty * Jt, jz = nz * J + tz * Jt;
      lv[0] += jx / M; lv[1] += jy / M; lv[2] += jz / M; lw[0] += (y * jz - z * jy) / IP; lw[1] += (z * jx - x * jz) / IY; lw[2] += (x * jy - y * jx) / IR; if (J > 20) this.kick += J * (ob ? 1 : .6);
      if (ob) { ob.f = (ob.f || 0) + J; if (ob.m) ob.imp(r, [0, 1, 2].map(q => -(R[q] * jx + U[q] * jy + B[q] * jz))); }
      if (want > F * DT && defo < .95) { u[k] += nx * pen; u[k + 1] += ny * pen; u[k + 2] += nz * pen; this.dirty = 8; this.yielded = 1; this.hot = 1; } else { const q = ob && ob.m ? .03 : .10; push[0] += nx * pen * q; push[1] += ny * pen * q; push[2] += nz * pen * q; }
    };
    for (const o of this.obs) { // trunks standing or fallen, and rocks, as capsules in the car's own frame
      let ax, ay, az, bx, by, bz; if (o.broken) continue; if (o.m) { const e = o.at([0, -o.h * .34, 0]), f = o.at([0, o.h * .66, 0]); ax = o.p[0] + e[0]; ay = o.p[1] + e[1]; az = o.p[2] + e[2]; bx = o.p[0] + f[0]; by = o.p[1] + f[1]; bz = o.p[2] + f[2]; } else { ax = bx = o.x; az = bz = o.z; ay = o.y - (o.rock ? .3 : 1); by = o.y + (o.rock ? o.rh : 5); }
      ax -= p[0]; ay -= p[1]; az -= p[2]; bx -= p[0]; by -= p[1]; bz -= p[2]; const L = (x, y, z) => [x * R[0] + y * R[1] + z * R[2], x * U[0] + y * U[1] + z * U[2], x * B[0] + y * B[1] + z * B[2]], a = L(ax, ay, az), b = L(bx, by, bz), dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2], ll = 1 / (dx * dx + dy * dy + dz * dz), rad = o.r + .07, sp = o.m ? 0 : Math.hypot(lv[0], lv[1], lv[2]); o.f = 0;
      const mx = clamp(-(a[0] * dx + a[1] * dy + a[2] * dz) * ll, 0, 1), cx = a[0] + dx * mx, cy = a[1] + dy * mx, cz = a[2] + dz * mx; if (Math.hypot(cx, cy, cz) > 2.5 + rad) continue;
      for (let i = 0; i < N; i++) if (ON[i]) { const k = i * 3, x = RX[k] + u[k], y = RX[k + 1] + u[k + 1], z = RX[k + 2] + u[k + 2], t = clamp(((x - a[0]) * dx + (y - a[1]) * dy + (z - a[2]) * dz) * ll, 0, 1), ex = x - a[0] - dx * t, ey = y - a[1] - dy * t, ez = z - a[2] - dz * t, rr = o.m ? rad * (1 - .7 * t) : rad, d2 = ex * ex + ey * ey + ez * ez; if (d2 < rr * rr) { // metal in the way is driven back along the line of travel, metal beside the trunk is only wedged aside
          const d = Math.sqrt(d2) || .001; let nx = ex / d, ny = ey / d, nz = ez / d, pen = rr - d; const f = sp > 1 ? sstep(-.1, .5, -(nx * lv[0] + ny * lv[1] + nz * lv[2]) / sp) : 0; if (f > 0) { nx -= lv[0] / sp * f * 2.2; ny -= lv[1] / sp * f * 2.2; nz -= lv[2] / sp * f * 2.2; const l = 1 / Math.hypot(nx, ny, nz); nx *= l; ny *= l; nz *= l; const q = ex * nx + ey * ny + ez * nz; pen = Math.sqrt(Math.max(0, q * q + rr * rr - d2)) - q; }
          node(i, nx, ny, nz, pen, o, o.m ? .16 : .32); } }
      if (o.f && !o.m && !o.rock) { o.shake = Math.min(1, (o.shake || 0) + o.f * .0012); if (o.f / DT > o.Fb) this.snap(o); else if (!o.told) { o.told = 1; c.events.push(['shed', o]); } }
    }
    if (low) for (const i of HULL) { // bodywork against the ground: roof, corners, belly
      const k = i * 3, x = RX[k] + u[k], y = RX[k + 1] + u[k + 1], z = RX[k + 2] + u[k + 2], wx = R[0] * x + U[0] * y + B[0] * z, wy = p[1] + R[1] * x + U[1] * y + B[1] * z, wz = R[2] * x + U[2] * y + B[2] * z, w = wh[(z > 0 ? 2 : 0) + (x > 0 ? 1 : 0)], pen = w.gy - (w.nx * (wx + p[0] - w.gx) + w.nz * (wz + p[2] - w.gz)) / w.ny - wy; if (pen <= 0) continue;
      node(i, w.nx * R[0] + w.ny * R[1] + w.nz * R[2], w.nx * U[0] + w.ny * U[1] + w.nz * U[2], w.nx * B[0] + w.ny * B[1] + w.nz * B[2], Math.min(pen, .12), null, w.surf === 'tar' ? .42 : .55, .75); if (w.surf === 'tar' && c.speed > 5 && Math.random() < .06) c.events.push(['spark', wx + p[0], wy, wz + p[2]]);
    }
    if (hits) for (let i = 0; i < 3; i++) { v[i] = R[i] * lv[0] + U[i] * lv[1] + B[i] * lv[2]; om[i] = clamp(R[i] * lw[0] + U[i] * lw[1] + B[i] * lw[2], -9, 9); p[i] += clamp(R[i] * push[0] + U[i] * push[1] + B[i] * push[2], -.01, .01); }
    if (this.dirty && (++this.n & 3) === 0) { this.dirty--; this.relax(); this.ver++; }
  }
  relax() { // beams give between 64 % and 113 % of their length, past that they drag their neighbours along
    const u = this.u; for (let it = 0; it < 2; it++) for (let k = 0; k < BL.length; k++) {
      const a = B1[k * 2], b = B1[k * 2 + 1], i = a * 3, j = b * 3, dx = RX[j] + u[j] - RX[i] - u[i], dy = RX[j + 1] + u[j + 1] - RX[i + 1] - u[i + 1], dz = RX[j + 2] + u[j + 2] - RX[i + 2] - u[i + 2], l = Math.sqrt(dx * dx + dy * dy + dz * dz) || 1e-4, L = BL[k], g = l < L * .64 ? L * .64 : l > L * 1.13 ? L * 1.13 : 0; if (!g) continue;
      const ma = MOB[a], mb = MOB[b], f = (l - g) / l * .8 / (ma + mb), s = f * ma, t = f * mb; u[i] += dx * s; u[i + 1] += dy * s; u[i + 2] += dz * s; u[j] -= dx * t; u[j + 1] -= dy * t; u[j + 2] -= dz * t;
    }
  }
  snap(o) {
    const c = this.car, cut = .34, h = o.h - cut, m = 300 * 3.1416 * o.r * o.r * h + 25; o.broken = 1; this.broken.push(o);
    const pts = [[0, -h * .34, 0, o.r], [0, -h * .1, 0, o.r * .9 + .05], [0, h * .16, 0, .35], [.55, h * .3, 0, .3], [-.55, h * .3, 0, .3], [0, h * .3, .55, .3], [0, h * .3, -.55, .3], [0, h * .5, 0, .4], [0, h * .66, 0, .1]];
    const rod = new Loose({ kind: 'tree', o, h, r: o.r, m, I: m * h * h / 13, p: [o.x, o.y + cut + h * .34, o.z], v: [c.v[0] * .12, .3, c.v[2] * .12], w: [(Math.random() - .5) * .3, 0, (Math.random() - .5) * .3], pts, i0: o.s / Track.DS, drag: .035, spin: .12, mu: .7 }); o.rod = rod; this.rods.push(rod); this.obs.push(rod); this.trees = (this.trees || 0) + 1; c.events.push(['snap', o]);
  }
}
Object.assign(root, { Crash, LAT: { NX, NY, NZ, N, LO, HI, OFF, CELL, PARTS } });
})(typeof window === 'undefined' ? globalThis : window);
