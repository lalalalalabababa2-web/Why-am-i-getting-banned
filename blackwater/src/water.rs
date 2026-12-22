//! Standing water as water: a shallow-water grid that follows the car on the same points as the ground grid. It lies
//! level in real hollows, is pushed aside by wheels and bodywork, sloshes back, fills in rain and dries in sun.
use crate::ground::*; use glam::Vec3;
pub const W: usize = 192; const WI: i32 = W as i32; pub const S: f32 = CELL[0];
pub struct Water { pub ox: i32, pub oz: i32, /* ground, depth, flow x, flow z, foam */ pub g: Vec<f32>, pub d: Vec<f32>, pub u: Vec<f32>, pub w: Vec<f32>, pub foam: Vec<f32>, pub rest: Vec<f32>, pub tex: Vec<[f32; 4]>, acc: f32, pub init: bool, pub wet: usize }
impl Water {
    pub fn new() -> Self { let z = || vec![0.0f32; W * W]; Water { ox: 0, oz: 0, g: z(), d: z(), u: z(), w: z(), foam: z(), rest: z(), tex: vec![[0.0; 4]; W * W], acc: 0.0, init: false, wet: 0 } }
    fn ix(x: i32, z: i32) -> usize { (z.rem_euclid(WI) * WI + x.rem_euclid(WI)) as usize }
    pub fn recenter(&mut self, gr: &Ground, x: f32, z: f32) {
        let (nx, nz) = (((x / S / 4.0).round() as i32) * 4 - WI / 2, ((z / S / 4.0).round() as i32) * 4 - WI / 2); if self.init && nx == self.ox && nz == self.oz { return; } let (ox, oz) = (self.ox, self.oz); let all = !self.init || (nx - ox).abs() >= WI || (nz - oz).abs() >= WI;
        for j in nz..nz + WI { for i in nx..nx + WI { if !all && i >= ox && i < ox + WI && j >= oz && j < oz + WI { continue; } let k = Self::ix(i, j); let t = Clip::ix(i, j); let h = gr.clip[0].a[t][0]; let lv = gr.rest_level(i as f32 * S, j as f32 * S); self.g[k] = h; self.d[k] = (lv - h).max(0.0); self.rest[k] = lv; self.u[k] = 0.0; self.w[k] = 0.0; self.foam[k] = 0.0; } } self.ox = nx; self.oz = nz; self.init = true;
    }
    /// bodies: position, velocity, radius, how deep they reach
    pub fn step(&mut self, gr: &Ground, dt: f32, rain: f32, dry: f32, bodies: &[(Vec3, Vec3, f32)]) {
        let n = WI; let (x0, z0) = (self.ox, self.oz); self.acc = (self.acc + dt).min(0.06); let h = 1.0 / 120.0; let gravity = 9.81;
        for j in z0..z0 + n { for i in x0..x0 + n { let k = Self::ix(i, j); self.g[k] = gr.clip[0].a[Clip::ix(i, j)][0]; } }
        while self.acc >= h { self.acc -= h;
            // flow between cells, driven by the difference in water level
            for j in z0..z0 + n - 1 { for i in x0..x0 + n - 1 { let a = Self::ix(i, j); let (b, c) = (Self::ix(i + 1, j), Self::ix(i, j + 1)); let la = self.g[a] + self.d[a]; if self.d[a] > 0.0 || self.d[b] > 0.0 { let lb = self.g[b] + self.d[b]; let up = if la > lb { (la - self.g[b].max(self.g[a])).max(0.0).min(self.d[a]) } else { (lb - self.g[a].max(self.g[b])).max(0.0).min(self.d[b]) }; self.u[a] = if up < 5e-4 { 0.0 } else { (self.u[a] + gravity * (la - lb) / S * h) * (1.0 - (0.35 + 0.012 / (up + 0.004)) * h).max(0.0) }.clamp(-4.0, 4.0); } else { self.u[a] = 0.0; } if self.d[a] > 0.0 || self.d[c] > 0.0 { let lc = self.g[c] + self.d[c]; let up = if la > lc { (la - self.g[c].max(self.g[a])).max(0.0).min(self.d[a]) } else { (lc - self.g[a].max(self.g[c])).max(0.0).min(self.d[c]) }; self.w[a] = if up < 5e-4 { 0.0 } else { (self.w[a] + gravity * (la - lc) / S * h) * (1.0 - (0.35 + 0.012 / (up + 0.004)) * h).max(0.0) }.clamp(-4.0, 4.0); } else { self.w[a] = 0.0; } } }
            // things moving through it shove it along
            for (p, v, r) in bodies { let (ci, cj) = ((p.x / S).round() as i32, (p.z / S).round() as i32); let m = (r / S).ceil() as i32 + 1; let sp = v.x.hypot(v.z); if sp < 0.2 { continue; } for j in cj - m..=cj + m { for i in ci - m..=ci + m { if i <= x0 || j <= z0 || i >= x0 + n - 2 || j >= z0 + n - 2 { continue; } let k = Self::ix(i, j); if self.d[k] < 0.003 { continue; } let (dx, dz) = (i as f32 * S - p.x, j as f32 * S - p.z); let q = (dx * dx + dz * dz).sqrt(); if q > r + S || p.y - r > self.g[k] + self.d[k] { continue; } let l = 1.0 / (q + 0.05); let f = 0.30; let s = sp.min(9.0); self.u[k] += ((v.x / sp * 0.55 + dx * l * 0.8) * s * 0.42 - self.u[k]) * f; self.w[k] += ((v.z / sp * 0.55 + dz * l * 0.8) * s * 0.42 - self.w[k]) * f; self.foam[k] = (self.foam[k] + s * 0.03).min(1.0); } } }
            // move it, never more than there is
            for j in z0..z0 + n - 1 { for i in x0..x0 + n - 1 { let a = Self::ix(i, j); let (b, c) = (Self::ix(i + 1, j), Self::ix(i, j + 1)); let u = self.u[a]; if u != 0.0 { let src = if u > 0.0 { a } else { b }; let q = (u.abs() * self.d[src] * h / S).min(self.d[src] * 0.24) * u.signum(); self.d[a] -= q; self.d[b] += q; } let w = self.w[a]; if w != 0.0 { let src = if w > 0.0 { a } else { c }; let q = (w.abs() * self.d[src] * h / S).min(self.d[src] * 0.24) * w.signum(); self.d[a] -= q; self.d[c] += q; } } } }
        // rain tops hollows up to where they would stand, sun takes it away; far edge is held at rest
        let gain = rain * 0.0022 * dt; let loss = dry * 0.0009 * dt; self.wet = 0; for j in z0..z0 + n { for i in x0..x0 + n { let k = Self::ix(i, j); let e = (i - x0).min(j - z0).min(x0 + n - 1 - i).min(z0 + n - 1 - j); if e < 4 { let r = (self.rest[k] - self.g[k]).max(0.0); self.d[k] += (r - self.d[k]) * 0.3; } let dd = self.d[k]; if dd > 0.0 { if self.g[k] + dd < self.rest[k] + 0.01 { self.d[k] += gain; } self.d[k] = (self.d[k] - loss - if dd < 0.004 { 0.0025 * dt } else { 0.0 }).max(0.0); self.wet += 1; } self.foam[k] *= 1.0 - (1.1 * dt).min(0.5); let i4 = (((j & (WI - 1)) * 0) as usize, k).1; self.tex[i4] = [self.g[k] + self.d[k], self.d[k], self.foam[k], 0.5 * (self.u[k].abs() + self.w[k].abs())]; } }
    }
    pub fn depth(&self, x: f32, z: f32) -> f32 { let (i, j) = ((x / S).round() as i32, (z / S).round() as i32); if i < self.ox || j < self.oz || i >= self.ox + WI || j >= self.oz + WI { return 0.0; } let k = Self::ix(i, j); self.d[k] }
    pub fn volume(&self) -> f32 { self.d.iter().sum::<f32>() * S * S }
}
