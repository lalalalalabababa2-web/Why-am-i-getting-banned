//! The ground. One height function feeds four nested grids around the car. The renderer draws those grids and the
//! physics reads the same triangles, so what you see is exactly what you hit.
use crate::noise::*;
use glam::{vec3, Vec3};
use std::collections::HashMap;

pub const N: usize = 256; const M: i32 = N as i32 - 1;
pub const CELL: [f32; 4] = [0.18, 0.72, 2.88, 11.52];
const GN: usize = 961; const GC: f32 = 2.0; pub const HALF: f32 = 960.0;
const RG: usize = 240; const RC: f32 = 8.0;

#[derive(Clone, Copy, PartialEq, Debug)]
#[repr(u8)]
pub enum Surf { Tar, Gravel, Dirt, Grass, Sand, Snow, Ice, Rock, Concrete, Pack }
/// grip dry, grip wet, slip at peak, falloff, rolling drag, how far a tyre digs in (m), how loose it is
pub struct SurfP { pub dry: f32, pub wet: f32, pub peak: f32, pub fall: f32, pub roll: f32, pub soft: f32, pub loose: f32 }
impl Surf { pub fn p(self) -> SurfP { let (dry, wet, peak, fall, roll, soft, loose) = match self {
    Surf::Tar => (1.08, 0.80, 0.105, 1.0, 0.012, 0.0, 0.0), Surf::Concrete => (1.02, 0.76, 0.105, 1.0, 0.012, 0.0, 0.0),
    Surf::Gravel => (0.74, 0.68, 0.17, 0.5, 0.030, 0.012, 0.9), Surf::Dirt => (0.80, 0.52, 0.16, 0.6, 0.038, 0.045, 0.7),
    Surf::Grass => (0.68, 0.46, 0.15, 0.7, 0.045, 0.030, 0.4), Surf::Sand => (0.60, 0.62, 0.24, 0.2, 0.095, 0.070, 1.0),
    // packed snow on the road carries a car; loose snow beside it swallows the wheels
    Surf::Pack => (0.58, 0.52, 0.17, 0.4, 0.022, 0.014, 0.6), Surf::Snow => (0.56, 0.48, 0.20, 0.3, 0.045, 0.060, 0.8), Surf::Ice => (0.32, 0.22, 0.10, 0.8, 0.010, 0.0, 0.1), Surf::Rock => (0.90, 0.68, 0.11, 0.9, 0.018, 0.0, 0.1) };
    SurfP { dry, wet, peak, fall, roll, soft, loose } } }

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Env { Forest, Desert, Alpine, Autumn, Arena }
impl Env { pub const ALL: [Env; 5] = [Env::Forest, Env::Desert, Env::Alpine, Env::Autumn, Env::Arena]; }
pub struct Puddle { pub x: f32, pub z: f32, pub rx: f32, pub rz: f32, pub c: f32, pub s: f32, pub depth: f32, pub level: f32, pub rim: f32 }
#[derive(Clone)]
pub struct Note { pub s: f32, pub end: f32, pub dir: f32, pub sev: u8, pub tight: bool, pub long: bool, pub gap: f32 }

/// one nested grid, stored as a torus so moving it only touches the new rows
pub struct Clip { pub cell: f32, pub ox: i32, pub oz: i32, pub a: Vec<[f32; 4]>, pub b: Vec<[f32; 4]>, pub c: Vec<[u8; 4]>, pub dirty: Vec<(i32, i32, i32, i32)>, pub init: bool }
impl Clip { pub fn ix(x: i32, z: i32) -> usize { ((z & M) * N as i32 + (x & M)) as usize } }

pub struct Ground {
    pub env: Env, seed: u32, base: Vec<f32>, pub half_w: f32, pub road: Vec<[f32; 5]>, /* x y z heading curvature */ look: Vec<i32>, pub puddles: Vec<Puddle>, ptile: HashMap<(i32, i32), Vec<u16>>, pub lake: f32,
    pub clip: Vec<Clip>, pub deform: HashMap<(i32, i32), Box<[[f32; 2]; 4096]>>, pub notes: Vec<Note>, pub fill: f32, dips: Vec<usize>,
}
pub struct Road { pub s: f32, pub d: f32, pub i: usize, pub y: f32 }

/// closed line that never climbs faster than m per point: dir 1 only lowers the line, -1 only raises it
fn graded(y: &[f32], m: f32, dir: f32) -> Vec<f32> { let n = y.len(); let mut o: Vec<f32> = y.iter().map(|v| v * dir).collect(); for k in 1..n * 2 { let (i, j) = (k % n, (k - 1) % n); o[i] = o[i].min(o[j] + m); } for k in (0..n * 2 - 1).rev() { let (i, j) = (k % n, (k + 1) % n); o[i] = o[i].min(o[j] + m); } o.iter().map(|v| v * dir).collect() }
impl Ground {
    pub fn new(env: Env, seed: u32) -> Self {
        let half_w = match env { Env::Forest => 2.9, Env::Desert => 3.8, Env::Alpine => 3.3, Env::Autumn => 3.1, Env::Arena => 5.0 };
        let mut g = Ground { env, seed, base: vec![0.0; GN * GN], half_w, road: vec![], look: vec![-1; RG * RG], puddles: vec![], ptile: HashMap::new(), lake: -1e4, clip: vec![], deform: HashMap::new(), notes: vec![], fill: 0.8, dips: vec![] };
        for j in 0..GN { for i in 0..GN { g.base[j * GN + i] = g.raw(i as f32 * GC - HALF, j as f32 * GC - HALF); } }
        if env != Env::Arena { g.erode(if env == Env::Alpine { 90000 } else { 60000 }); }
        g.make_road(); g.make_notes(); g.make_puddles();
        for &c in CELL.iter() { g.clip.push(Clip { cell: c, ox: 0, oz: 0, a: vec![[0.0; 4]; N * N], b: vec![[0.0; 4]; N * N], c: vec![[0; 4]; N * N], dirty: vec![], init: false }); }
        g
    }
    fn raw(&self, x: f32, z: f32) -> f32 {
        let s = self.seed; let r = (x * x + z * z).sqrt(); let edge = sstep(760.0, 1500.0, r);
        match self.env {
            Env::Forest => fbm(x / 420.0, z / 420.0, 5, s) * 38.0 + edge * (60.0 + 170.0 * ridged(x / 600.0, z / 600.0, 5, s + 9)),
            Env::Autumn => fbm(x / 520.0, z / 520.0, 5, s) * 34.0 + fbm(x / 120.0, z / 120.0, 3, s + 5) * 5.0 + edge * (40.0 + 90.0 * ridged(x / 700.0, z / 700.0, 5, s + 9)),
            Env::Alpine => { let v = ridged(x / 760.0, z / 760.0, 6, s); let k = sstep(180.0, 950.0, r); fbm(x / 300.0, z / 300.0, 4, s + 3) * 22.0 + v * (50.0 + 330.0 * k) + edge * 160.0 }
            Env::Desert => { let f = fbm(x / 520.0, z / 520.0, 5, s) * 0.5 + 0.5; let t = f * 5.0; let st = t.floor() + sstep(0.55, 0.92, t.fract()); let mesa = st * 21.0 + f * 12.0; let dune = (1.0 - (noise(x / 95.0 + noise(z / 160.0, 1.3, s) * 2.0, z / 210.0, s + 4) * 2.0 - 1.0).abs()) * 6.0; mesa + dune * (1.0 - sstep(0.45, 0.6, f)) + edge * (50.0 + 110.0 * ridged(x / 500.0, z / 500.0, 5, s + 9)) }
            Env::Arena => sstep(330.0, 900.0, r) * (14.0 + fbm(x / 300.0, z / 300.0, 5, s) * 30.0) + edge * (40.0 + 150.0 * ridged(x / 650.0, z / 650.0, 5, s + 9)),
        }
    }
    /// raindrops carry soil downhill: gullies, fans and softened ridges
    fn erode(&mut self, drops: u32) {
        let mut r = Rng(self.seed.wrapping_mul(7919) | 1); let n = GN as f32;
        for _ in 0..drops {
            let (mut x, mut z) = (r.f() * (n - 3.0) + 1.0, r.f() * (n - 3.0) + 1.0); let (mut dx, mut dz, mut v, mut w, mut sed) = (0.0f32, 0.0f32, 1.0f32, 1.0f32, 0.0f32);
            for _ in 0..44 {
                let (i, j) = (x as usize, z as usize); let (u, t) = (x - i as f32, z - j as f32); let k = j * GN + i; let b = &self.base; let (a, c, d, e) = (b[k], b[k + 1], b[k + GN], b[k + GN + 1]);
                let gx = (c - a) * (1.0 - t) + (e - d) * t; let gz = (d - a) * (1.0 - u) + (e - c) * u; let h = a * (1.0 - u) * (1.0 - t) + c * u * (1.0 - t) + d * (1.0 - u) * t + e * u * t;
                dx = dx * 0.25 - gx * 0.75; dz = dz * 0.25 - gz * 0.75; let l = (dx * dx + dz * dz).sqrt(); if l < 1e-4 { break; } dx /= l; dz /= l; x += dx; z += dz; if x < 1.0 || z < 1.0 || x > n - 3.0 || z > n - 3.0 { break; }
                let (i2, j2) = (x as usize, z as usize); let (u2, t2) = (x - i2 as f32, z - j2 as f32); let k2 = j2 * GN + i2; let h2 = b[k2] * (1.0 - u2) * (1.0 - t2) + b[k2 + 1] * u2 * (1.0 - t2) + b[k2 + GN] * (1.0 - u2) * t2 + b[k2 + GN + 1] * u2 * t2; let dh = h2 - h;
                let cap = (-dh).max(0.02) * v * w * 5.0; let q = if dh > 0.0 { -(sed.min(dh)) } else if sed > cap { -(sed - cap) * 0.3 } else { ((cap - sed) * 0.3).min(-dh) }; sed += q;
                for (o, f) in [(0, (1.0 - u) * (1.0 - t)), (1, u * (1.0 - t)), (GN, (1.0 - u) * t), (GN + 1, u * t)] { self.base[k + o] -= q * f; }
                v = (v * v - dh * 4.0).max(0.01).sqrt(); w *= 0.985;
            }
        }
    }
    /// smooth surface through the coarse grid (uniform B-spline), carries on as noise outside the map
    fn base_h(&self, x: f32, z: f32) -> f32 {
        let (gx, gz) = ((x + HALF) / GC, (z + HALF) / GC); let m = (GN - 3) as f32; if gx < 1.0 || gz < 1.0 || gx > m || gz > m { return self.raw(x, z); }
        let (i, j) = (gx as usize, gz as usize); let (u, v) = (gx - i as f32, gz - j as f32);
        let w = |t: f32| { let q = 1.0 - t; [q * q * q / 6.0, (3.0 * t * t * t - 6.0 * t * t + 4.0) / 6.0, (-3.0 * t * t * t + 3.0 * t * t + 3.0 * t + 1.0) / 6.0, t * t * t / 6.0] }; let (wx, wz) = (w(u), w(v)); let mut h = 0.0;
        for b in 0..4 { let r = (j + b - 1) * GN + i - 1; let p = &self.base[r..r + 4]; h += wz[b] * (wx[0] * p[0] + wx[1] * p[1] + wx[2] * p[2] + wx[3] * p[3]); }
        let e = sstep(0.0, 25.0, (gx.min(gz).min(m - gx.max(gz)) - 1.0).max(0.0)); if e < 1.0 { lerp(self.raw(x, z), h, e) } else { h }
    }
    fn make_road(&mut self) {
        let s = self.seed; let arena = self.env == Env::Arena; let mut r = Rng(s.wrapping_mul(31337) | 1); let nc = if arena { 8 } else { 13 };
        let ctl: Vec<(f32, f32)> = (0..nc).map(|i| { let a = (i as f32 + if arena { 0.0 } else { r.s() * 0.28 }) / nc as f32 * 6.2832; let q = if arena { 235.0 + 60.0 * (a * 2.0).cos() } else { 330.0 + r.f() * 390.0 }; (a.cos() * q, a.sin() * q) }).collect();
        let mut p: Vec<(f32, f32)> = vec![]; for i in 0..nc { let g = |k: usize| ctl[(i + k + nc - 1) % nc]; let (a, b, c, d) = (g(0), g(1), g(2), g(3)); for k in 0..60 { let t = k as f32 / 60.0; let f = |a: f32, b: f32, c: f32, d: f32| 0.5 * (2.0 * b + (c - a) * t + (2.0 * a - 5.0 * b + 4.0 * c - d) * t * t + (3.0 * b - a - 3.0 * c + d) * t * t * t); p.push((f(a.0, b.0, c.0, d.0), f(a.1, b.1, c.1, d.1))); } }
        let resample = |p: &[(f32, f32)]| -> Vec<(f32, f32)> { let n = p.len(); let mut len = 0.0; let seg: Vec<f32> = (0..n).map(|i| { let q = p[(i + 1) % n]; let l = (q.0 - p[i].0).hypot(q.1 - p[i].1); len += l; l }).collect(); let m = len.round() as usize; let st = len / m as f32; let (mut o, mut i, mut acc) = (vec![], 0, 0.0); for k in 0..m { let t = k as f32 * st; while acc + seg[i] < t && i + 1 < n { acc += seg[i]; i += 1; } let f = (t - acc) / seg[i].max(1e-6); let (a, b) = (p[i], p[(i + 1) % n]); o.push((a.0 + (b.0 - a.0) * f, a.1 + (b.1 - a.1) * f)); } o };
        p = resample(&p);
        if !arena { let n = p.len(); let per = |t: f32, w: f32, sd: u32| { let k = (n as f32 / w).round().max(3.0); let a = t / n as f32 * k; let i = a.floor(); let f = a - i; let f = f * f * (3.0 - 2.0 * f); lerp(hash(i as i32 % k as i32, 3, sd), hash((i as i32 + 1) % k as i32, 3, sd), f) * 2.0 - 1.0 };
            p = (0..n).map(|i| { let (a, b) = (p[(i + n - 3) % n], p[(i + 3) % n]); let (dx, dz) = (b.0 - a.0, b.1 - a.1); let l = dx.hypot(dz); let o = 34.0 * per(i as f32, 170.0, s) + 13.0 * per(i as f32, 74.0, s + 1); (p[i].0 - dz / l * o, p[i].1 + dx / l * o) }).collect(); p = resample(&p); }
        for _ in 0..if arena { 40 } else { 220 } { let n = p.len(); let q: Vec<f32> = (0..n).map(|i| { let (a, b, c) = (p[(i + n - 4) % n], p[i], p[(i + 4) % n]); let k = ((b.0 - a.0) * (c.1 - b.1) - (b.1 - a.1) * (c.0 - b.0)).abs() / 64.0; if k > 1.0 / 15.0 { 0.5 } else { 0.04 } }).collect(); p = (0..n).map(|i| { let (a, c) = (p[(i + n - 1) % n], p[(i + 1) % n]); let w = q[i].max(q[(i + n - 3) % n]).max(q[(i + 3) % n]); (p[i].0 + ((a.0 + c.0) * 0.5 - p[i].0) * w, p[i].1 + ((a.1 + c.1) * 0.5 - p[i].1) * w) }).collect(); }
        p = resample(&p); let n = p.len();
        let mut y: Vec<f32> = p.iter().map(|q| self.base_h(q.0, q.1)).collect(); for _ in 0..420 { let o = y.clone(); for i in 0..n { y[i] = (o[(i + n - 1) % n] + o[i] * 2.0 + o[(i + 1) % n]) * 0.25; } }
        // cut and fill: half way between the lowest and the highest line that keep to the steepest allowed gradient
        let gm = match self.env { Env::Alpine => 0.085, Env::Desert => 0.10, _ => 0.095 }; let (lo, hi) = (graded(&y, gm, 1.0), graded(&y, gm, -1.0)); for i in 0..n { y[i] = (lo[i] + hi[i]) * 0.5; }
        for _ in 0..30 { let o = y.clone(); for i in 0..n { y[i] = (o[(i + n - 1) % n] + o[i] * 2.0 + o[(i + 1) % n]) * 0.25; } }
        if !arena { for i in 0..n { let w = sstep(0.0, 60.0, (i.min(n - i)) as f32); y[i] += w * 0.9 * fbm(i as f32 / 62.0, 0.7, 2, s + 77); } for _ in 0..6 { let o = y.clone(); for i in 0..n { y[i] = (o[(i + n - 1) % n] + o[i] * 2.0 + o[(i + 1) % n]) * 0.25; } } }
        // sags where water gathers across the whole road
        if !arena { let want = match self.env { Env::Forest => 26, Env::Autumn => 24, Env::Desert => 6, _ => 9 }; let mut got: Vec<usize> = vec![]; for _ in 0..want * 8 { if got.len() >= want { break; } let k = (r.f() * n as f32) as usize; let gap = |a: usize| { let d = (a as i32 - k as i32).abs(); d.min(n as i32 - d) }; if gap(0) < 45 || got.iter().any(|&a| gap(a) < 55) { continue; } let sl = (y[(k + 9) % n] - y[(k + n - 9) % n]) / 18.0; if sl.abs() > 0.05 { continue; } let amp = r.r(0.45, 0.65); for o in -26..=26i32 { let j = (k as i32 + o + n as i32) as usize % n; y[j] -= amp * (-(o as f32 / 8.5).powi(2)).exp() + sl * o as f32 * (-(o as f32 / 14.0).powi(2)).exp() * 0.6; } got.push(k); } self.dips = got; }
        // lake or river level: the road stays above it, except where it fords
        if matches!(self.env, Env::Forest | Env::Autumn) { let mut q = y.clone(); q.sort_by(|a, b| a.total_cmp(b)); let lv = q[n / 60]; self.lake = lv; let mi = (0..n).min_by(|&a, &b| y[a].total_cmp(&y[b])).unwrap(); for i in 0..n { let k = ((i + n - mi + n / 2) % n) as f32 - (n / 2) as f32; let t = sstep(26.0, 70.0, k.abs()); let f = y[i].max(lv + 1.1); y[i] = lerp(lv - 0.24, f, t); } }
        if !arena { y = graded(&y, gm + 0.025, 1.0); for _ in 0..8 { let o = y.clone(); for i in 0..n { y[i] = (o[(i + n - 1) % n] + o[i] * 2.0 + o[(i + 1) % n]) * 0.25; } } }
        self.road = (0..n).map(|i| { let (a, b) = (p[(i + n - 1) % n], p[(i + 1) % n]); [p[i].0, y[i], p[i].1, (b.0 - a.0).atan2(-(b.1 - a.1)), 0.0] }).collect();
        for i in 0..n { let mut d = self.road[(i + 3) % n][3] - self.road[(i + n - 3) % n][3]; while d > 3.1416 { d -= 6.2832; } while d < -3.1416 { d += 6.2832; } self.road[i][4] = d / 6.0; }
        let mut best = vec![1e9f32; RG * RG]; for (i, q) in self.road.iter().enumerate() { let (cx, cz) = ((q[0] + HALF) / RC, (q[2] + HALF) / RC); for b in -7..=7i32 { for a in -7..=7i32 { let (x, z) = (cx as i32 + a, cz as i32 + b); if x < 0 || z < 0 || x >= RG as i32 || z >= RG as i32 { continue; } let k = z as usize * RG + x as usize; let d = (x as f32 + 0.5 - cx).hypot(z as f32 + 0.5 - cz); if d < best[k] { best[k] = d; self.look[k] = i as i32; } } } }
        for j in 0..GN { for i in 0..GN { let (x, z) = (i as f32 * GC - HALF, j as f32 * GC - HALF); if let Some(r) = self.project(x, z) { let t = sstep(self.half_w + 3.0, self.half_w + 30.0, r.d.abs()); let k = j * GN + i; self.base[k] = lerp(r.y, self.base[k], t); } } }
    }
    /// where a point lies relative to the road: distance along, sideways (right positive), height of the road there
    pub fn project(&self, x: f32, z: f32) -> Option<Road> {
        let (cx, cz) = (((x + HALF) / RC) as i32, ((z + HALF) / RC) as i32); if x < -HALF || z < -HALF || cx >= RG as i32 || cz >= RG as i32 { return None; } let i0 = self.look[cz as usize * RG + cx as usize]; if i0 < 0 { return None; }
        let n = self.road.len(); let mut i = i0 as usize; let d2 = |i: usize| { let q = &self.road[i]; (q[0] - x).powi(2) + (q[2] - z).powi(2) }; let mut d = d2(i);
        loop { let (a, b) = ((i + 1) % n, (i + n - 1) % n); let (da, db) = (d2(a), d2(b)); if da < d { i = a; d = da; } else if db < d { i = b; d = db; } else { break; } }
        let q = &self.road[i]; let (sh, ch) = q[3].sin_cos(); let (dx, dz) = (x - q[0], z - q[2]); let t = (dx * sh - dz * ch) * 1.0; let k = q[4]; let lat = dx * ch + dz * sh; let t = t / (1.0 - k * lat).max(0.3); let d = lat + 0.5 * k * t * t * -1.0;
        let nb = &self.road[if t > 0.0 { (i + 1) % n } else { (i + n - 1) % n }]; let u = t.abs().min(1.0); Some(Road { s: i as f32 + t, d, i, y: lerp(q[1], nb[1], u) })
    }
    fn make_notes(&mut self) {
        let n = self.road.len(); let k: Vec<f32> = (0..n).map(|i| (-4..=4).map(|o| self.road[(i as i32 + o + n as i32) as usize % n][4]).sum::<f32>() / 9.0).collect(); let mut i = 8; let mut v: Vec<Note> = vec![];
        while i < n - 20 { if k[i].abs() > 0.0065 { let d = k[i].signum(); let mut j = i; let mut mx = 0.0f32; let mut at = i; while j < n - 12 && k[j] * d > 0.0045 { if k[j].abs() > mx { mx = k[j].abs(); at = j; } j += 1; } let len = j - i; if len > 9 { let r = 1.0 / mx; let sev = if r < 19.0 { 1 } else if r < 28.0 { 2 } else if r < 42.0 { 3 } else if r < 62.0 { 4 } else if r < 95.0 { 5 } else { 6 }; v.push(Note { s: i as f32, end: j as f32, dir: d, sev, tight: at > i + len * 6 / 10 && sev < 5, long: len > 75, gap: 999.0 }); } i = j + 3; } else { i += 1; } }
        for a in 0..v.len().saturating_sub(1) { v[a].gap = v[a + 1].s - v[a].end; } self.notes = v;
    }
    fn make_puddles(&mut self) {
        let mut r = Rng(self.seed.wrapping_mul(911) | 1); let n = self.road.len(); let (on, off) = match self.env { Env::Forest => (1900, 1500), Env::Autumn => (1700, 1400), Env::Desert => (260, 260), Env::Alpine => (400, 400), Env::Arena => (26, 60) }; let mut v = vec![]; for k in self.dips.clone() { let q = (0..15).map(|o| self.road[(k + n + o - 7) % n]).min_by(|a, b| a[1].total_cmp(&b[1])).unwrap(); let d = r.s() * 0.8; let (sh, ch) = q[3].sin_cos(); v.push((q[0] + ch * d, q[2] + sh * d, r.r(1.7, self.half_w + 0.3), r.r(2.4, 4.6), q[3], r.r(0.10, 0.20))); }
        for _ in 0..on { let q = self.road[(r.f() * n as f32) as usize % n]; let d = r.s() * (self.half_w - 0.3); let (sh, ch) = q[3].sin_cos(); let rx = r.r(0.5, 1.7); v.push((q[0] + ch * d, q[2] + sh * d, rx, rx * r.r(1.0, 2.6), q[3], r.r(0.05, 0.12))); }
        for _ in 0..off { let q = self.road[(r.f() * n as f32) as usize % n]; let sd = if r.f() < 0.5 { -1.0 } else { 1.0 }; let d = sd * (self.half_w + 3.5 + r.f() * r.f() * 60.0); let (sh, ch) = q[3].sin_cos(); let (x, z) = (q[0] + ch * d, q[2] + sh * d); let e = 2.5; let sl = (self.base_h(x + e, z) - self.base_h(x - e, z)).hypot(self.base_h(x, z + e) - self.base_h(x, z - e)) / (2.0 * e); if sl > 0.055 { continue; } let rx = r.r(1.8, 6.5); v.push((x, z, rx, rx * r.r(0.7, 1.5), r.f() * 6.28, r.r(0.12, 0.34))); }
        for (x, z, rx, rz, a, depth) in v { let mut rim = 1e9f32; let (s, c) = a.sin_cos(); let h0 = |x: f32, z: f32| { let mut h = self.base_h(x, z); if let Some(r) = self.project(x, z) { h += self.section(&r, x, z); } h }; for k in 0..12 { let (q, p) = (k as f32 * 0.5236).sin_cos(); let (u, w) = (p * rx, q * rz); rim = rim.min(h0(x + u * c - w * s, z + u * s + w * c)); } let mid = h0(x, z); if mid - depth > rim - 0.02 { continue; } if self.puddles.iter().any(|p| (p.x - x).hypot(p.z - z) < p.rz.max(p.rx) + rz.max(rx) + 1.5) { continue; } let i = self.puddles.len() as u16; let q = rx.max(rz); for tz in ((z - q) / 16.0).floor() as i32..=((z + q) / 16.0).floor() as i32 { for tx in ((x - q) / 16.0).floor() as i32..=((x + q) / 16.0).floor() as i32 { self.ptile.entry((tx, tz)).or_default().push(i); } } self.puddles.push(Puddle { x, z, rx, rz, c, s, depth, level: rim, rim }); }
    }
    /// cross-section of the road and its shoulders
    fn section(&self, r: &Road, x: f32, z: f32) -> f32 {
        let (w, a) = (self.half_w, r.d.abs()); let g = |c: f32, k: f32| (-((a - c) / k).powi(2)).exp(); let on = 1.0 - sstep(w - 0.2, w + 0.9, a); let bank = -(self.road[r.i][4] * 1.5).clamp(-0.055, 0.055) * r.d * on;
        match self.env {
            Env::Forest => bank - 0.018 * a.min(w) - 0.36 * g(w + 2.0, 0.75) - 0.05 * sstep(w - 0.15, w + 0.25, a) * (1.0 - sstep(w + 0.5, w + 3.0, a)),
            Env::Autumn => bank - 0.012 * a.min(w) - 0.24 * g(w + 1.7, 0.7) - 0.035 * (g(0.85, 0.24)),
            Env::Desert => bank + 0.16 * g(w + 0.7, 0.5) - 0.04 * g(0.9, 0.28),
            Env::Alpine => bank + 0.50 * sstep(w + 0.1, w + 1.1, a) * (1.0 - sstep(w + 1.6, w + 3.4, a) * 0.6) * (0.75 + 0.5 * noise(x / 3.0, z / 3.0, 5)) - 0.03 * g(0.85, 0.25),
            Env::Arena => 0.0,
        }
    }
    pub fn height(&self, x: f32, z: f32) -> f32 { self.eval(x, z).0 }
    /// height, road, share of rock, forest floor 0..1
    fn eval(&self, x: f32, z: f32) -> (f32, Option<Road>) {
        let mut h = self.base_h(x, z); let r = self.project(x, z); let a = r.as_ref().map_or(99.0, |r| r.d.abs()); if let Some(r) = &r { if a < self.half_w + 7.0 { h += self.section(r, x, z); } } let w = self.half_w; let off = sstep(w, w + 2.5, a); let s = self.seed;
        if off > 0.0 && self.env != Env::Arena { let k = match self.env { Env::Desert => 0.6, Env::Alpine => 0.75, _ => 1.0 }; h += off * k * (0.16 * fbm(x / 5.5, z / 5.5, 2, s + 21) + 0.035 * (noise(x / 0.9, z / 0.9, s + 22) - 0.5)); }
        if off < 1.0 { h += (1.0 - off) * match self.env { Env::Forest | Env::Arena => 0.010 * fbm(x / 1.7, z / 1.7, 2, s + 23), Env::Autumn | Env::Desert => 0.022 * fbm(x / 1.4, z / 1.4, 2, s + 23) + 0.012 * (noise(x / 0.45, z / 0.45, s + 24) - 0.5), Env::Alpine => 0.018 * fbm(x / 1.6, z / 1.6, 2, s + 23) }; }
        if let Some(l) = self.ptile.get(&((x / 16.0).floor() as i32, (z / 16.0).floor() as i32)) { for &i in l { let p = &self.puddles[i as usize]; let (dx, dz) = (x - p.x, z - p.z); let (u, v) = ((dx * p.c + dz * p.s) / p.rx, (dz * p.c - dx * p.s) / p.rz); let q = u * u + v * v; if q < 1.0 { let k = 1.0 - q; h -= p.depth * k * k * (3.0 - 2.0 * k); } } }
        (h, r)
    }
    /// standing water level here (or far below), before any splashing
    pub fn rest_level(&self, x: f32, z: f32) -> f32 {
        let mut lv = self.lake; if let Some(l) = self.ptile.get(&((x / 16.0).floor() as i32, (z / 16.0).floor() as i32)) { for &i in l { let p = &self.puddles[i as usize]; let (dx, dz) = (x - p.x, z - p.z); let (u, v) = ((dx * p.c + dz * p.s) / p.rx, (dz * p.c - dx * p.s) / p.rz); if u * u + v * v < 1.0 { if self.fill > 0.02 { lv = lv.max(p.rim - (1.0 - self.fill) * p.depth * 1.15 - 0.006); } } } } lv
    }
    fn deform_at(&self, ix: i32, iz: i32) -> [f32; 2] { self.deform.get(&(ix >> 6, iz >> 6)).map_or([0.0; 2], |t| t[((iz & 63) * 64 + (ix & 63)) as usize]) }
    fn cell(&self, l: usize, ix: i32, iz: i32) -> ([f32; 4], [f32; 4], [u8; 4]) {
        let c = CELL[l]; let (x, z) = (ix as f32 * c, iz as f32 * c); let (mut h, r) = self.eval(x, z); let mut df = [0.0; 2]; if l == 0 { df = self.deform_at(ix, iz); h += df[0]; }
        let (d, s) = r.map_or((99.0, 0.0), |r| (r.d, r.s)); let a = d.abs(); let w = self.half_w; let sd = self.seed;
        let big = fbm(x / 60.0, z / 60.0, 3, sd + 31) * 0.5 + 0.5; let patch = sstep(0.35, 0.68, big + 0.25 * (noise(x / 3.7, z / 3.7, sd + 32) - 0.5));
        let road = 1.0 - sstep(w - 0.25, w + 0.35, a + 0.6 * (noise(x / 1.3, z / 1.3, sd + 33) - 0.5)); let verge = (1.0 - sstep(w + 0.2, w + 1.9, a + 0.9 * (noise(x / 2.1, z / 2.1, sd + 34) - 0.5))) * (1.0 - road);
        ([h, h, 0.0, 0.0], [d.clamp(-90.0, 90.0), s, df[1], self.rest_level(x, z)], [(patch * 255.0) as u8, (road * 255.0) as u8, (verge * 255.0) as u8, 0])
    }
    /// surface under a point, from the same weights that are painted
    pub fn surf(&self, x: f32, z: f32) -> Surf {
        let c = &self.clip[0]; let i = Clip::ix((x / c.cell).round() as i32, (z / c.cell).round() as i32); let w = c.c[i]; let n = c.a[i]; let ny = (1.0 - n[2] * n[2] - n[3] * n[3]).max(0.0).sqrt();
        if w[1] > 127 { return match self.env { Env::Forest => Surf::Tar, Env::Arena => Surf::Tar, Env::Desert | Env::Autumn => Surf::Gravel, Env::Alpine => if w[0] > 238 && ny > 0.9990 { Surf::Ice } else { Surf::Pack } }; }
        if w[2] > 127 { return if self.env == Env::Alpine { Surf::Snow } else { Surf::Gravel }; }
        match self.env { Env::Desert => if ny < 0.80 { Surf::Rock } else if w[0] > 127 { Surf::Dirt } else { Surf::Sand }, Env::Alpine => if ny < 0.74 { Surf::Rock } else { Surf::Snow }, Env::Arena => if x.abs() < 75.0 && z.abs() < 75.0 { Surf::Concrete } else { Surf::Grass }, _ => if ny < 0.74 { Surf::Rock } else if w[0] > 127 { Surf::Dirt } else { Surf::Grass } }
    }
    /// move the grids so they stay centred, filling only what came into range
    pub fn recenter(&mut self, x: f32, z: f32) {
        for l in 0..4 {
            let c = CELL[l]; let step = 4; let (nx, nz) = (((x / c / step as f32).round() as i32) * step - 128, ((z / c / step as f32).round() as i32) * step - 128); let (ox, oz, init) = (self.clip[l].ox, self.clip[l].oz, self.clip[l].init); if init && nx == ox && nz == oz { continue; }
            let n = N as i32; let mut rects = vec![]; if !init || (nx - ox).abs() >= n || (nz - oz).abs() >= n { rects.push((nx, nz, n, n)); } else { if nx > ox { rects.push((ox + n, nz, nx - ox, n)); } if nx < ox { rects.push((nx, nz, ox - nx, n)); } if nz > oz { rects.push((nx, oz + n, n, nz - oz)); } if nz < oz { rects.push((nx, nz, n, oz - nz)); } }
            self.clip[l].ox = nx; self.clip[l].oz = nz; self.clip[l].init = true; for r in rects { self.fill_rect(l, r); }
        }
    }
    /// water stands higher after rain; refill everything that depends on it
    pub fn set_fill(&mut self, f: f32) -> bool { if (f - self.fill).abs() < 0.03 { return false; } self.fill = f; for c in &mut self.clip { c.init = false; } true }
    pub fn fill_rect(&mut self, l: usize, (x0, z0, w, h): (i32, i32, i32, i32)) {
        for z in z0..z0 + h { for x in x0..x0 + w { let (a, b, c) = self.cell(l, x, z); let i = Clip::ix(x, z); let k = &mut self.clip[l]; k.a[i] = a; k.b[i] = b; k.c[i] = c; } } self.finish(l, (x0 - 1, z0 - 1, w + 2, h + 2));
    }
    /// normals, and the height the next coarser grid would have (for seamless blending)
    fn finish(&mut self, l: usize, (x0, z0, w, h): (i32, i32, i32, i32)) {
        let k = &mut self.clip[l]; let n = N as i32; let (x0, z0, x1, z1) = (x0.max(k.ox), z0.max(k.oz), (x0 + w).min(k.ox + n), (z0 + h).min(k.oz + n)); if x1 <= x0 || z1 <= z0 { return; } let e = 1.0 / k.cell; let (ox, oz) = (k.ox, k.oz);
        let g = |a: &Vec<[f32; 4]>, x: i32, z: i32| a[Clip::ix(x.clamp(ox, ox + n - 1), z.clamp(oz, oz + n - 1))][0];
        for z in z0..z1 { for x in x0..x1 {
            let (xa, xb) = ((x - 1).max(ox), (x + 1).min(ox + n - 1)); let (za, zb) = ((z - 1).max(oz), (z + 1).min(oz + n - 1)); let dx = (g(&k.a, xb, z) - g(&k.a, xa, z)) * e / (xb - xa) as f32; let dz = (g(&k.a, x, zb) - g(&k.a, x, za)) * e / (zb - za) as f32; let q = 1.0 / (1.0 + dx * dx + dz * dz).sqrt();
            let (rx, rz) = (x & 3, z & 3); let (bx, bz) = (x - rx, z - rz); let (u, v) = (rx as f32 * 0.25, rz as f32 * 0.25); let hc = if u + v < 1.0 { let a = g(&k.a, bx, bz); a + (g(&k.a, bx + 4, bz) - a) * u + (g(&k.a, bx, bz + 4) - a) * v } else { let d = g(&k.a, bx + 4, bz + 4); d + (g(&k.a, bx, bz + 4) - d) * (1.0 - u) + (g(&k.a, bx + 4, bz) - d) * (1.0 - v) };
            let i = Clip::ix(x, z); k.a[i][1] = hc; k.a[i][2] = -dx * q; k.a[i][3] = -dz * q;
        } }
        k.dirty.push((x0, z0, x1 - x0, z1 - z0));
    }
    /// height and normal of the drawn triangle at a point
    pub fn hit(&self, x: f32, z: f32) -> (f32, Vec3) {
        for c in &self.clip[..3] { let (gx, gz) = (x / c.cell, z / c.cell); let (ix, iz) = (gx.floor() as i32, gz.floor() as i32); if ix < c.ox || iz < c.oz || ix >= c.ox + M || iz >= c.oz + M { continue; }
            let (u, v) = (gx - ix as f32, gz - iz as f32); let (a, b, d, e) = (c.a[Clip::ix(ix, iz)][0], c.a[Clip::ix(ix + 1, iz)][0], c.a[Clip::ix(ix, iz + 1)][0], c.a[Clip::ix(ix + 1, iz + 1)][0]);
            let (h, dx, dz) = if u + v < 1.0 { (a + (b - a) * u + (d - a) * v, b - a, d - a) } else { (e + (d - e) * (1.0 - u) + (b - e) * (1.0 - v), e - d, e - b) }; let n = vec3(-dx / c.cell, 1.0, -dz / c.cell); return (h, n.normalize()); }
        (self.height(x, z), Vec3::Y)
    }
    /// press or pile up the ground at a grid point; `t` paints it (mud, skid marks)
    pub fn press(&mut self, ix: i32, iz: i32, dh: f32, lo: f32, hi: f32, t: f32) {
        let q = &mut self.deform.entry((ix >> 6, iz >> 6)).or_insert_with(|| Box::new([[0.0; 2]; 4096]))[((iz & 63) * 64 + (ix & 63)) as usize]; let o = q[0]; q[0] = (o + dh).clamp(lo.min(o), hi.max(o)); q[1] = if t < 0.0 { q[1].min(t) } else { q[1].max(t) }; let (d, t) = (q[0] - o, q[1]); let i = Clip::ix(ix, iz); let k = &mut self.clip[0]; if ix >= k.ox && iz >= k.oz && ix < k.ox + N as i32 && iz < k.oz + N as i32 { k.a[i][0] += d; k.b[i][2] = t; }
    }
    pub fn pressed(&mut self, r: (i32, i32, i32, i32)) { self.finish(0, (r.0 - 1, r.1 - 1, r.2 + 2, r.3 + 2)); }
    pub fn at(&self, s: f32, d: f32) -> (Vec3, f32) { let n = self.road.len(); let i = s.rem_euclid(n as f32); let a = &self.road[i as usize % n]; let b = &self.road[(i as usize + 1) % n]; let f = i.fract(); let h = a[3]; let (sh, ch) = h.sin_cos(); (vec3(lerp(a[0], b[0], f) + ch * d, lerp(a[1], b[1], f), lerp(a[2], b[2], f) + sh * d), h) }
}
