//! Hash noise and a tiny random generator. Everything in a world comes from these and one seed.
pub fn hash(x: i32, y: i32, s: u32) -> f32 {
    let mut h = (x as u32).wrapping_mul(0x9E3779B1) ^ (y as u32).wrapping_mul(0x85EBCA77) ^ s.wrapping_mul(0xC2B2AE3D);
    h ^= h >> 15; h = h.wrapping_mul(0x2C1B3C6D); h ^= h >> 12; h = h.wrapping_mul(0x297A2D39); h ^= h >> 15;
    h as f32 * (1.0 / 4294967296.0)
}
/// value noise, 0..1, C2 smooth
pub fn noise(x: f32, y: f32, s: u32) -> f32 {
    let (fx, fy) = (x.floor(), y.floor()); let (ix, iy) = (fx as i32, fy as i32); let (u, v) = (x - fx, y - fy);
    let (u, v) = (u * u * u * (u * (u * 6.0 - 15.0) + 10.0), v * v * v * (v * (v * 6.0 - 15.0) + 10.0));
    let (a, b, c, d) = (hash(ix, iy, s), hash(ix + 1, iy, s), hash(ix, iy + 1, s), hash(ix + 1, iy + 1, s));
    a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v
}
/// signed fractal noise, about -1..1
pub fn fbm(mut x: f32, mut y: f32, oct: u32, s: u32) -> f32 {
    let (mut a, mut t, mut n) = (1.0, 0.0, 0.0);
    for i in 0..oct { t += a * (noise(x, y, s + i) * 2.0 - 1.0); n += a; a *= 0.5; let q = x * 1.6 + y * 1.2; y = y * 1.6 - x * 1.2; x = q; }
    t / n * 1.5
}
pub fn ridged(mut x: f32, mut y: f32, oct: u32, s: u32) -> f32 {
    let (mut a, mut t, mut n, mut w) = (1.0, 0.0, 0.0, 1.0f32);
    for i in 0..oct { let r = 1.0 - (noise(x, y, s + i) * 2.0 - 1.0).abs(); let r = r * r * w; t += a * r; n += a; w = (r * 1.6).clamp(0.0, 1.0); a *= 0.5; let q = x * 1.6 + y * 1.2; y = y * 1.6 - x * 1.2; x = q; }
    t / n
}
pub fn sstep(a: f32, b: f32, x: f32) -> f32 { let t = ((x - a) / (b - a)).clamp(0.0, 1.0); t * t * (3.0 - 2.0 * t) }
pub fn lerp(a: f32, b: f32, t: f32) -> f32 { a + (b - a) * t }
#[derive(Clone)]
pub struct Rng(pub u32);
impl Rng {
    pub fn f(&mut self) -> f32 { self.0 ^= self.0 << 13; self.0 ^= self.0 >> 17; self.0 ^= self.0 << 5; (self.0 >> 8) as f32 * (1.0 / 16777216.0) }
    /// -1..1
    pub fn s(&mut self) -> f32 { self.f() * 2.0 - 1.0 }
    pub fn r(&mut self, a: f32, b: f32) -> f32 { a + (b - a) * self.f() }
}
