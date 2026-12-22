//! Wood: every tree near the car is a bending rod made of masses. It sways, bends, and snaps where the stress is
//! higher than green wood can take. The broken part is the same rod, just no longer rooted.
use glam::{vec3a, Vec3A};
use crate::ground::Ground;
use crate::noise::Rng;
pub struct Rod {
    pub id: u32, pub kind: u8, pub p: Vec<Vec3A>, pub v: Vec<Vec3A>, pub f: Vec<Vec3A>, pub m: Vec<f32>, pub r: Vec<f32>, pub crown: Vec<f32>, pub len: f32, pub fixed: usize, pub ei: Vec<f32>, pub mom: Vec<f32>,
    /// how far up the original plant this piece starts, in rod nodes
    pub base: usize, pub hot: f32, pub age: f32, pub load: f32, pub scale: f32, pub yaw: f32, pub gone: bool,
}
pub const E_WOOD: f32 = 9.0e9;
impl Rod {
    /// foot of the trunk, height, radius at a height fraction, crown radius at a height fraction
    pub fn tree(id: u32, kind: u8, at: Vec3A, h: f32, strength: f32, rad: impl Fn(f32) -> f32, crown: impl Fn(f32) -> f32, scale: f32, yaw: f32) -> Self {
        let n = ((h / 0.95) as usize).clamp(4, 13); let stump = (rad(0.03) * 1.6 - 0.12).clamp(0.0, 0.40); let len = (h - stump) / n as f32; let mut q = Rod { id, kind, p: vec![], v: vec![], f: vec![], m: vec![], r: vec![], crown: vec![], len, fixed: 2, ei: vec![], mom: vec![], base: 0, hot: 0.0, age: 0.0, load: 0.0, scale, yaw, gone: false };
        for i in 0..n + 2 { let y = stump + (i as f32 - 1.0) * len; let t = (y / h).clamp(0.0, 1.0); let r = rad(t).max(0.012); q.p.push(at + vec3a(0.0, y, 0.0)); q.v.push(Vec3A::ZERO); q.f.push(Vec3A::ZERO); q.r.push(r); let c = if y < 0.0 { 0.0 } else { crown(t) }; q.crown.push(c); q.m.push((800.0 * 3.1416 * r * r * len + 5.0 * c * c * len + 0.4).max(0.6)); q.ei.push(E_WOOD * 0.7854 * r.powi(4)); q.mom.push(strength * 0.7854 * r.powi(3)); } q
    }
    pub fn stick(id: u32, kind: u8, a: Vec3A, b: Vec3A, n: usize, r: f32, dens: f32, v: Vec3A) -> Self {
        let len = (b - a).length() / n as f32; let mut q = Rod { id, kind, p: vec![], v: vec![], f: vec![], m: vec![], r: vec![], crown: vec![], len, fixed: 0, ei: vec![], mom: vec![], base: 0, hot: 1.0, age: 0.0, load: 0.0, scale: 1.0, yaw: 0.0, gone: false };
        for i in 0..=n { q.p.push(a.lerp(b, i as f32 / n as f32)); q.v.push(v); q.f.push(Vec3A::ZERO); q.r.push(r); q.crown.push(0.0); q.m.push((dens * 3.1416 * r * r * len).max(0.25)); q.ei.push(E_WOOD * 0.7854 * r.powi(4)); q.mom.push(40e6 * 0.7854 * r.powi(3)); } q
    }
    /// adds bending, stretch, wind, ground; returns the node where it broke
    pub fn forces(&mut self, dt: f32, g: &Ground, org: Vec3A, wind: Vec3A) -> Option<usize> {
        let n = self.p.len(); let l = self.len; let mut brk = None; let lim = 0.16 / (dt * dt);
        for i in 0..n - 1 { let d = self.p[i + 1] - self.p[i]; let q = d.length().max(1e-4); let u = d / q; let mm = self.m[i].min(self.m[i + 1]); let k = (E_WOOD * 3.1416 * self.r[i] * self.r[i] / l).min(lim * mm); let f = u * (k * (q - l) + 0.25 * mm / dt * 0.1 * (self.v[i + 1] - self.v[i]).dot(u)); self.f[i] += f; self.f[i + 1] -= f; }
        for i in 1..n - 1 { let c = self.p[i - 1] - self.p[i] * 2.0 + self.p[i + 1]; let mm = self.m[i - 1].min(self.m[i]).min(self.m[i + 1]); let k = (self.ei[i] / (l * l * l)).min(lim * 0.35 * mm); let cv = self.v[i - 1] - self.v[i] * 2.0 + self.v[i + 1];
            let f = c * k; let m = f.length() * l; if m > self.mom[i] && (i >= self.fixed.max(1)) || (self.fixed == 2 && i == 1 && m > self.mom[1]) { if brk.map_or(true, |b: (usize, f32)| m / self.mom[i] > b.1) { brk = Some((i, m / self.mom[i])); } } let f = f + cv * (0.012 * mm / dt); self.f[i - 1] -= f; self.f[i] += f * 2.0; self.f[i + 1] -= f; }
        for i in self.fixed..n { let c = self.crown[i]; let rv = wind * (0.35 + 0.65 * (i as f32 / n as f32)) - self.v[i]; let s = rv.length(); self.f[i] += rv * (0.6 * (0.55 * c * l + self.r[i] * 2.0 * l) * s + 0.02 * self.m[i]); self.f[i].y -= 9.81 * self.m[i];
            if self.hot > 0.0 { let w = self.p[i] + org; let (h, nn) = g.hit(w.x, w.z); let y = w.y - h; let nn: Vec3A = nn.into(); let r = self.r[i]; let mut nf = 0.0;
                if y < r { let pen = (r - y) * nn.y; let vn = self.v[i].dot(nn); nf += (pen * (lim * 0.3 * self.m[i]).min(6e5) - vn.min(0.0) * 0.02 * self.m[i] / dt).max(0.0); } if c > 0.0 && y < c * 0.8 && self.base + i > 3 { let q = c * 0.8 - y; nf += self.m[i] * (6.0 * q / c + 14.0 * q * q); self.f[i] -= self.v[i] * self.m[i] * 1.6; }
                if nf > 0.0 { let vt = self.v[i] - nn * self.v[i].dot(nn); let s = vt.length(); self.f[i] += nn * nf - vt * ((0.62 * nf) / (s + 0.08)).min(0.25 * self.m[i] / dt); } } }
        brk.map(|b| b.0)
    }
    pub fn step(&mut self, dt: f32) { let n = self.p.len(); for i in 0..self.fixed { self.f[i] = Vec3A::ZERO; self.v[i] = Vec3A::ZERO; } let k = 1.0 - 0.12 * dt; for i in self.fixed..n { self.v[i] = (self.v[i] + self.f[i] * (dt / self.m[i])) * k; self.p[i] += self.v[i] * dt; self.f[i] = Vec3A::ZERO; } self.age += dt; }
    /// snap at node i: this keeps the lower part, the upper part is returned
    pub fn split(&mut self, i: usize, r: &mut Rng) -> Rod {
        let c = |v: &Vec<Vec3A>| v[i..].to_vec(); let s = |v: &Vec<f32>| v[i..].to_vec(); let mut up = Rod { id: self.id, kind: self.kind, p: c(&self.p), v: c(&self.v), f: vec![Vec3A::ZERO; self.p.len() - i], m: s(&self.m), r: s(&self.r), crown: s(&self.crown), len: self.len, fixed: 0, ei: s(&self.ei), mom: s(&self.mom), base: self.base + i, hot: 1.0, age: 0.0, load: 0.0, scale: self.scale, yaw: self.yaw, gone: false };
        up.m[0] *= 0.5; up.p[0].y += 0.03; up.v[0] += vec3a(r.s(), r.f(), r.s()) * 0.3; for a in [&mut self.p, &mut self.v, &mut self.f] { a.truncate(i + 1); } for a in [&mut self.m, &mut self.r, &mut self.crown, &mut self.ei, &mut self.mom] { a.truncate(i + 1); } if self.m.len() > self.fixed { let k = self.m.len() - 1; self.m[k] *= 0.5; } up
    }
    pub fn energy(&self) -> f32 { self.v.iter().map(|v| v.length_squared()).fold(0.0, f32::max) }
}
