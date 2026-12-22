//! What stands in a world: trees, rocks and concrete, each with the shape that is drawn.
use crate::ground::*; use crate::noise::*; use glam::{vec3, Vec3, Vec3A}; use std::collections::HashMap;
#[derive(Clone, Copy, PartialEq, Debug)] pub enum Kind { Tree, Rock, Box, Post }
#[derive(Clone)] pub struct Thing { pub kind: Kind, pub model: u8, pub p: Vec3, pub yaw: f32, pub s: f32, pub tilt: [f32; 2], pub half: Vec3, pub tint: f32, pub broken: bool }
/// one plant or rock model as physics sees it
#[derive(Clone, Default)] pub struct Shape { pub h: f32, pub trunk: Vec<[f32; 2]>, pub crown: Vec<[f32; 2]>, pub star: Vec<f32>, pub cy: f32, pub rmax: f32 }
pub const SU: usize = 32; pub const SV: usize = 16;
pub fn curve(c: &[[f32; 2]], t: f32) -> f32 { if c.is_empty() { return 0.0; } let mut i = 0; while i + 1 < c.len() && c[i + 1][0] < t { i += 1; } if i + 1 >= c.len() { return c[c.len() - 1][1]; } let (a, b) = (c[i], c[i + 1]); lerp(a[1], b[1], ((t - a[0]) / (b[0] - a[0]).max(1e-5)).clamp(0.0, 1.0)) }
impl Shape {
    /// distance from the middle of a rock to its surface in a direction, measured from the model itself
    pub fn radius(&self, d: Vec3A) -> f32 { let u = (d.z.atan2(d.x) / 6.283185 + 1.0).fract() * SU as f32; let v = (d.y.clamp(-1.0, 1.0).acos() / 3.141593 * SV as f32 - 0.5).clamp(0.0, SV as f32 - 1.001); let (i, j) = (u as usize, v as usize); let (a, b) = (u - i as f32, v - j as f32); let g = |i: usize, j: usize| self.star[j * SU + i % SU]; lerp(lerp(g(i, j), g(i + 1, j), a), lerp(g(i, j + 1), g(i + 1, j + 1), a), b) }
    /// star radius table and height from triangles
    pub fn rock(pos: &[[f32; 3]], idx: &[u32]) -> Shape { let (mut lo, mut hi) = (Vec3A::splat(1e9), Vec3A::splat(-1e9)); for p in pos { let v = Vec3A::from(*p); lo = lo.min(v); hi = hi.max(v); } let c = Vec3A::new((lo.x + hi.x) * 0.5, lo.y + (hi.y - lo.y) * 0.4, (lo.z + hi.z) * 0.5); let mut star = vec![0.0f32; SU * SV];
        for j in 0..SV { for i in 0..SU { let (u, v) = (i as f32 / SU as f32 * 6.283185, (j as f32 + 0.5) / SV as f32 * 3.141593); let d = Vec3A::new(u.cos() * v.sin(), v.cos(), u.sin() * v.sin()); let mut best = 0.0f32; for t in idx.chunks(3) { let (a, b, e) = (Vec3A::from(pos[t[0] as usize]) - c, Vec3A::from(pos[t[1] as usize]) - c, Vec3A::from(pos[t[2] as usize]) - c); let (e1, e2) = (b - a, e - a); let p = d.cross(e2); let det = e1.dot(p); if det.abs() < 1e-9 { continue; } let u = -a.dot(p) / det; if !(-0.001..=1.001).contains(&u) { continue; } let q = (-a).cross(e1); let w = d.dot(q) / det; if w < -0.001 || u + w > 1.001 { continue; } let t = e2.dot(q) / det; best = best.max(t); } star[j * SU + i] = best; } }
        for _ in 0..4 { let o = star.clone(); for j in 0..SV { for i in 0..SU { if o[j * SU + i] <= 0.0 { let mut s = 0.0; let mut n = 0.0; for (a, b) in [(1, 0), (SU - 1, 0), (0, 1), (0, SV * 4 - 1)] { let jj = (j + b).min(SV - 1); let q = o[jj * SU + (i + a) % SU]; if q > 0.0 { s += q; n += 1.0; } } if n > 0.0 { star[j * SU + i] = s / n; } } } } }
        let rmax = star.iter().cloned().fold(0.0, f32::max); Shape { h: hi.y - lo.y, star, cy: c.y, rmax, ..Default::default() } }
}
/// share of each model, scale range, how close to the road, and which slope it accepts
pub struct Mix { pub kind: Kind, pub model: u8, pub w: f32, pub s: [f32; 2] }
pub struct Things { pub v: Vec<Thing>, pub tile: HashMap<(i32, i32), Vec<u32>>, pub shapes: Vec<Shape> }
pub const TILE: f32 = 24.0;
impl Things {
    pub fn new(g: &Ground, shapes: Vec<Shape>, seed: u32) -> Self {
        use Kind::*; let m = |kind, model, w, a, b| Mix { kind, model, w, s: [a, b] };
        // model numbers follow assets.rs: trees first, then rocks
        let (trees, rocks, tree_step, rock_n): (Vec<Mix>, Vec<Mix>, f32, usize) = match g.env {
            Env::Forest => (vec![m(Tree, 0, 0.36, 0.75, 1.15), m(Tree, 1, 0.28, 0.75, 1.15), m(Tree, 2, 0.16, 0.7, 1.1), m(Tree, 3, 0.20, 0.7, 1.2)], vec![m(Rock, 0, 0.5, 0.5, 1.3), m(Rock, 1, 0.5, 0.5, 1.2)], 4.6, 500),
            Env::Autumn => (vec![m(Tree, 0, 0.55, 0.7, 1.15), m(Tree, 1, 0.30, 0.6, 1.0), m(Tree, 2, 0.15, 0.6, 1.0)], vec![m(Rock, 0, 0.5, 0.4, 1.0), m(Rock, 1, 0.5, 0.4, 1.0)], 8.2, 350),
            Env::Alpine => (vec![m(Tree, 0, 0.5, 0.6, 1.05), m(Tree, 1, 0.3, 0.6, 1.0), m(Tree, 2, 0.2, 0.6, 1.0)], vec![m(Rock, 0, 0.5, 0.7, 2.0), m(Rock, 1, 0.5, 0.6, 1.8)], 6.6, 700),
            Env::Desert => (vec![m(Tree, 0, 0.4, 0.6, 1.1), m(Tree, 1, 0.6, 0.6, 1.1)], vec![m(Rock, 0, 0.4, 0.4, 1.8), m(Rock, 1, 0.3, 0.4, 1.8), m(Rock, 2, 0.3, 0.4, 1.6)], 22.0, 1300),
            Env::Arena => (vec![m(Tree, 0, 0.6, 0.7, 1.1), m(Tree, 1, 0.4, 0.7, 1.1)], vec![m(Rock, 0, 0.5, 0.5, 1.4), m(Rock, 1, 0.5, 0.5, 1.4)], 13.0, 60) };
        let nt = trees.len() as u8; let mut r = Rng(seed.wrapping_mul(40503) | 1); let mut t = Things { v: vec![], tile: HashMap::new(), shapes }; let pick = |l: &Vec<Mix>, x: f32| -> usize { let mut q = x * l.iter().map(|m| m.w).sum::<f32>(); for (i, m) in l.iter().enumerate() { q -= m.w; if q <= 0.0 { return i; } } l.len() - 1 };
        let lim = 470.0f32.max(HALF - 60.0); let n = (lim * 2.0 / tree_step) as i32;
        for j in 0..n { for i in 0..n { let (x, z) = (-lim + (i as f32 + 0.5 + r.s() * 0.45) * tree_step, -lim + (j as f32 + 0.5 + r.s() * 0.45) * tree_step); let (a, b, c, e) = (r.f(), r.f(), r.f(), r.f()); let d = g.project(x, z).map_or(999.0, |q| q.d.abs()); if d < g.half_w + 2.6 || d > 210.0 { continue; }
            if g.env == Env::Arena && (x * x + z * z).sqrt() < 330.0 && d > 14.0 { continue; } let cl = fbm(x / 70.0, z / 70.0, 3, seed + 60) * 0.5 + 0.5; let want = match g.env { Env::Forest => 0.55 + 0.45 * sstep(0.25, 0.5, cl), Env::Autumn => 0.15 + 0.85 * sstep(0.42, 0.6, cl), Env::Alpine => 0.10 + 0.9 * sstep(0.38, 0.55, cl), Env::Desert => 0.25 + 0.75 * sstep(0.4, 0.6, cl), Env::Arena => 0.5 }; if a > want * if d > 90.0 { 0.6 } else { 1.0 } { continue; }
            let h = g.height(x, z); let sl = (g.height(x + 1.5, z) - h).hypot(g.height(x, z + 1.5) - h) / 1.5; if sl > 0.75 || h < g.lake + 0.25 || g.rest_level(x, z) > h + 0.02 { continue; } if g.env == Env::Alpine && h > 230.0 { continue; } let e = 11.0; let ring = [g.height(x + e, z), g.height(x - e, z), g.height(x, z + e), g.height(x, z - e)]; if (h - ring.iter().sum::<f32>() * 0.25).abs() > 1.5 || (ring[0] - ring[1]).hypot(ring[2] - ring[3]) > 1.5 * e { continue; } // no trees on peaks, edges and cliffs
            let q = &trees[pick(&trees, b)]; let s = lerp(q.s[0], q.s[1], c); t.v.push(Thing { kind: Tree, model: q.model, p: vec3(x, h, z), yaw: e * 6.283, s, tilt: [r.s() * 0.04, r.s() * 0.04], half: Vec3::ZERO, tint: r.f(), broken: false }); } }
        for _ in 0..rock_n * 3 { let i = (r.f() * g.road.len() as f32) as usize; let sd = if r.f() < 0.5 { -1.0 } else { 1.0 }; let q = &rocks[pick(&rocks, r.f())]; let f = r.f(); let s = lerp(q.s[0], q.s[1], f * f * f); let sh = &t.shapes[(nt + q.model) as usize]; let d = g.half_w + 1.4 + sh.rmax * s + r.f() * r.f() * 120.0; let (p, _) = g.at(i as f32, sd * d); if g.project(p.x, p.z).map_or(false, |q| q.d.abs() < g.half_w + 1.0 + sh.rmax * s) { continue; }
            let mut lo = 1e9f32; for k in 0..6 { let (a, b) = (k as f32 * 1.047).sin_cos(); lo = lo.min(g.height(p.x + a * sh.rmax * s * 0.6, p.z + b * sh.rmax * s * 0.6)); } t.v.push(Thing { kind: Rock, model: nt + q.model, p: vec3(p.x, lo - 0.12 * sh.h * s, p.z), yaw: r.f() * 6.283, s, tilt: [0.0; 2], half: Vec3::ZERO, tint: r.f(), broken: false }); if t.v.len() > 60000 { break; } }
        if g.env != Env::Arena { let n = g.road.len(); let mut i = 30; while i < n - 10 { let k = g.road[i][4]; if k.abs() > 0.011 || g.env == Env::Alpine { for s in if g.env == Env::Alpine { vec![-1.0f32, 1.0] } else { vec![-k.signum()] } { let (p, h) = g.at(i as f32, s * (g.half_w + 1.15)); let y = g.height(p.x, p.z); t.v.push(Thing { kind: Post, model: 200, p: vec3(p.x, y, p.z), yaw: h, s: if g.env == Env::Alpine { 1.9 } else { 1.05 }, tilt: [r.s() * 0.05, r.s() * 0.05], half: Vec3::ZERO, tint: r.f(), broken: false }); } } i += if g.env == Env::Alpine { 22 } else { 9 }; } }
        else { let mut b = |x: f32, z: f32, y: f32, hx: f32, hy: f32, hz: f32, yaw: f32, pitch: f32, m: u8| t.v.push(Thing { kind: Box, model: m, p: vec3(x, y, z), yaw, s: 1.0, tilt: [pitch, 0.0], half: vec3(hx, hy, hz), tint: 0.5, broken: false });
            b(0.0, -62.0, 1.6, 9.0, 1.6, 1.0, 0.0, 0.0, 210); b(16.0, -58.0, 1.6, 4.0, 1.6, 1.0, 0.9, 0.0, 210); // walls
            for k in 0..5 { b(-45.0 + k as f32 * 8.0, 40.0, 0.0, 2.2, 0.35, 6.0, 0.0, 0.10 + 0.06 * k as f32, 211); } // ramps
            for k in 0..9 { b(-30.0, -40.0 + k as f32 * 7.0, 0.62, 0.30, 0.62, 0.30, 0.0, 0.0, 212); } // bollards
            for k in 0..10 { b(28.0 + if k % 2 == 0 { -0.95 } else { 0.95 }, 30.0 - k as f32 * 3.1, 0.0, 0.8, 0.16, 0.35, 0.0, 0.0, 212); } // offset kerbs
            for k in 0..7 { b(50.0, -45.0 + k as f32 * 3.2, 0.45, 0.35, 0.45, 1.5, 0.0, 0.0, 210); } b(-58.0, 0.0, 1.5, 5.0, 0.4, 9.0, 0.0, 0.0, 211); b(-58.0, 15.4, 0.55, 5.0, 0.35, 7.2, 0.0, 0.185, 211); }
        for (i, q) in t.v.iter().enumerate() { let e = q.half.x.max(q.half.z).max(if q.kind == Rock { t.shapes[q.model as usize].rmax * q.s } else { 0.0 }); for tz in ((q.p.z - e) / TILE).floor() as i32..=((q.p.z + e) / TILE).floor() as i32 { for tx in ((q.p.x - e) / TILE).floor() as i32..=((q.p.x + e) / TILE).floor() as i32 { t.tile.entry((tx, tz)).or_default().push(i as u32); } } }
        t
    }
    pub fn near(&self, x: f32, z: f32, r: f32, mut f: impl FnMut(u32, &Thing)) { for tz in ((z - r) / TILE).floor() as i32..=((z + r) / TILE).floor() as i32 { for tx in ((x - r) / TILE).floor() as i32..=((x + r) / TILE).floor() as i32 { if let Some(l) = self.tile.get(&(tx, tz)) { for &i in l { f(i, &self.v[i as usize]); } } } } }
}
