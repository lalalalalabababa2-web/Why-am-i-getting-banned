//! Car file reader and the shrink-wrapped hull that is used for every collision.
use glam::{vec3a, Vec3A};
pub struct Part { pub name: String, pub pos: Vec<[f32; 3]>, pub nk: Vec<[i8; 4]>, pub uv: Vec<[f32; 2]>, pub ao: Vec<[u8; 4]>, pub col: Vec<[u8; 4]>, pub idx: Vec<u32> }
pub struct CarMesh { pub parts: Vec<Part>, pub wheels: [[f32; 3]; 4], pub r: f32, pub layers: usize }
fn nums(s: &str) -> Vec<f32> { s.split(|c: char| !(c.is_ascii_digit() || c == '.' || c == '-' || c == 'e')).filter_map(|t| t.parse().ok()).collect() }
impl CarMesh {
    pub fn read(b: &[u8]) -> Self {
        let n = u32::from_le_bytes(b[..4].try_into().unwrap()) as usize; let h = std::str::from_utf8(&b[4..4 + n]).unwrap(); let mut o = 4 + n;
        let (a, z) = (h.find("\"wheels\"").unwrap(), h.find("\"r\"").unwrap()); let w = nums(&h[a..z]); let mut wheels = [[0.0; 3]; 4]; for i in 0..12 { wheels[i / 3][i % 3] = w[i]; } // file order: FL RL RR FR -> FL FR RL RR
        let wheels = [wheels[0], wheels[3], wheels[1], wheels[2]]; let tail = nums(&h[z + 3..]); let (r, layers) = (tail[0], *tail.last().unwrap() as usize); let mut parts = vec![];
        for e in h[..a].split('[').skip(2) { let q: Vec<&str> = e.split('"').collect(); if q.len() < 3 { continue; } let k = nums(q[2]); let (nv, ni) = (k[0] as usize, k[1] as usize);
            let f = |o: &mut usize| { let v = f32::from_le_bytes(b[*o..*o + 4].try_into().unwrap()); *o += 4; v }; let pos = (0..nv).map(|_| [f(&mut o), f(&mut o), f(&mut o)]).collect();
            let nk = b[o..o + nv * 4].chunks(4).map(|c| [c[0] as i8, c[1] as i8, c[2] as i8, c[3] as i8]).collect(); o += nv * 4; let uv = (0..nv).map(|_| [f(&mut o), f(&mut o)]).collect();
            let g = |o: &mut usize| { let v = b[*o..*o + nv * 4].chunks(4).map(|c| [c[0], c[1], c[2], c[3]]).collect::<Vec<_>>(); *o += nv * 4; v }; let ao = g(&mut o); let col = g(&mut o);
            let idx = b[o..o + ni * 4].chunks(4).map(|c| u32::from_le_bytes(c.try_into().unwrap())).collect(); o += ni * 4; parts.push(Part { name: q[1].into(), pos, nk, uv, ao, col, idx }); }
        let mut m = CarMesh { parts, wheels, r, layers }; m.panes(); m
    }
    /// give each pane of glass its own number so it can break by itself: 0 front 1 rear 2 left 3 right, doors 4..7
    fn panes(&mut self) { for p in &mut self.parts { let door = ["door_FL", "door_FR", "door_RL", "door_RR"].iter().position(|d| *d == p.name); for i in 0..p.pos.len() { if p.nk[i][3] != 6 { p.ao[i][2] = 255; continue; } let (z, n) = (p.pos[i][2], p.nk[i]); p.ao[i][2] = if let Some(d) = door { 4 + d as u8 } else if (n[0] as f32).abs() > 80.0 { if p.pos[i][0] < 0.0 { 2 } else { 3 } } else if z < 0.35 { 0 } else { 1 }; }
        for t in p.idx.chunks(3) { let q = t.iter().map(|&i| p.ao[i as usize][2]).min().unwrap(); if q != 255 { for &i in t { if p.nk[i as usize][3] == 6 { p.ao[i as usize][2] = q; } } } } } }
    pub fn bounds(p: &Part) -> (Vec3A, Vec3A) { let mut a = Vec3A::splat(1e9); let mut b = -a; for q in &p.pos { let v = Vec3A::from(*q); a = a.min(v); b = b.max(v); } (a, b) }
}
pub struct HullPt { pub part: u8, pub kind: u8, pub pane: u8, pub p: Vec3A, pub n: Vec3A }
/// Look at the car from six sides on a fine grid; what you can see from outside is what can be hit.
pub fn hull(m: &CarMesh, step: f32) -> Vec<HullPt> {
    let mut out = vec![]; let mut seen = std::collections::HashSet::new();
    let (mut lo, mut hi) = (Vec3A::splat(1e9), Vec3A::splat(-1e9)); for p in m.parts.iter().filter(|p| p.name != "wheel") { let (a, b) = CarMesh::bounds(p); lo = lo.min(a); hi = hi.max(b); }
    for ax in 0..3 { let (u, v) = ((ax + 1) % 3, (ax + 2) % 3); let (nu, nv) = (((hi[u] - lo[u]) / step) as usize + 1, ((hi[v] - lo[v]) / step) as usize + 1);
        let mut far = vec![(-1e9f32, 0u8, 0u8, 0u8); nu * nv]; let mut near = vec![(1e9f32, 0u8, 0u8, 0u8); nu * nv];
        for (pi, p) in m.parts.iter().enumerate() { if p.name == "wheel" { continue; } for t in p.idx.chunks(3) { let q = [p.pos[t[0] as usize], p.pos[t[1] as usize], p.pos[t[2] as usize]]; let k = p.nk[t[0] as usize][3] as u8; let pn = p.ao[t[0] as usize][2];
            let g = |i: usize| ((q[i][u] - lo[u]) / step, (q[i][v] - lo[v]) / step); let (a, b, c) = (g(0), g(1), g(2)); let den = (b.0 - a.0) * (c.1 - a.1) - (c.0 - a.0) * (b.1 - a.1); if den.abs() < 1e-7 { continue; }
            let r = |x: f32, y: f32, z: f32, m: usize| ((x.min(y).min(z).ceil().max(0.0)) as usize, (x.max(y).max(z).floor() as i64).clamp(-1, m as i64 - 1)); let (i0, i1) = r(a.0, b.0, c.0, nu); let (j0, j1) = r(a.1, b.1, c.1, nv);
            for j in j0 as i64..=j1 { for i in i0 as i64..=i1 { let (x, y) = (i as f32, j as f32); let w1 = ((x - a.0) * (c.1 - a.1) - (c.0 - a.0) * (y - a.1)) / den; let w2 = ((b.0 - a.0) * (y - a.1) - (x - a.0) * (b.1 - a.1)) / den; if w1 < -1e-4 || w2 < -1e-4 || w1 + w2 > 1.0001 { continue; }
                let d = q[0][ax] * (1.0 - w1 - w2) + q[1][ax] * w1 + q[2][ax] * w2; let o = j as usize * nu + i as usize; if d > far[o].0 { far[o] = (d, pi as u8, k, pn); } if d < near[o].0 { near[o] = (d, pi as u8, k, pn); } } } } }
        for (s, g) in [(1.0f32, &far), (-1.0, &near)] { for j in 0..nv { for i in 0..nu { let e = g[j * nu + i]; if e.0.abs() > 1e8 { continue; } let mut p = vec3a(0.0, 0.0, 0.0); p[ax] = e.0; p[u] = lo[u] + i as f32 * step; p[v] = lo[v] + j as f32 * step; let mut n = Vec3A::ZERO; n[ax] = s;
            let key = ((p.x / step * 1.15).round() as i32, (p.y / step * 1.15).round() as i32, (p.z / step * 1.15).round() as i32); if seen.insert(key) { out.push(HullPt { part: e.1, kind: e.2, pane: e.3, p, n }); } } } } }
    out
}
