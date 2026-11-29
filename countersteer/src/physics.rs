//! Vehicle simulation: a rear-wheel-drive car on four independently loaded
//! tires.
//!
//! - Chassis: planar rigid body (x, y, yaw). Weight moves between the wheels
//!   with acceleration (longitudinal and lateral load transfer, filtered to
//!   stand in for suspension lag), plus aero downforce.
//! - Tires: a normalised-slip Pacejka curve with combined slip, so a tire
//!   that is spinning or locked has less side grip, and grip that settles to
//!   ~75% of peak in a full slide.
//! - Wheels: each has its own spin speed. Drive and brake torque fight the
//!   tire force, so wheelspin and lock-ups emerge instead of being scripted.
//!   The tire term is integrated implicitly so the stiff low-speed case stays
//!   stable.
//! - Drivetrain: engine with inertia, a clutch that can slip (launches, clutch
//!   kicks after the handbrake), six-speed box (auto or manual), limited-slip
//!   differential.
//!
//! Planar frame: X/Y on the ground, yaw counter-clockwise, car-local x forward
//! and y left. Positive steer turns left. Wheel order: FL, FR, RL, RR.

use bevy::math::Vec2;
use std::f32::consts::{PI, TAU};

pub const GRAVITY: f32 = 9.81;
pub const GEARS: [f32; 6] = [3.4, 2.25, 1.65, 1.27, 1.02, 0.84];
pub const REVERSE_RATIO: f32 = 3.3;
pub const FINAL_DRIVE: f32 = 3.9;
pub const IDLE_RPM: f32 = 900.0;
pub const REDLINE_RPM: f32 = 7800.0;
pub const SUBSTEPS: usize = 4;

const RPM_PER_RADS: f32 = 60.0 / TAU;
const ENGINE_INERTIA: f32 = 0.22;
const WHEEL_INERTIA: f32 = 1.3;
const CLUTCH_CAPACITY: f32 = 800.0;
const DRIVETRAIN_EFFICIENCY: f32 = 0.88;
const SPRING_RATE: f32 = 38_000.0;
const NOMINAL_LOAD: f32 = 3100.0;
/// Slip is measured against at least this speed, so standstill stays calm.
const SLIP_FLOOR: f32 = 1.5;
/// How fast the load transfer follows acceleration (stands in for suspension).
const LOAD_LAG: f32 = 0.06;

/// One tire's curve. Slips are normalised by their peak values, so the
/// combined slip vector has its peak grip at length 1.
#[derive(Clone, Copy, Debug)]
pub struct TireSpec {
    pub kappa_peak: f32,
    /// tan of the peak slip angle.
    pub alpha_peak: f32,
    /// Pacejka C for pure cornering and pure traction (sets the fall-off).
    pub c_lat: f32,
    pub c_long: f32,
    pub load_sensitivity: f32,
}

pub const FRONT_TIRE: TireSpec = TireSpec { kappa_peak: 0.11, alpha_peak: 0.1317, c_lat: 1.45, c_long: 1.45, load_sensitivity: 0.09 };
pub const REAR_TIRE: TireSpec = TireSpec { kappa_peak: 0.11, alpha_peak: 0.1495, c_lat: 1.42, c_long: 1.45, load_sensitivity: 0.09 };

/// Everything the tuning panel can touch, plus fixed chassis numbers.
#[derive(Clone, Copy, Debug)]
pub struct CarParams {
    pub mass: f32,
    pub inertia: f32,
    pub wheelbase: f32,
    /// Fraction of static weight on the front axle.
    pub weight_front: f32,
    pub cg_height: f32,
    pub track_width: f32,
    pub wheel_radius: f32,
    pub front_grip: f32,
    pub rear_grip: f32,
    /// Full steering lock at the road wheels, radians.
    pub steer_lock: f32,
    /// How fast the front wheels turn, rad/s.
    pub steer_speed: f32,
    /// Multiplier on the engine's torque curve.
    pub power: f32,
    /// 0 = raw, 1 = strong countersteer help and spin damping.
    pub drift_assist: f32,
    /// 0..1 handbrake strength.
    pub handbrake: f32,
    /// Total brake torque at full pedal, N·m (split 64/36 front/rear).
    pub brake_torque: f32,
    /// 0.5·ρ·Cd·A.
    pub drag: f32,
    /// 0.5·ρ·Cl·A.
    pub downforce: f32,
    pub rolling: f32,
    /// 0 = open differential, 1 = welded.
    pub diff_lock: f32,
    /// Share of the roll stiffness at the front: more = more understeer.
    pub roll_front: f32,
    pub abs: bool,
    /// Straight-line traction control: trims wheelspin only while the car is
    /// pointing where it's going, so it never fights a drift.
    pub tcs: bool,
    pub auto_gearbox: bool,
}

impl Default for CarParams {
    fn default() -> Self {
        Self {
            mass: 1280.0,
            inertia: 2000.0,
            wheelbase: 2.6,
            weight_front: 0.52,
            cg_height: 0.48,
            track_width: 1.6,
            wheel_radius: 0.33,
            front_grip: 1.1,
            rear_grip: 1.0,
            steer_lock: 52f32.to_radians(),
            steer_speed: 5.0,
            power: 1.0,
            drift_assist: 0.45,
            handbrake: 0.8,
            brake_torque: 5600.0,
            drag: 0.42,
            downforce: 0.3,
            rolling: 0.012,
            diff_lock: 0.85,
            roll_front: 0.55,
            abs: true,
            tcs: true,
            auto_gearbox: true,
        }
    }
}

impl CarParams {
    pub fn cg_to_front(&self) -> f32 {
        self.wheelbase * (1.0 - self.weight_front)
    }
    pub fn cg_to_rear(&self) -> f32 {
        self.wheelbase * self.weight_front
    }
    /// Wheel mount points in the car frame (x forward, y left).
    pub fn wheel_mounts(&self) -> [Vec2; 4] {
        let (a, b, h) = (self.cg_to_front(), self.cg_to_rear(), self.track_width * 0.5);
        [Vec2::new(a, h), Vec2::new(a, -h), Vec2::new(-b, h), Vec2::new(-b, -h)]
    }
    fn static_loads(&self) -> [f32; 4] {
        let front = self.mass * GRAVITY * self.weight_front * 0.5;
        let rear = self.mass * GRAVITY * (1.0 - self.weight_front) * 0.5;
        [front, front, rear, rear]
    }
}

/// Driver controls after smoothing. Steer: +1 full left, -1 full right.
/// `shift` is +1/-1 for one manual gear change, consumed by the next step.
#[derive(Clone, Copy, Debug, Default)]
pub struct CarInput {
    pub throttle: f32,
    pub brake: f32,
    pub steer: f32,
    pub handbrake: f32,
    pub shift: i32,
}

/// What damage does to the way the car drives (set by the damage model).
#[derive(Clone, Copy, Debug, Default)]
pub struct Wear {
    /// Bent steering: a constant offset at the road wheels, radians.
    pub steer_offset: f32,
    /// 0..1 loss of engine torque.
    pub power_loss: f32,
    /// Per-wheel grip loss from bent suspension, 0..1.
    pub grip_loss: [f32; 4],
}

#[derive(Clone, Copy, Debug, Default)]
pub struct WheelState {
    /// Angular speed, rad/s (positive rolls forward).
    pub omega: f32,
    /// Rolled angle, for drawing.
    pub spin: f32,
    /// Road-wheel angle including Ackermann.
    pub steer: f32,
    pub load: f32,
    /// Suspension travel from static, metres (positive = compressed).
    pub compression: f32,
    /// Sliding speed of the contact patch, m/s.
    pub slip_speed: f32,
    pub kappa: f32,
    pub tan_alpha: f32,
}

#[derive(Clone, Copy, Debug)]
pub struct CarState {
    pub pos: Vec2,
    pub yaw: f32,
    pub vel: Vec2,
    pub yaw_rate: f32,
    /// Steering angle before Ackermann.
    pub steer: f32,
    pub wheels: [WheelState; 4],
    /// -1 reverse, 0 neutral, 1..=6.
    pub gear: i32,
    pub engine_omega: f32,
    pub clutch: f32,
    pub rpm: f32,
    /// Throttle actually reaching the engine (after limiter and shifts), 0..1.
    pub engine_load: f32,
    shift_timer: f32,
    limiter_timer: f32,
    /// Time spent stopped on the brake, before the automatic box picks reverse.
    reverse_hold: f32,
    /// Filtered body-frame accelerations, m/s².
    pub accel_long: f32,
    pub accel_lat: f32,
    /// 0..1 how hard each axle's tires are sliding (smoke, marks, audio).
    pub rear_slide: f32,
    pub front_slide: f32,
    pub wear: Wear,
}

impl CarState {
    pub fn new(pos: Vec2, yaw: f32) -> Self {
        Self {
            pos,
            yaw,
            vel: Vec2::ZERO,
            yaw_rate: 0.0,
            steer: 0.0,
            wheels: [WheelState::default(); 4],
            gear: 1,
            engine_omega: IDLE_RPM / RPM_PER_RADS,
            clutch: 0.0,
            rpm: IDLE_RPM,
            engine_load: 0.0,
            shift_timer: 0.0,
            limiter_timer: 0.0,
            reverse_hold: 0.0,
            accel_long: 0.0,
            accel_lat: 0.0,
            rear_slide: 0.0,
            front_slide: 0.0,
            wear: Wear::default(),
        }
    }

    pub fn forward(&self) -> Vec2 {
        Vec2::new(self.yaw.cos(), self.yaw.sin())
    }

    pub fn left(&self) -> Vec2 {
        Vec2::new(-self.yaw.sin(), self.yaw.cos())
    }

    /// (forward, leftward) velocity in the car's frame.
    pub fn local_velocity(&self) -> Vec2 {
        Vec2::new(self.vel.dot(self.forward()), self.vel.dot(self.left()))
    }

    pub fn speed(&self) -> f32 {
        self.vel.length()
    }

    /// Body slip angle in degrees: how far the travel direction is from the
    /// nose. Positive when the car is moving to the left of where it points.
    pub fn slip_angle_deg(&self) -> f32 {
        if self.speed() < 0.5 {
            return 0.0;
        }
        let v = self.local_velocity();
        v.y.atan2(v.x).to_degrees()
    }

    pub fn shifting(&self) -> bool {
        self.shift_timer > 0.0
    }

    /// World position of a point given in the car frame.
    pub fn to_world(self, local: Vec2) -> Vec2 {
        self.pos + self.forward() * local.x + self.left() * local.y
    }

    /// World positions of the rear contact patches (left, right).
    pub fn rear_wheels(&self, p: &CarParams) -> [Vec2; 2] {
        let m = p.wheel_mounts();
        [self.to_world(m[2]), self.to_world(m[3])]
    }

    fn gear_ratio(&self) -> f32 {
        match self.gear {
            g if g >= 1 => GEARS[(g - 1) as usize] * FINAL_DRIVE,
            -1 => -REVERSE_RATIO * FINAL_DRIVE,
            _ => 0.0,
        }
    }

    fn start_shift(&mut self, to: i32, time: f32) {
        if to != self.gear {
            self.gear = to;
            self.shift_timer = time;
            self.clutch = 0.0;
        }
    }

    /// Advance by `dt` seconds (internally sub-stepped).
    pub fn step(&mut self, p: &CarParams, input: &CarInput, dt: f32) {
        let speed = self.speed();
        let v = self.local_velocity();

        // --- Gearbox ---------------------------------------------------------
        self.shift_timer = (self.shift_timer - dt).max(0.0);
        let (throttle, brake) = if self.gear == -1 && p.auto_gearbox {
            // Automatic reverse: the brake pedal drives backwards.
            (input.brake, input.throttle)
        } else {
            (input.throttle, input.brake)
        };
        if p.auto_gearbox {
            // Judge gears by road speed, not forward speed: a car going sideways
            // in a drift is still fast, and a drifter holds the gear.
            let ground_rpm = |g: i32| speed / p.wheel_radius * GEARS[(g - 1) as usize] * FINAL_DRIVE * RPM_PER_RADS;
            let slip = if speed > 3.0 { v.y.atan2(v.x.abs()).abs().to_degrees() } else { 0.0 };
            let settled = slip < 12.0 && input.handbrake < 0.1;
            if self.gear >= 1 && !self.shifting() {
                if self.gear < 6 && ground_rpm(self.gear) > 7000.0 && throttle > 0.1 {
                    self.start_shift(self.gear + 1, 0.2);
                } else if self.gear > 1 && settled && ground_rpm(self.gear) < 3300.0 && ground_rpm(self.gear - 1) < 6600.0 {
                    self.start_shift(self.gear - 1, 0.15);
                }
            }
            if self.gear >= 1 && speed < 0.6 && input.brake > 0.3 && input.throttle < 0.05 {
                self.reverse_hold += dt;
                if self.reverse_hold > 0.35 {
                    self.start_shift(-1, 0.25);
                }
            } else {
                self.reverse_hold = 0.0;
            }
            if self.gear == -1 && input.throttle > 0.3 && v.x > -1.0 {
                self.start_shift(1, 0.25);
            }
        } else if input.shift != 0 && !self.shifting() {
            let to = (self.gear + input.shift.signum()).clamp(-1, 6);
            self.start_shift(to, 0.14);
        }

        // --- Steering --------------------------------------------------------
        let beta = if speed > 3.0 && v.x > 0.5 { v.y.atan2(v.x) } else { 0.0 };
        let sliding = ((beta.abs().to_degrees() - 6.0) / 14.0).clamp(0.0, 1.0);
        // Calmer lock at speed while gripping; a slide always gets full lock.
        let calm = 1.0 - 0.55 * (speed / 45.0).clamp(0.0, 1.0);
        let lock = p.steer_lock * (calm + (1.0 - calm) * sliding);
        let mut target = input.steer * lock + p.drift_assist * sliding * beta * 0.9;
        target = target.clamp(-p.steer_lock, p.steer_lock);
        let max_step = p.steer_speed * dt;
        self.steer += (target - self.steer).clamp(-max_step, max_step);
        let road = self.steer + self.wear.steer_offset;
        // Half Ackermann: the inside wheel turns a little more.
        let (l, half) = (p.wheelbase, p.track_width * 0.5);
        let t = road.tan();
        let inner = (l * t / (l - half * t.abs())).atan();
        let outer = (l * t / (l + half * t.abs())).atan();
        let (fl, fr) = if road >= 0.0 { (inner, outer) } else { (outer, inner) };
        self.wheels[0].steer = road + (fl - road) * 0.5;
        self.wheels[1].steer = road + (fr - road) * 0.5;
        self.wheels[2].steer = 0.0;
        self.wheels[3].steer = 0.0;

        let h = dt / SUBSTEPS as f32;
        let hb = input.handbrake.clamp(0.0, 1.0);
        for _ in 0..SUBSTEPS {
            self.substep(p, throttle.clamp(0.0, 1.0), brake.clamp(0.0, 1.0), hb, h);
        }
        self.yaw = wrap_angle(self.yaw);
        self.rpm = self.engine_omega * RPM_PER_RADS;

        // FX summaries.
        let slide = |w: &WheelState| if w.load > 150.0 { ((w.slip_speed - 2.5) / 6.0).clamp(0.0, 1.0) } else { 0.0 };
        self.front_slide = slide(&self.wheels[0]).max(slide(&self.wheels[1]));
        self.rear_slide = slide(&self.wheels[2]).max(slide(&self.wheels[3]));
    }

    fn substep(&mut self, p: &CarParams, throttle: f32, brake: f32, hb: f32, h: f32) {
        let m = p.mass;
        let fwd = self.forward();
        let left = self.left();
        let v = self.local_velocity();
        let speed = v.length();
        let mounts = p.wheel_mounts();
        let r = p.wheel_radius;

        // --- Wheel loads -----------------------------------------------------
        let down = p.downforce * speed * speed;
        let base = p.static_loads();
        let long = m * self.accel_long * p.cg_height / p.wheelbase * 0.5;
        let lat = m * self.accel_lat * p.cg_height / p.track_width;
        let (lat_f, lat_r) = (lat * p.roll_front, lat * (1.0 - p.roll_front));
        let loads = [
            base[0] - long - lat_f + down * 0.22,
            base[1] - long + lat_f + down * 0.22,
            base[2] + long - lat_r + down * 0.28,
            base[3] + long + lat_r + down * 0.28,
        ];
        for (i, w) in self.wheels.iter_mut().enumerate() {
            w.load = loads[i].max(0.0);
            w.compression = ((w.load - base[i]) / SPRING_RATE).clamp(-0.07, 0.09);
        }

        // --- Engine ----------------------------------------------------------
        let rpm = self.engine_omega * RPM_PER_RADS;
        self.limiter_timer = (self.limiter_timer - h).max(0.0);
        if rpm >= REDLINE_RPM {
            self.limiter_timer = 0.06;
        }
        let mut thr = throttle;
        if self.limiter_timer > 0.0 || self.shifting() {
            thr = 0.0;
        }
        if p.tcs && speed > 0.5 && v.y.atan2(v.x.abs()).abs() < 8f32.to_radians() {
            let spin = self.wheels[2].kappa.max(self.wheels[3].kappa);
            thr *= (1.0 - (spin - 0.13) * 6.0).clamp(0.15, 1.0);
        }
        self.engine_load = thr;
        let drive_curve = torque_curve(rpm) * p.power * (1.0 - self.wear.power_loss);
        let engine_brake = 25.0 + rpm * 0.012;
        let mut t_engine = thr * drive_curve - (1.0 - thr) * engine_brake;
        if rpm < IDLE_RPM * 1.05 && thr < 0.1 {
            // Idle governor.
            t_engine += (IDLE_RPM * 1.05 - rpm) * 0.35;
        }

        // --- Clutch ----------------------------------------------------------
        let ratio = self.gear_ratio();
        let rear_mean = (self.wheels[2].omega + self.wheels[3].omega) * 0.5;
        let matched_rpm = (rear_mean * ratio).abs() * RPM_PER_RADS;
        let clutch_target = if self.shifting() || ratio == 0.0 || hb > 0.5 {
            0.0
        } else if matched_rpm < 1500.0 {
            // Launch: slip the clutch to hold the engine in its torque band.
            if throttle > 0.02 { ((rpm - 1100.0) / 1700.0).clamp(0.0, 1.0) } else { 0.0 }
        } else {
            1.0
        };
        if clutch_target < self.clutch {
            self.clutch = clutch_target;
        } else {
            self.clutch = (self.clutch + 9.0 * h).min(clutch_target);
        }

        let mut drive_total = 0.0;
        let mut extra_rear_inertia = 0.0;
        let mut engine_locked = false;
        if self.clutch > 0.0 && ratio != 0.0 {
            let w_matched = rear_mean * ratio;
            let slip = self.engine_omega - w_matched;
            let cap = self.clutch * CLUTCH_CAPACITY;
            if slip.abs() < 2.0 && t_engine.abs() <= cap {
                engine_locked = true;
                drive_total = t_engine * ratio * DRIVETRAIN_EFFICIENCY;
                extra_rear_inertia = ENGINE_INERTIA * ratio * ratio * 0.5;
            } else {
                let t_clutch = cap * slip.signum();
                let before = slip;
                self.engine_omega += (t_engine - t_clutch) / ENGINE_INERTIA * h;
                if (self.engine_omega - w_matched).signum() != before.signum() {
                    self.engine_omega = w_matched;
                }
                drive_total = t_clutch * ratio * DRIVETRAIN_EFFICIENCY;
            }
        } else {
            self.engine_omega += t_engine / ENGINE_INERTIA * h;
        }

        // --- Wheels ----------------------------------------------------------
        let yaw_rate = self.yaw_rate;
        let mut forces = [Vec2::ZERO; 4];
        for i in 0..4 {
            let rear = i >= 2;
            let spec = if rear { REAR_TIRE } else { FRONT_TIRE };
            let mu = (if rear { p.rear_grip } else { p.front_grip }) * (1.0 - self.wear.grip_loss[i]);
            let mount = mounts[i];
            let w = &mut self.wheels[i];
            // Contact patch velocity, in the wheel's own frame.
            let pv = Vec2::new(v.x - yaw_rate * mount.y, v.y + yaw_rate * mount.x);
            let (s, c) = w.steer.sin_cos();
            let wv = Vec2::new(pv.x * c + pv.y * s, -pv.x * s + pv.y * c);
            let denom = wv.x.abs().max(SLIP_FLOOR);
            let tan_alpha = wv.y / denom;

            let inertia = WHEEL_INERTIA + if rear { extra_rear_inertia } else { 0.0 };
            let t_drive = if rear { drive_total * 0.5 } else { 0.0 };
            let mut t_brake = brake * p.brake_torque * if rear { 0.18 } else { 0.32 };
            if p.abs && w.kappa < -0.12 && speed > 3.0 {
                t_brake *= 0.25;
            }
            if rear {
                t_brake += hb * p.handbrake * 3200.0;
            }
            let t_roll = p.rolling * w.load * r * (w.omega / 2.0).clamp(-1.0, 1.0);

            // Implicit in the tire force so stiff slip stays stable.
            let fx_at = |omega: f32| tire_force((omega * r - wv.x) / denom, tan_alpha, w.load, mu, &spec).x;
            let fx0 = fx_at(w.omega);
            let k = ((fx_at(w.omega + 0.05) - fx0) / 0.05).max(0.0);
            let free = w.omega + h * (t_drive - r * fx0 - t_roll) / inertia / (1.0 + h * r * k / inertia);
            let stop = t_brake * h / inertia;
            w.omega = if free.abs() <= stop { 0.0 } else { free - stop * free.signum() };
            w.tan_alpha = tan_alpha;
            forces[i] = wv; // stash wheel-frame velocity for the force pass
        }

        // Limited-slip: pull the rear wheels toward a common speed.
        let blend = 1.0 - (1.0 - p.diff_lock.clamp(0.0, 1.0)).powf(h * 240.0);
        let mean = (self.wheels[2].omega + self.wheels[3].omega) * 0.5;
        for i in 2..4 {
            self.wheels[i].omega += (mean - self.wheels[i].omega) * blend;
        }
        if engine_locked {
            let mean = (self.wheels[2].omega + self.wheels[3].omega) * 0.5;
            self.engine_omega = mean * ratio;
        }
        self.engine_omega = self.engine_omega.clamp(600.0 / RPM_PER_RADS, (REDLINE_RPM + 300.0) / RPM_PER_RADS);

        // --- Tire forces on the body ----------------------------------------
        let mut f_body = Vec2::ZERO;
        let mut torque = 0.0;
        for i in 0..4 {
            let rear = i >= 2;
            let spec = if rear { REAR_TIRE } else { FRONT_TIRE };
            let mu = (if rear { p.rear_grip } else { p.front_grip }) * (1.0 - self.wear.grip_loss[i]);
            let wv = forces[i];
            let w = &mut self.wheels[i];
            let denom = wv.x.abs().max(SLIP_FLOOR);
            w.kappa = (w.omega * r - wv.x) / denom;
            let f = tire_force(w.kappa, w.tan_alpha, w.load, mu, &spec);
            w.slip_speed = Vec2::new(w.omega * r - wv.x, wv.y).length();
            w.spin += w.omega * h;
            let (s, c) = w.steer.sin_cos();
            let fc = Vec2::new(f.x * c - f.y * s, f.x * s + f.y * c);
            f_body += fc;
            torque += mounts[i].x * fc.y - mounts[i].y * fc.x;
        }

        // Aero drag.
        f_body -= v * p.drag * speed;

        // Spin damping past ~40 degrees of slip, scaled by the assist.
        let beta = if speed > 3.0 && v.x > 0.5 { v.y.atan2(v.x) } else { 0.0 };
        let spin_risk = ((beta.abs().to_degrees() - 40.0) / 40.0).clamp(0.0, 1.0);
        torque -= p.drift_assist * spin_risk * self.yaw_rate * p.inertia * 2.5;

        // --- Integrate -------------------------------------------------------
        let accel = f_body / m;
        self.vel += (fwd * accel.x + left * accel.y) * h;
        self.yaw_rate += torque / p.inertia * h;
        self.yaw += self.yaw_rate * h;
        self.pos += self.vel * h;

        // Park: everything still and nothing pushing.
        if speed < 0.05 && throttle < 0.02 && self.yaw_rate.abs() < 0.02 && (brake > 0.05 || hb > 0.05 || self.clutch == 0.0) {
            self.vel = Vec2::ZERO;
            self.yaw_rate = 0.0;
        }

        let k = (h / LOAD_LAG).min(1.0);
        self.accel_long += (accel.x - self.accel_long) * k;
        self.accel_lat += (accel.y - self.accel_lat) * k;
    }
}

/// Tire force in the wheel frame (x forward, y left) for a slip ratio and the
/// tangent of the slip angle.
pub fn tire_force(kappa: f32, tan_alpha: f32, load: f32, mu: f32, spec: &TireSpec) -> Vec2 {
    if load <= 0.0 {
        return Vec2::ZERO;
    }
    let sx = kappa / spec.kappa_peak;
    let sy = tan_alpha / spec.alpha_peak;
    let s = (sx * sx + sy * sy).sqrt();
    if s < 1e-6 {
        return Vec2::ZERO;
    }
    let long_share = sx * sx / (s * s);
    let c = spec.c_lat + (spec.c_long - spec.c_lat) * long_share;
    let b = (PI / (2.0 * c)).tan(); // puts the peak at s = 1
    let shape = (c * (b * s).atan()).sin();
    let mu_load = mu * (1.0 - spec.load_sensitivity * (load / NOMINAL_LOAD - 1.0)).clamp(0.6, 1.2);
    let f = mu_load * load * shape;
    Vec2::new(f * sx / s, -f * sy / s)
}

/// Engine torque in N·m at a given rpm.
pub fn torque_curve(rpm: f32) -> f32 {
    const CURVE: [(f32, f32); 7] = [
        (600.0, 180.0),
        (1000.0, 250.0),
        (2500.0, 340.0),
        (4800.0, 440.0),
        (6200.0, 430.0),
        (7300.0, 375.0),
        (7800.0, 335.0),
    ];
    if rpm <= CURVE[0].0 {
        return CURVE[0].1;
    }
    for w in CURVE.windows(2) {
        let ((r0, t0), (r1, t1)) = (w[0], w[1]);
        if rpm <= r1 {
            return t0 + (t1 - t0) * (rpm - r0) / (r1 - r0);
        }
    }
    CURVE[CURVE.len() - 1].1
}

pub fn wrap_angle(a: f32) -> f32 {
    let mut a = a % TAU;
    if a > PI {
        a -= TAU;
    } else if a < -PI {
        a += TAU;
    }
    a
}

#[cfg(test)]
mod tests {
    use super::*;

    const DT: f32 = 1.0 / 120.0;

    fn run(s: &mut CarState, p: &CarParams, input: CarInput, seconds: f32) {
        for _ in 0..(seconds / DT) as usize {
            s.step(p, &input, DT);
        }
    }

    fn moving(speed: f32, gear: i32) -> CarState {
        let mut s = CarState::new(Vec2::ZERO, 0.0);
        s.vel = Vec2::new(speed, 0.0);
        for w in &mut s.wheels {
            w.omega = speed / 0.33;
        }
        s.gear = gear;
        s.engine_omega = speed / 0.33 * GEARS[(gear - 1) as usize] * FINAL_DRIVE;
        s
    }

    #[test]
    fn tire_curve_peaks_then_holds() {
        let peak = tire_force(0.0, FRONT_TIRE.alpha_peak, 3100.0, 1.0, &FRONT_TIRE).y.abs();
        let slide = tire_force(0.0, 1.0, 3100.0, 1.0, &FRONT_TIRE).y.abs();
        assert!((peak - 3100.0).abs() < 50.0, "peak {peak}");
        assert!(slide > 0.65 * peak && slide < 0.9 * peak, "full slide {slide} vs peak {peak}");
        // Spinning the tire costs side grip.
        let combined = tire_force(0.4, FRONT_TIRE.alpha_peak, 3100.0, 1.0, &FRONT_TIRE).y.abs();
        assert!(combined < 0.5 * peak, "combined {combined}");
    }

    #[test]
    fn launches_and_shifts_like_a_sports_car() {
        let p = CarParams::default();
        let mut s = CarState::new(Vec2::ZERO, 0.0);
        let mut t = 0.0;
        while s.speed() * 3.6 < 100.0 && t < 15.0 {
            s.step(&p, &CarInput { throttle: 1.0, ..Default::default() }, DT);
            t += DT;
        }
        println!("0-100 km/h: {t:.2} s, gear {}", s.gear);
        assert!(t > 4.0 && t < 7.5, "0-100 took {t:.2} s");
        assert!(s.gear >= 2);
        assert!(s.local_velocity().y.abs() < 0.5, "sideways on a straight");
    }

    #[test]
    fn brakes_from_100_in_a_sane_distance() {
        let p = CarParams::default();
        let mut s = moving(27.8, 4);
        let start = s.pos;
        let mut d: f32 = 0.0;
        for _ in 0..(6.0 / DT) as usize {
            s.step(&p, &CarInput { brake: 1.0, ..Default::default() }, DT);
            d = d.max(s.pos.distance(start));
        }
        println!("100-0 km/h: {d:.1} m");
        assert!(d > 30.0 && d < 55.0, "stopping distance {d:.1} m");
    }

    #[test]
    fn locked_brakes_without_abs_skid_longer() {
        let mut p = CarParams::default();
        let mut with = moving(27.8, 4);
        run(&mut with, &p, CarInput { brake: 1.0, ..Default::default() }, 6.0);
        p.abs = false;
        p.brake_torque *= 2.5;
        let mut without = moving(27.8, 4);
        run(&mut without, &p, CarInput { brake: 1.0, ..Default::default() }, 6.0);
        assert!(without.pos.length() > with.pos.length(), "locking should not out-brake ABS");
    }

    #[test]
    fn gentle_corner_grips() {
        let p = CarParams::default();
        let mut s = moving(18.0, 3);
        run(&mut s, &p, CarInput { steer: 0.35, throttle: 0.25, ..Default::default() }, 3.0);
        assert!(s.slip_angle_deg().abs() < 8.0, "lazy turn slid {} deg", s.slip_angle_deg());
        assert!(s.yaw_rate > 0.2, "did not turn left");
    }

    #[test]
    fn power_oversteer_in_second_gear() {
        let mut p = CarParams::default();
        p.drift_assist = 0.0;
        p.tcs = false;
        let mut s = moving(14.0, 2);
        run(&mut s, &p, CarInput { steer: 0.7, throttle: 1.0, ..Default::default() }, 1.2);
        let rear_spin = s.wheels[2].kappa.max(s.wheels[3].kappa);
        println!("power-on: slip {:.0} deg, rear kappa {rear_spin:.2}", s.slip_angle_deg());
        assert!(s.slip_angle_deg().abs() > 12.0, "no power oversteer ({:.0} deg)", s.slip_angle_deg());
        assert!(rear_spin > 0.15, "rear tires never spun up");
    }

    #[test]
    fn handbrake_starts_a_slide_and_throttle_holds_it() {
        let p = CarParams::default();
        let mut s = moving(17.0, 2);
        // Throttle pinned through the handbrake, like a clutch kick.
        run(&mut s, &p, CarInput { steer: 1.0, handbrake: 1.0, throttle: 1.0, ..Default::default() }, 0.45);
        let kick = s.slip_angle_deg().abs();
        assert!(kick > 10.0, "handbrake only reached {kick} deg");
        let (mut held, mut peak) = (0.0, 0.0f32);
        for _ in 0..(3.0 / DT) as usize {
            // Countersteer: steer toward the slide.
            let slip = s.slip_angle_deg();
            let steer = (slip / 45.0).clamp(-1.0, 1.0) * 0.5;
            s.step(&p, &CarInput { steer, throttle: 1.0, ..Default::default() }, DT);
            let a = s.slip_angle_deg().abs();
            peak = peak.max(a);
            if a > 15.0 && s.speed() > 7.0 {
                held += DT;
            }
        }
        println!("handbrake slide: kick {kick:.0} deg, held {held:.2} s, peak {peak:.0} deg");
        assert!(peak < 100.0, "spun out (peak {peak} deg)");
        assert!(held > 1.5, "slide only held {held} s");
    }

    #[test]
    fn rests_without_creeping() {
        let p = CarParams::default();
        let mut s = CarState::new(Vec2::ZERO, 0.0);
        run(&mut s, &p, CarInput { steer: 1.0, ..Default::default() }, 3.0);
        assert!(s.speed() < 0.01 && s.yaw_rate.abs() < 0.01, "creeping at rest: {}", s.speed());
        assert!((s.rpm - IDLE_RPM).abs() < 250.0, "idle at {}", s.rpm);
    }

    #[test]
    fn reverses_on_the_brake_pedal() {
        let p = CarParams::default();
        let mut s = CarState::new(Vec2::ZERO, 0.0);
        run(&mut s, &p, CarInput { brake: 1.0, ..Default::default() }, 3.0);
        assert_eq!(s.gear, -1);
        assert!(s.local_velocity().x < -2.0, "reverse gave {}", s.local_velocity().x);
    }

    #[test]
    fn manual_box_shifts_on_request() {
        let p = CarParams { auto_gearbox: false, ..Default::default() };
        let mut s = CarState::new(Vec2::ZERO, 0.0);
        s.step(&p, &CarInput { shift: 1, ..Default::default() }, DT);
        assert_eq!(s.gear, 2);
        run(&mut s, &p, CarInput::default(), 0.3);
        s.step(&p, &CarInput { shift: -1, ..Default::default() }, DT);
        assert_eq!(s.gear, 1);
    }

    #[test]
    fn survives_random_abuse() {
        let p = CarParams::default();
        let mut s = moving(20.0, 3);
        let mut seed = 12345u32;
        let mut rnd = || {
            seed ^= seed << 13;
            seed ^= seed >> 17;
            seed ^= seed << 5;
            seed as f32 / u32::MAX as f32
        };
        for _ in 0..(60.0 / DT) as usize {
            let input = CarInput {
                throttle: rnd(),
                brake: if rnd() > 0.8 { rnd() } else { 0.0 },
                steer: rnd() * 2.0 - 1.0,
                handbrake: if rnd() > 0.9 { 1.0 } else { 0.0 },
                shift: 0,
            };
            for _ in 0..12 {
                s.step(&p, &input, DT);
            }
            assert!(s.pos.is_finite() && s.vel.is_finite() && s.yaw_rate.is_finite(), "blew up");
            assert!(s.speed() < 90.0, "runaway speed {}", s.speed());
        }
    }
}


