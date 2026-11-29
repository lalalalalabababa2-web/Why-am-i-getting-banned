//! The course: a closed Catmull-Rom loop through hand-placed points, resampled
//! to even spacing. Walls sit at a fixed offset from the centreline, so wall
//! collision is a 1-D check on the car's lateral offset.

use bevy::math::Vec2;

/// Spacing between centreline samples, metres.
pub const SAMPLE_SPACING: f32 = 2.0;

/// The layout: a counter-clockwise loop with a long start straight, a tight
/// hairpin, an S-section and two long sweepers.
const CONTROL_POINTS: [(f32, f32); 21] = [
    (0.0, 0.0),
    (90.0, 0.0),
    (150.0, 10.0),
    (185.0, 45.0),
    (180.0, 95.0),
    (140.0, 115.0),
    (100.0, 100.0),
    (75.0, 130.0),
    (95.0, 175.0),
    (150.0, 185.0),
    (205.0, 170.0),
    (245.0, 200.0),
    (240.0, 255.0),
    (190.0, 280.0),
    (110.0, 275.0),
    (40.0, 250.0),
    (-10.0, 200.0),
    (0.0, 150.0),
    (-35.0, 110.0),
    (-60.0, 60.0),
    (-45.0, 15.0),
];

#[derive(Clone, Debug)]
pub struct ClipZone {
    /// Sample index of the apex.
    pub idx: usize,
    /// Where the marker post stands, just off the inner edge.
    pub pos: Vec2,
}

#[derive(Clone, Debug)]
pub struct Track {
    pub center: Vec<Vec2>,
    pub tangent: Vec<Vec2>,
    /// Unit vector to the left of the direction of travel.
    pub normal: Vec<Vec2>,
    /// Signed curvature (1/m), positive for left-handers.
    pub curvature: Vec<f32>,
    pub length: f32,
    pub half_width: f32,
    pub runoff: f32,
    pub clips: Vec<ClipZone>,
}

#[derive(Clone, Copy, Debug)]
pub struct Projection {
    /// Index of the segment start.
    pub idx: usize,
    /// Position along that segment, 0..1.
    pub t: f32,
    /// Signed distance from the centreline, positive to the left.
    pub lateral: f32,
}

impl Track {
    pub fn new() -> Self {
        let points: Vec<Vec2> = CONTROL_POINTS.iter().map(|&(x, y)| Vec2::new(x, y)).collect();
        let center = resample(&catmull_rom_loop(&points, 48), SAMPLE_SPACING);
        let n = center.len();

        let tangent: Vec<Vec2> = (0..n)
            .map(|i| (center[(i + 1) % n] - center[(i + n - 1) % n]).normalize())
            .collect();
        let normal: Vec<Vec2> = tangent.iter().map(|t| Vec2::new(-t.y, t.x)).collect();

        // Curvature from the turn between neighbouring tangents, then smoothed.
        let raw: Vec<f32> = (0..n)
            .map(|i| {
                let a = tangent[(i + n - 1) % n];
                let b = tangent[(i + 1) % n];
                a.perp_dot(b).atan2(a.dot(b)) / (2.0 * SAMPLE_SPACING)
            })
            .collect();
        let curvature: Vec<f32> = (0..n)
            .map(|i| {
                let k = 4;
                (0..=2 * k).map(|j| raw[(i + n + j - k) % n]).sum::<f32>() / (2 * k + 1) as f32
            })
            .collect();

        let mut track = Self {
            length: n as f32 * SAMPLE_SPACING,
            center,
            tangent,
            normal,
            curvature,
            half_width: 8.0,
            runoff: 5.0,
            clips: Vec::new(),
        };
        track.clips = track.find_clip_zones();
        track
    }

    pub fn len(&self) -> usize {
        self.center.len()
    }

    /// Lateral distance from the centreline to the face of each wall.
    pub fn wall_offset(&self) -> f32 {
        self.half_width + self.runoff
    }

    pub fn wrap(&self, i: isize) -> usize {
        i.rem_euclid(self.len() as isize) as usize
    }

    /// Project onto the centreline, searching `window` samples either side of `hint`.
    pub fn project(&self, p: Vec2, hint: usize, window: usize) -> Projection {
        let mut best = (f32::MAX, Projection { idx: hint, t: 0.0, lateral: 0.0 });
        for k in -(window as isize)..=(window as isize) {
            let i = self.wrap(hint as isize + k);
            let a = self.center[i];
            let b = self.center[(i + 1) % self.len()];
            let ab = b - a;
            let t = ((p - a).dot(ab) / ab.length_squared()).clamp(0.0, 1.0);
            let q = a + ab * t;
            let d = p.distance_squared(q);
            if d < best.0 {
                let n = self.normal[i].lerp(self.normal[(i + 1) % self.len()], t).normalize();
                best = (d, Projection { idx: i, t, lateral: (p - q).dot(n) });
            }
        }
        best.1
    }

    /// Project with no hint (after a reset or teleport).
    pub fn project_global(&self, p: Vec2) -> Projection {
        let nearest = (0..self.len())
            .min_by(|&a, &b| p.distance_squared(self.center[a]).total_cmp(&p.distance_squared(self.center[b])))
            .unwrap_or(0);
        self.project(p, nearest, 3)
    }

    /// Heading (radians) of the centreline at a sample.
    pub fn heading(&self, i: usize) -> f32 {
        let t = self.tangent[i % self.len()];
        t.y.atan2(t.x)
    }

    /// Clip zones at the apex of each tight corner, on the inside.
    fn find_clip_zones(&self) -> Vec<ClipZone> {
        let n = self.len();
        let min_gap = (60.0 / SAMPLE_SPACING) as usize;
        let mut picks: Vec<usize> = (0..n)
            .filter(|&i| {
                let k = self.curvature[i].abs();
                k > 1.0 / 55.0 && (1..=6).all(|d| k >= self.curvature[(i + d) % n].abs() && k >= self.curvature[(i + n - d) % n].abs())
            })
            .collect();
        picks.sort_by(|&a, &b| self.curvature[b].abs().total_cmp(&self.curvature[a].abs()));
        let mut chosen: Vec<usize> = Vec::new();
        for i in picks {
            let far = chosen.iter().all(|&c| {
                let d = (i as isize - c as isize).unsigned_abs();
                d.min(n - d) >= min_gap
            });
            if far && chosen.len() < 7 {
                chosen.push(i);
            }
        }
        chosen.sort_unstable();
        chosen
            .into_iter()
            .map(|idx| {
                let side = self.curvature[idx].signum();
                ClipZone { idx, pos: self.center[idx] + self.normal[idx] * side * (self.half_width + 1.2) }
            })
            .collect()
    }
}

impl Default for Track {
    fn default() -> Self {
        Self::new()
    }
}

/// Uniform Catmull-Rom through a closed list of points.
fn catmull_rom_loop(points: &[Vec2], steps: usize) -> Vec<Vec2> {
    let n = points.len();
    let mut out = Vec::with_capacity(n * steps);
    for i in 0..n {
        let p0 = points[(i + n - 1) % n];
        let p1 = points[i];
        let p2 = points[(i + 1) % n];
        let p3 = points[(i + 2) % n];
        for s in 0..steps {
            let t = s as f32 / steps as f32;
            let t2 = t * t;
            let t3 = t2 * t;
            out.push(
                0.5 * ((2.0 * p1)
                    + (p2 - p0) * t
                    + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2
                    + (3.0 * p1 - p0 - 3.0 * p2 + p3) * t3),
            );
        }
    }
    out
}

/// Resample a closed polyline at an even arc-length spacing.
fn resample(dense: &[Vec2], spacing: f32) -> Vec<Vec2> {
    let n = dense.len();
    let total: f32 = (0..n).map(|i| dense[i].distance(dense[(i + 1) % n])).sum();
    let count = (total / spacing).round() as usize;
    let step = total / count as f32;
    let mut out = Vec::with_capacity(count);
    let mut seg = 0;
    let mut seg_start = 0.0;
    for k in 0..count {
        let target = k as f32 * step;
        loop {
            let len = dense[seg].distance(dense[(seg + 1) % n]);
            if seg_start + len >= target || seg + 1 >= n {
                let t = if len > 0.0 { (target - seg_start) / len } else { 0.0 };
                out.push(dense[seg].lerp(dense[(seg + 1) % n], t.clamp(0.0, 1.0)));
                break;
            }
            seg_start += len;
            seg += 1;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn loop_never_overlaps_itself() {
        let t = Track::new();
        let n = t.len();
        let clearance = 2.0 * t.wall_offset() + 6.0;
        let skip = (70.0 / SAMPLE_SPACING) as usize;
        for i in 0..n {
            for j in (i + skip)..n {
                if n - (j - i) < skip {
                    continue;
                }
                let d = t.center[i].distance(t.center[j]);
                assert!(d > clearance, "samples {i} and {j} are only {d:.1} m apart");
            }
        }
    }

    #[test]
    fn walls_do_not_fold_in_corners() {
        // A wall folds when a corner's radius is tighter than the wall offset.
        let t = Track::new();
        let tightest = t.curvature.iter().fold(0.0f32, |m, k| m.max(k.abs()));
        assert!(1.0 / tightest > t.wall_offset() + 3.0, "tightest radius {:.1} m", 1.0 / tightest);
    }

    #[test]
    fn has_clip_zones_and_sane_length() {
        let t = Track::new();
        assert!(t.clips.len() >= 3, "only {} clip zones", t.clips.len());
        assert!(t.length > 900.0 && t.length < 2000.0, "length {}", t.length);
    }

    #[test]
    fn projection_finds_lateral_offset() {
        let t = Track::new();
        let i = 50;
        let p = t.center[i] + t.normal[i] * 3.0;
        let pr = t.project(p, i, 5);
        assert!((pr.lateral - 3.0).abs() < 0.2, "lateral {}", pr.lateral);
        let g = t.project_global(p);
        assert!((g.idx as isize - i as isize).abs() <= 1);
    }
}
