//! A simple driver for the demo mode and the lap tests: pure pursuit on the
//! centreline, a speed plan from upcoming curvature, and (in drift style) a
//! handbrake flick into tight corners with throttle to hold the slide.

use crate::physics::{CarInput, CarParams, CarState, GRAVITY};
use crate::track::{SAMPLE_SPACING, Track};

#[derive(Clone, Debug)]
pub struct Autopilot {
    pub idx: usize,
    pub drift_style: bool,
    flick_left: f32,
    flick_cooldown: f32,
}

impl Autopilot {
    pub fn new(idx: usize, drift_style: bool) -> Self {
        Self { idx, drift_style, flick_left: 0.0, flick_cooldown: 0.0 }
    }

    pub fn drive(&mut self, track: &Track, s: &CarState, p: &CarParams, dt: f32) -> CarInput {
        let proj = track.project(s.pos, self.idx, 12);
        self.idx = proj.idx;
        let speed = s.speed();

        // Steering: aim the direction of travel at a point ahead on the line.
        let look = 9.0 + speed * 0.5;
        let ahead = track.wrap(self.idx as isize + (look / SAMPLE_SPACING) as isize);
        let target = track.center[ahead] + track.normal[ahead] * (-proj.lateral * 0.15);
        let to_target = target - s.pos;
        let travel = if speed > 4.0 { s.vel.y.atan2(s.vel.x) } else { s.yaw };
        let err = crate::physics::wrap_angle(to_target.y.atan2(to_target.x) - travel);
        let pursuit = (2.0 * err.sin() * p.wheelbase / to_target.length().max(1.0)).atan();
        let beta = crate::physics::wrap_angle(travel - s.yaw);
        let steer_angle = pursuit + beta * (1.0 - 0.9 * p.drift_assist);
        let steer = (steer_angle / p.steer_lock).clamp(-1.0, 1.0);

        // Speed: slow enough for the tightest bend in the next stretch.
        let horizon = ((25.0 + speed * 1.8) / SAMPLE_SPACING) as isize;
        let k_max = (0..horizon)
            .map(|d| track.curvature[track.wrap(self.idx as isize + d)].abs())
            .fold(0.0f32, f32::max);
        let grip = 0.74 * GRAVITY * p.front_grip.min(p.rear_grip);
        let mut v_target = (grip / k_max.max(1e-4)).sqrt().clamp(11.0, 52.0);
        if self.drift_style {
            v_target = (v_target * 1.08).max(14.0);
        }
        let mut throttle = ((v_target - speed) * 0.35).clamp(0.0, 1.0);
        let brake = ((speed - v_target - 1.5) * 0.25).clamp(0.0, 1.0);

        // Drift style: flick into tight corners, then hold the slide on throttle.
        let mut handbrake = 0.0;
        self.flick_cooldown = (self.flick_cooldown - dt).max(0.0);
        if self.drift_style {
            let soon = track.curvature[track.wrap(self.idx as isize + (12.0 / SAMPLE_SPACING) as isize)];
            let sliding = s.slip_angle_deg().abs() > 12.0;
            if self.flick_left <= 0.0 && self.flick_cooldown <= 0.0 && !sliding && soon.abs() > 1.0 / 45.0 && speed > 14.0 {
                self.flick_left = 0.28;
                self.flick_cooldown = 2.5;
            }
            if self.flick_left > 0.0 {
                self.flick_left -= dt;
                handbrake = 1.0;
                throttle = 0.0;
            } else if sliding {
                throttle = throttle.max(0.55);
            }
        }
        CarInput { throttle, brake, steer, handbrake, shift: 0 }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::physics::CarState;

    const DT: f32 = 1.0 / 120.0;

    /// Drive until a full lap is done. Returns (seconds, wall hits, max |lateral|, max slip).
    fn lap(drift: bool) -> (f32, u32, f32, f32) {
        let track = Track::new();
        let p = CarParams::default();
        let start = track.len() - 10;
        let mut s = CarState::new(track.center[start], track.heading(start));
        let mut ap = Autopilot::new(start, drift);
        let mut last = start;
        let (mut t, mut hits, mut worst, mut max_slip) = (0.0, 0, 0.0f32, 0.0f32);
        let mut crossed = 0;
        while t < 240.0 {
            let input = ap.drive(&track, &s, &p, DT);
            s.step(&p, &input, DT);
            let pr = track.project(s.pos, last, 12);
            if pr.lateral.abs() > track.wall_offset() - 1.0 {
                hits += 1;
                // Same response as the game: push back inside the wall.
                let n = track.normal[pr.idx] * pr.lateral.signum();
                s.pos -= n * (pr.lateral.abs() - (track.wall_offset() - 1.0));
                let vn = s.vel.dot(n);
                if vn > 0.0 {
                    s.vel -= n * vn * 1.25;
                }
            }
            worst = worst.max(pr.lateral.abs());
            max_slip = max_slip.max(s.slip_angle_deg().abs());
            if last > track.len() - 30 && pr.idx < 30 {
                crossed += 1;
                if crossed == 2 {
                    break;
                }
            }
            last = pr.idx;
            t += DT;
        }
        assert_eq!(crossed, 2, "never finished the lap (stuck at sample {last})");
        (t, hits, worst, max_slip)
    }

    #[test]
    fn grip_lap_is_clean() {
        let (t, hits, worst, _) = lap(false);
        println!("grip lap: {t:.1} s, {hits} wall frames, widest {worst:.1} m");
        assert!(hits == 0, "{hits} frames on the wall");
        assert!(t < 120.0, "lap took {t:.1} s");
    }

    #[test]
    fn drift_lap_finishes_and_slides() {
        let (t, hits, worst, slip) = lap(true);
        println!("drift lap: {t:.1} s, {hits} wall frames, widest {worst:.1} m, max slip {slip:.0} deg");
        assert!(slip > 20.0, "never really slid ({slip:.0} deg)");
        assert!(t < 150.0, "lap took {t:.1} s");
    }
}
