// The stage: a seeded road centreline, the ground height function that both the mesh and the
// tyres use, the plants, and the pace notes. No rendering in here, so it also runs in node.
(function (root) {
'use strict';
const NN = 256;
function rng(seed) { let a = seed >>> 0; return () => { a = a + 0x6D2B79F5 | 0; let t = Math.imul(a ^ a >>> 15, 1 | a); t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t; return ((t ^ t >>> 14) >>> 0) / 4294967296; }; }
const clamp = (x, a, b) => x < a ? a : x > b ? b : x;
const sstep = (a, b, x) => { x = clamp((x - a) / (b - a), 0, 1); return x * x * (3 - 2 * x); };

// Tiling fractal noise, 0..255. The road shader samples the very same table, so the puddle you
// see is the puddle the tyre hits.
function noiseTable() {
  const r = rng(7), out = new Float32Array(NN * NN);
  for (let oct = 0, f = 4, amp = 1; oct < 6; oct++, f *= 2, amp *= .55) {
    const g = new Float32Array(f * f).map(() => r());
    for (let y = 0; y < NN; y++) for (let x = 0; x < NN; x++) {
      const u = x / NN * f, v = y / NN * f, i = u | 0, j = v | 0; let a = u - i, b = v - j; a = a * a * (3 - 2 * a); b = b * b * (3 - 2 * b);
      const i1 = (i + 1) % f, j1 = (j + 1) % f;
      out[y * NN + x] += amp * ((g[j * f + i] * (1 - a) + g[j * f + i1] * a) * (1 - b) + (g[j1 * f + i] * (1 - a) + g[j1 * f + i1] * a) * b);
    }
  }
  let lo = 1e9, hi = -1e9; for (const v of out) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
  return Uint8Array.from(out, v => (v - lo) / (hi - lo) * 255);
}
const TAB = noiseTable();
function noise(u, v) { // u,v in tiles, result 0..1
  u = (u - Math.floor(u)) * NN; v = (v - Math.floor(v)) * NN;
  const i = u | 0, j = v | 0, a = u - i, b = v - j, i0 = i & 255, i1 = (i + 1) & 255, j0 = (j & 255) * NN, j1 = ((j + 1) & 255) * NN;
  return ((TAB[j0 + i0] * (1 - a) + TAB[j0 + i1] * a) * (1 - b) + (TAB[j1 + i0] * (1 - a) + TAB[j1 + i1] * a) * b) / 255;
}

const DS = 2, HW = 3.05;                       // metres between centreline samples, road half width
const RAD = { 1: 17, 2: 26, 3: 40, 4: 62, 5: 98, 6: 165 };

function build(seed, length) {
  for (let s = seed; ; s++) { const t = tryBuild(s, length); if (t) return t; }
}
function tryBuild(seed, length) {
  const r = rng(seed), N = Math.round(length / DS), kap = new Float32Array(N), corners = [];
  let s = 130, head = 0, lastDir = 1;
  while (s < length - 190) {
    let sev = [2, 3, 3, 4, 4, 5, 5, 6, 6, 1][Math.floor(r() * 10)];
    let dir = r() < .68 ? -lastDir : lastDir; if (head > 1.0) dir = -1; if (head < -1.0) dir = 1;
    let ang = (sev <= 2 ? .8 + r() * .9 : sev <= 4 ? .45 + r() * .85 : .25 + r() * .5);
    if (Math.abs(head + dir * ang) > 1.75) ang = Math.max(.25, 1.75 - Math.abs(head));
    const len = ang * RAD[sev], tighten = r() < .16 && sev > 2;
    corners.push({ s, len, sev, dir, ang, tighten });
    for (let q = s; q < s + len; q += DS) { const f = tighten ? .8 + .5 * (q - s) / len : 1; kap[Math.min(N - 1, q / DS | 0)] = dir / RAD[sev] * f; }
    head += dir * ang; lastDir = dir; s += len + (r() < .4 ? 14 + r() * 22 : 40 + r() * r() * 190);
  }
  for (let pass = 0; pass < 3; pass++) { const c = kap.slice(); for (let i = 3; i < N - 3; i++) { let a = 0; for (let k = -3; k <= 3; k++) a += c[i + k]; kap[i] = a / 7; } }
  const X = new Float32Array(N), Z = new Float32Array(N), Y = new Float32Array(N), H = new Float32Array(N), B = new Float32Array(N);
  let h = 0, x = 0, z = 0; const ph = [r() * 9, r() * 9, r() * 9, r() * 9];
  for (let i = 0; i < N; i++) {
    X[i] = x; Z[i] = z; H[i] = h; h += kap[i] * DS; x += Math.sin(h) * DS; z -= Math.cos(h) * DS;
    const q = i * DS, e = sstep(0, 120, q);
    Y[i] = e * (13 * Math.sin(q / 310 + ph[0]) + 5.2 * Math.sin(q / 118 + ph[1]) + 1.5 * Math.sin(q / 47 + ph[2]) + .5 * Math.sin(q / 21 + ph[3])) + (1 - e) * (13 * Math.sin(ph[0]) + 5.2 * Math.sin(ph[1]));
    B[i] = -clamp(kap[i] * 1.7, -.065, .065);          // banked into the bend
  }
  for (let i = 0; i < N; i += 6) for (let j = i + 60; j < N; j += 6) if (Math.hypot(X[i] - X[j], Z[i] - Z[j]) < 75) return null;
  const T = { seed, N, DS, HW, length: N * DS, finish: N * DS - 450, X, Y, Z, H, B, kap, corners, TAB, NN };

  T.at = (s, o) => { const f = clamp(s / DS, 0, N - 1.001), i = f | 0, a = f - i; o.x = X[i] + (X[i + 1] - X[i]) * a; o.y = Y[i] + (Y[i + 1] - Y[i]) * a; o.z = Z[i] + (Z[i + 1] - Z[i]) * a; o.h = H[i] + (H[i + 1] - H[i]) * a; return o; };
  // nearest point on the road. q.i is the search hint and is kept between calls.
  T.project = (x, z, q) => {
    let i = clamp(q.i | 0, 0, N - 2), best = (X[i] - x) ** 2 + (Z[i] - z) ** 2;
    for (;;) { let m = 0; if (i < N - 2) { const d = (X[i + 1] - x) ** 2 + (Z[i + 1] - z) ** 2; if (d < best) { best = d; m = 1; } } if (!m && i > 0) { const d = (X[i - 1] - x) ** 2 + (Z[i - 1] - z) ** 2; if (d < best) { best = d; m = -1; } } if (!m) break; i += m; }
    q.i = i;
    let bs = 0, bd = 1e9, bl = 0;
    for (let k = Math.max(0, i - 1); k <= Math.min(N - 2, i); k++) {
      const tx = (X[k + 1] - X[k]) / DS, tz = (Z[k + 1] - Z[k]) / DS, rx = x - X[k], rz = z - Z[k];
      const a = clamp((rx * tx + rz * tz) / DS, 0, 1), ex = rx - tx * a * DS, ez = rz - tz * a * DS, d = ex * ex + ez * ez;
      if (d < bd) { bd = d; bs = (k + a) * DS; bl = -ex * tz + ez * tx; }
    }
    q.s = bs; q.d = Math.sign(bl) * Math.sqrt(bd); return q;
  };
  // 0 open meadow .. 1 dense forest, per side
  T.forest = (s, side) => sstep(.34, .56, noise(s / 900 + (side > 0 ? .37 : .81), side > 0 ? .2 : .7));
  T.puddle = (x, z, d) => { const n = noise(x / 23, z / 23), rut = Math.exp(-(((Math.abs(d) - .85) / .55) ** 2)); return sstep(.60, .70, n + rut * .07 - Math.max(0, Math.abs(d) - 2.3) * .1); };
  T.height = (x, z, s, d) => {
    const f = clamp(s / DS, 0, N - 1.001), i = f | 0, a = f - i, ad = Math.abs(d), e = ad - HW;
    const y = Y[i] + (Y[i + 1] - Y[i]) * a, bank = B[i] + (B[i + 1] - B[i]) * a;
    const dr = clamp(d, -HW - 3, HW + 3);
    let h = y + bank * dr - .006 * Math.min(ad, HW) ** 2;
    h += (noise(x / 38, z / 38) - .5) * .11 + (noise(x / 9 + .3, z / 9) - .5) * .034;       // heave and patches
    h -= .016 * Math.exp(-(((ad - .85) / .4) ** 2));                                         // wheel tracks
    if (e > -.3) {
      const w = sstep(-.3, .5, e); h -= w * .05; h += w * (noise(x / 5, z / 5) - .5) * .13;
      h -= .34 * Math.exp(-(((e - 2.1) / 1.0) ** 2));                                         // ditch
      const out = sstep(2.2, 34, e), rise = (noise(x / 420 + (d > 0 ? .5 : 0), z / 420) - .40);
      h += out * (rise * 24 + (noise(x / 95, z / 95) - .5) * 5) + sstep(2.4, 4.2, e) * .28;
    }
    return h;
  };
  T.surface = (x, z, d) => { const e = Math.abs(d) - HW; return e < 0 ? (T.puddle(x, z, d) > .5 ? 'water' : 'tar') : e < .75 ? 'gravel' : 'grass'; };

  plants(T, r); notes(T); return T;
}

// Atlas cells. Trees: 4x2, w and h in metres as they were rendered. Undergrowth: 4x2.
const TREES = [['fir_a', 9.6, 19.2], ['fir_b', 7.2, 14.4], ['fir_c', 7.4, 14.8], ['fir_a2', 9.6, 19.2], ['pine_a', 10.4, 20.8], ['pine_b', 7.6, 15.2], ['sap_a', 5.6, 9], ['sap_b', 4.6, 8]];
const LOW = [['grass_a', 1.2, .5], ['grass_b', 1.5, .75], ['fern', 2.4, .8], ['weed', 1.4, .7], ['leaf_a', 4.8, 4.8], ['leaf_b', 6, 6], ['bush', 6, 4.5], ['rock', 3.4, 1.5]];
function plants(T, r) {
  const trees = [], low = [], solid = [], q = { i: 0 }, p = {}, edge = 82;
  const put = (list, s, d, cell, w, h, tint, shade) => {
    T.at(s, p); const x = p.x + Math.cos(p.h) * d, z = p.z + Math.sin(p.h) * d; q.i = s / DS; T.project(x, z, q);
    if (Math.abs(q.d) < Math.min(Math.abs(d), 6) - .4) return null;       // folded over on the inside of a bend
    const o = { x, z, y: T.height(x, z, q.s, q.d), s, d, cell, w, h, tint, shade }; list.push(o); return o;
  };
  for (let s = 0; s < T.length; s += 2) for (const side of [-1, 1]) {
    const F = T.forest(s, side);
    // front row right on the ditch, then depth
    if (r() < .10 + F * .34) { const c = [0, 1, 2, 3, 4, 5, 6, 7][r() * 8 | 0], k = .8 + r() * .45, t = TREES[c]; const o = put(trees, s, side * (T.HW + 4.6 + r() * 4.5), c, t[1] * k, t[2] * k, r(), .25 + F * .6); if (o) solid.push(o); }
    const n = F * 2.6 + .10; for (let k = 0; k < n; k++) if (r() < n - k) { const c = r() < .8 ? r() * 6 | 0 : 6 + (r() * 2 | 0), m = .85 + r() * .5, t = TREES[c]; const d = T.HW + 8 + r() * (18 + r() * edge); const o = put(trees, s + r() * 2, side * d, c, t[1] * m, t[2] * m, r(), F); if (o && d < 26) solid.push(o); }
    if (r() < .22 - F * .08) { const c = 4 + (r() * 3 | 0), m = .55 + r() * .75, t = LOW[c]; put(low, s, side * (T.HW + 3.2 + r() * 9), c, t[1] * m, t[2] * m, r(), F * .5); }
    if (r() < .016) { const m = .4 + r() * .5; const o = put(low, s, side * (T.HW + 2.6 + r() * 5), 7, 3.4 * m, 1.5 * m, r(), F * .4); if (o) { o.rock = 1; solid.push(o); } }
    for (let k = 0; k < 9; k++) {
      const near = k < 5, d = T.HW + (near ? .25 + r() * r() * 3.6 : 2.5 + r() * 16), meadow = noise((s + r() * 6) / 130, side * .3 + .5);
      const c = r() < .16 + F * .22 ? 2 : r() < .16 ? 3 : meadow > .52 ? 1 : 0, m = (near ? .55 : .85) + r() * .6, t = LOW[c];
      put(low, s + r() * 2, side * d, c, t[1] * m * 1.5, t[2] * m * (near ? .95 : 1.3), clamp(meadow + r() * .3 - .15, 0, 1), F * .55);
    }
  }
  T.trees = trees; T.low = low; T.TREES = TREES; T.LOW = LOW;
  // trunk radius from height, and the push at bumper height that breaks green wood (about 35 MPa, a little more when sudden)
  T.solid = solid.map(o => { const r = o.rock ? o.w * .30 : o.h * (.0062 + .0075 * ((o.tint * 7.13) % 1)); return { x: o.x, z: o.z, y: o.y, s: o.s, h: o.h, r, rock: o.rock, rh: o.h * .8, Fb: 35e6 * .785 * r * r * r / .55 * 1.3, t: o }; }).sort((a, b) => a.s - b.s);
}

function notes(T) {
  const C = T.corners.filter(c => c.s < T.finish - 20), out = [];
  C.forEach((c, i) => {
    const n = C[i + 1], v = [(c.dir < 0 ? 'l' : 'r') + c.sev], gap = n ? n.s - c.s - c.len : 999;
    if (c.len > 75) v.push('long'); if (c.tighten) v.push('tight'); else if (c.sev <= 3 && i % 3 === 0) v.push('nocut');
    if (n) v.push(gap < 38 ? 'into' : gap < 65 ? 'd50' : gap < 92 ? 'd80' : gap < 128 ? 'd100' : gap < 175 ? 'd150' : 'd200');
    out.push({ s: c.s, end: c.s + c.len, dir: c.dir, sev: c.sev, tight: c.tighten, long: c.len > 75, voice: v, gap });
  });
  T.notes = out;
}
root.Track = { build, noise, rng, clamp, sstep, HW, DS };
})(typeof window === 'undefined' ? globalThis : window);
