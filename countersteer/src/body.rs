//! The car's sheet metal as lofted meshes that can be dented.
//!
//! The body is a stack of rounded cross-sections (superellipses) along the
//! car's length, with a sloped hood, wheel arches cut into the sills, a
//! greenhouse that narrows toward the roof and a rounded nose and tail in plan
//! view. Dents move vertices near an impact point inward, with per-vertex
//! noise so metal crumples instead of denting like clay.
//!
//! Mesh space is Bevy car-local: +X forward, +Y up, +Z to the car's right.

use bevy::asset::RenderAssetUsages;
use bevy::math::Vec3;
use bevy::prelude::Mesh;
use bevy::render::mesh::{Indices, PrimitiveTopology};

pub const HALF_LENGTH: f32 = 2.22;
/// Front and rear axle positions (match `CarParams::default`).
const AXLE_FRONT: f32 = 1.248;
const AXLE_REAR: f32 = -1.352;
const ARCH_RADIUS: f32 = 0.44;
const WHEEL_CENTER_Y: f32 = 0.33;
/// The most a vertex can be pushed from where it started.
pub const MAX_DENT: f32 = 0.32;

#[derive(Clone, Copy, Debug)]
struct Section {
    x: f32,
    half_width: f32,
    bottom: f32,
    top: f32,
    /// Width at the top relative to the middle (tumblehome).
    top_scale: f32,
}

/// Piecewise-linear lookup.
fn curve(points: &[(f32, f32)], x: f32) -> f32 {
    if x <= points[0].0 {
        return points[0].1;
    }
    for w in points.windows(2) {
        let ((x0, y0), (x1, y1)) = (w[0], w[1]);
        if x <= x1 {
            return y0 + (y1 - y0) * (x - x0) / (x1 - x0);
        }
    }
    points[points.len() - 1].1
}

/// Rounded ends in plan view.
fn plan(x: f32, half: f32) -> f32 {
    let u = (x / half).abs().min(1.0);
    (1.0 - u.powf(7.0)).max(0.0).powf(1.0 / 7.0)
}

fn body_section(x: f32) -> Section {
    let top = curve(
        &[(-2.22, 0.72), (-2.08, 0.86), (-1.45, 0.94), (0.85, 0.93), (1.35, 0.87), (2.0, 0.75), (2.22, 0.6)],
        x,
    );
    let mut bottom = curve(&[(-2.22, 0.36), (-1.9, 0.27), (1.85, 0.25), (2.22, 0.32)], x);
    for axle in [AXLE_FRONT, AXLE_REAR] {
        let dx = x - axle;
        if dx.abs() < ARCH_RADIUS {
            let arch = WHEEL_CENTER_Y + (ARCH_RADIUS * ARCH_RADIUS - dx * dx).sqrt();
            bottom = bottom.max(arch);
        }
    }
    bottom = bottom.min(top - 0.13);
    Section { x, half_width: 0.94 * plan(x, HALF_LENGTH).max(0.03), bottom, top, top_scale: 0.88 }
}

fn cabin_section(x: f32) -> Section {
    let base = body_section(x).top - 0.03;
    let roof = curve(&[(-1.35, base + 0.03), (-0.6, 1.34), (0.2, 1.33), (0.9, base)], x);
    let u = ((x + 0.225) / 1.125).clamp(-1.0, 1.0);
    let half_width = 0.84 * (1.0 - u.abs().powf(6.0)).max(0.0).powf(1.0 / 6.0).max(0.25);
    Section { x, half_width, bottom: base - (roof - base).max(0.05), top: roof.max(base + 0.05), top_scale: 0.8 }
}

/// Point on a superellipse ring: angle `t` from the bottom, going round
/// through the right side (+Z), top and left.
fn ring_point(s: &Section, t: f32, n: f32) -> Vec3 {
    let (sn, cs) = t.sin_cos();
    let cx = cs.signum() * cs.abs().powf(2.0 / n);
    let cy = sn.signum() * sn.abs().powf(2.0 / n);
    let mid = (s.top + s.bottom) * 0.5;
    let half_h = (s.top - s.bottom) * 0.5;
    let width = s.half_width * if cy > 0.0 { 1.0 + (s.top_scale - 1.0) * cy } else { 1.0 };
    Vec3::new(s.x, mid + half_h * cy, width * cx)
}

/// Loft rings between stations. `arc` is the angle range around the ring;
/// a full ring gets end caps.
fn loft(sections: &[Section], ring: usize, n: f32, arc: (f32, f32), full: bool) -> Mesh {
    let mut pos: Vec<[f32; 3]> = Vec::new();
    let mut idx: Vec<u32> = Vec::new();
    let cols = if full { ring } else { ring + 1 };
    for s in sections {
        for j in 0..cols {
            let t = arc.0 + (arc.1 - arc.0) * j as f32 / ring as f32;
            pos.push(ring_point(s, t, n).to_array());
        }
    }
    for i in 0..sections.len() as u32 - 1 {
        for j in 0..ring as u32 {
            let j1 = if full { (j + 1) % ring as u32 } else { j + 1 };
            let a = i * cols as u32 + j;
            let b = i * cols as u32 + j1;
            let c = (i + 1) * cols as u32 + j;
            let d = (i + 1) * cols as u32 + j1;
            idx.extend([a, c, b, b, c, d]);
        }
    }
    if full {
        // Caps: fans with their own vertices so the ends keep a crisp edge.
        for (end, front) in [(0usize, false), (sections.len() - 1, true)] {
            let s = &sections[end];
            let base = pos.len() as u32;
            pos.push([s.x, (s.top + s.bottom) * 0.5, 0.0]);
            for j in 0..ring {
                let t = arc.0 + (arc.1 - arc.0) * j as f32 / ring as f32;
                pos.push(ring_point(s, t, n).to_array());
            }
            for j in 0..ring as u32 {
                let (p, q) = (base + 1 + j, base + 1 + (j + 1) % ring as u32);
                if front { idx.extend([base, q, p]) } else { idx.extend([base, p, q]) }
            }
        }
    }
    let mut mesh = Mesh::new(PrimitiveTopology::TriangleList, RenderAssetUsages::default())
        .with_inserted_attribute(Mesh::ATTRIBUTE_POSITION, pos)
        .with_inserted_indices(Indices::U32(idx));
    mesh.compute_smooth_normals();
    mesh
}

fn stations(from: f32, to: f32, count: usize, f: impl Fn(f32) -> Section) -> Vec<Section> {
    (0..count).map(|i| f(from + (to - from) * i as f32 / (count - 1) as f32)).collect()
}

/// Lower body: nose, hood, sills, arches, trunk, tail.
pub fn body_mesh() -> Mesh {
    let tau = std::f32::consts::TAU;
    let half_pi = std::f32::consts::FRAC_PI_2;
    loft(&stations(-HALF_LENGTH, HALF_LENGTH, 56, body_section), 32, 3.4, (-half_pi, -half_pi + tau), true)
}

/// Greenhouse (glass).
pub fn cabin_mesh() -> Mesh {
    loft(&stations(-1.35, 0.9, 26, cabin_section), 22, 2.6, (0.0, std::f32::consts::PI), false)
}

/// Painted roof skin over the top of the greenhouse, leaving the windows dark.
pub fn roof_mesh() -> Mesh {
    let pi = std::f32::consts::PI;
    let lifted = |x: f32| {
        let mut s = cabin_section(x);
        s.top += 0.012;
        s.half_width += 0.012;
        s
    };
    loft(&stations(-0.62, 0.22, 10, lifted), 14, 2.6, (pi * 0.3, pi * 0.7), false)
}

/// Positions of a mesh, for keeping an undented copy.
pub fn positions(mesh: &Mesh) -> Vec<[f32; 3]> {
    match mesh.attribute(Mesh::ATTRIBUTE_POSITION) {
        Some(bevy::render::mesh::VertexAttributeValues::Float32x3(v)) => v.clone(),
        _ => Vec::new(),
    }
}

/// Cheap stable per-vertex noise from its rest position, 0..1.
fn crumple(p: [f32; 3]) -> f32 {
    let h = (p[0] * 127.1 + p[1] * 311.7 + p[2] * 74.7).sin() * 43_758.547;
    h - h.floor()
}

/// Push vertices near `point` along `dir` (unit, into the car). Returns how
/// many vertices moved.
pub fn dent(rest: &[[f32; 3]], current: &mut [[f32; 3]], point: Vec3, dir: Vec3, depth: f32, radius: f32) -> usize {
    let mut moved = 0;
    for (r, c) in rest.iter().zip(current.iter_mut()) {
        let rv = Vec3::from_array(*r);
        let d = rv.distance(point);
        if d >= radius {
            continue;
        }
        let f = (1.0 - d / radius).powi(2);
        let mut cv = Vec3::from_array(*c) + dir * depth * f * (0.65 + 0.7 * crumple(*r));
        let off = cv - rv;
        if off.length() > MAX_DENT {
            cv = rv + off.normalize() * MAX_DENT;
        }
        *c = cv.to_array();
        moved += 1;
    }
    moved
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn body_is_closed_and_car_sized() {
        let m = body_mesh();
        let p = positions(&m);
        let (lo, hi) = p.iter().fold((Vec3::MAX, Vec3::MIN), |(lo, hi), v| {
            let v = Vec3::from_array(*v);
            (lo.min(v), hi.max(v))
        });
        assert!((hi.x - lo.x - 4.44).abs() < 0.05, "length {}", hi.x - lo.x);
        assert!((hi.z - lo.z) > 1.8 && (hi.z - lo.z) < 1.95, "width {}", hi.z - lo.z);
        assert!(lo.y > 0.2 && hi.y < 1.0, "height range {}..{}", lo.y, hi.y);
    }

    #[test]
    fn normals_point_out() {
        // Average vertex normal on the right flank should point to +Z.
        let m = body_mesh();
        let p = positions(&m);
        let Some(bevy::render::mesh::VertexAttributeValues::Float32x3(n)) = m.attribute(Mesh::ATTRIBUTE_NORMAL) else {
            panic!("no normals")
        };
        let right: Vec<_> = p.iter().zip(n).filter(|(v, _)| v[2] > 0.85 && v[0].abs() < 0.5).map(|(_, n)| n[2]).collect();
        assert!(!right.is_empty());
        let avg = right.iter().sum::<f32>() / right.len() as f32;
        assert!(avg > 0.5, "right flank normals average z {avg}");
        let roof = cabin_mesh();
        let rp = positions(&roof);
        let Some(bevy::render::mesh::VertexAttributeValues::Float32x3(rn)) = roof.attribute(Mesh::ATTRIBUTE_NORMAL) else {
            panic!()
        };
        let top: Vec<_> = rp.iter().zip(rn).filter(|(v, _)| v[1] > 1.3).map(|(_, n)| n[1]).collect();
        assert!(top.iter().sum::<f32>() / top.len() as f32 > 0.5, "cabin roof normals not up");
    }

    #[test]
    fn dents_are_local_and_bounded() {
        let m = body_mesh();
        let rest = positions(&m);
        let mut cur = rest.clone();
        let hit = Vec3::new(2.1, 0.55, 0.3);
        let moved = dent(&rest, &mut cur, hit, Vec3::NEG_X, 0.25, 0.6);
        assert!(moved > 10);
        for _ in 0..20 {
            dent(&rest, &mut cur, hit, Vec3::NEG_X, 0.25, 0.6);
        }
        let mut far_moved = false;
        for (r, c) in rest.iter().zip(&cur) {
            let d = Vec3::from_array(*r).distance(Vec3::from_array(*c));
            assert!(d <= MAX_DENT + 1e-4, "vertex moved {d}");
            if Vec3::from_array(*r).distance(hit) > 0.7 && d > 0.0 {
                far_moved = true;
            }
        }
        assert!(!far_moved, "dent spread past its radius");
    }
}
