//! Countersteer: an original arcade drift game.
//!
//! Engine: Bevy 0.16.1, Rust 2024 edition. Every model, track and colour is
//! generated in code; there are no asset files.
//!
//! Physics runs at a fixed 120 Hz and the renderer interpolates between the
//! last two steps, so handling feels the same at any frame rate.

// Bevy systems take many queries and resources; that's the idiom, not a smell.
#![allow(clippy::type_complexity, clippy::too_many_arguments, clippy::manual_is_multiple_of, clippy::collapsible_if)]

mod audio;
mod autopilot;
mod body;
mod camera;
mod car_view;
mod damage;
mod fx;
mod hud;
mod looks;
mod physics;
mod scoring;
mod track;
mod world;

use bevy::core_pipeline::experimental::taa::TemporalAntiAliasPlugin;
use bevy::prelude::*;
use bevy::render::view::screenshot::{Screenshot, save_to_disk};

use autopilot::Autopilot;
use camera::{ChaseCam, Shake};
use damage::{Contacts, Damage, Impact, Scrape};
use car_view::{PAINTS, Paint, paint_color};
use fx::FxPools;
use hud::{CYAN, GREEN, ORANGE, Popup, Punch, RED, Toast, group};
use physics::{CarInput, CarParams, CarState};
use scoring::{DriftScorer, ScoreEvent};
use track::{Projection, SAMPLE_SPACING, Track};
use world::{ClipRing, Course};

pub const PHYSICS_HZ: f64 = 120.0;

#[derive(Resource)]
pub struct PlayerCar {
    pub state: CarState,
    /// State before the latest physics step, for render interpolation.
    pub prev: CarState,
    pub input: CarInput,
    /// Nearest centreline sample.
    pub idx: usize,
}

#[derive(Resource)]
pub struct Tuning {
    pub params: CarParams,
    pub open: bool,
    pub selected: usize,
}

/// One row of the tuning panel.
pub struct Tunable {
    pub name: &'static str,
    pub step: fn(&mut CarParams, f32),
    pub show: fn(&CarParams) -> String,
}

pub const TUNABLES: [Tunable; 8] = [
    Tunable {
        name: "Steering lock",
        step: |p, d| p.steer_lock = (p.steer_lock + d * 2f32.to_radians()).clamp(30f32.to_radians(), 65f32.to_radians()),
        show: |p| format!("{:.0} deg", p.steer_lock.to_degrees()),
    },
    Tunable {
        name: "Engine power",
        step: |p, d| p.power = (p.power + d * 0.1).clamp(0.5, 2.0),
        show: |p| format!("{:.0}%", p.power * 100.0),
    },
    Tunable {
        name: "Front grip",
        step: |p, d| p.front_grip = (p.front_grip + d * 0.04).clamp(0.6, 1.6),
        show: |p| format!("{:.2}", p.front_grip),
    },
    Tunable {
        name: "Rear grip",
        step: |p, d| p.rear_grip = (p.rear_grip + d * 0.04).clamp(0.6, 1.6),
        show: |p| format!("{:.2}", p.rear_grip),
    },
    Tunable {
        name: "Drift assist",
        step: |p, d| p.drift_assist = (p.drift_assist + d * 0.1).clamp(0.0, 1.0),
        show: |p| format!("{:.0}%", p.drift_assist * 100.0),
    },
    Tunable {
        name: "Handbrake",
        step: |p, d| p.handbrake = (p.handbrake + d * 0.05).clamp(0.0, 1.0),
        show: |p| format!("{:.0}%", p.handbrake * 100.0),
    },
    Tunable {
        name: "Front weight",
        step: |p, d| p.weight_front = (p.weight_front + d * 0.01).clamp(0.4, 0.6),
        show: |p| format!("{:.0}%", p.weight_front * 100.0),
    },
    Tunable {
        name: "Diff lock",
        step: |p, d| p.diff_lock = (p.diff_lock + d * 0.1).clamp(0.0, 1.0),
        show: |p| format!("{:.0}%", p.diff_lock * 100.0),
    },
];

#[derive(Resource)]
pub struct Session {
    pub scorer: DriftScorer,
    pub lap: u32,
    pub lap_time: f32,
    /// True once the car has crossed the line for the first time.
    pub racing: bool,
    /// Metres driven forward this lap; a lap only counts past 80% of the track.
    pub lap_progress: f32,
    pub best_lap_points: Option<f64>,
    pub last_lap_points: Option<f64>,
    pub clip_cooldown: Vec<f32>,
}

/// Best-lap replay, sampled at `RATE` Hz.
#[derive(Resource, Default)]
pub struct GhostData {
    pub recording: Vec<(Vec2, f32)>,
    pub best: Option<Vec<(Vec2, f32)>>,
    tick: u32,
}

impl GhostData {
    pub const RATE: f32 = 60.0;
}

/// Freezes physics for a few frames on a hard hit.
#[derive(Resource, Default)]
pub struct HitStop(pub f32);

#[derive(Resource)]
pub struct Demo {
    pub on: bool,
    pub pilot: Autopilot,
}

#[derive(Resource)]
pub struct Help {
    pub open: bool,
    auto_close: Option<f32>,
}

/// Optional screenshot-and-quit for testing (COUNTERSTEER_SCREENSHOT=path).
#[derive(Resource)]
struct Capture {
    path: Option<String>,
    at: f32,
    taken: bool,
}

fn main() {
    let demo = std::env::args().any(|a| a == "--demo") || std::env::var_os("COUNTERSTEER_DEMO").is_some();
    let track = Track::new();
    let start = track.len() - 12;
    let state = CarState::new(track.center[start], track.heading(start));
    let clips = track.clips.len();

    App::new()
        .add_plugins(DefaultPlugins.set(WindowPlugin {
            primary_window: Some(Window { title: "Countersteer".into(), resolution: (1280.0_f32, 720.0_f32).into(), ..default() }),
            ..default()
        }))
        .add_plugins((TemporalAntiAliasPlugin, audio::CarAudioPlugin))
        .insert_resource(Time::<Fixed>::from_hz(PHYSICS_HZ))
        .insert_resource(PlayerCar { state, prev: state, input: CarInput::default(), idx: start })
        .insert_resource(Tuning { params: CarParams::default(), open: false, selected: 0 })
        .insert_resource(Session {
            scorer: DriftScorer::new(),
            lap: 0,
            lap_time: 0.0,
            racing: false,
            lap_progress: 0.0,
            best_lap_points: None,
            last_lap_points: None,
            clip_cooldown: vec![0.0; clips],
        })
        .insert_resource(Demo { on: demo, pilot: Autopilot::new(start, true) })
        .insert_resource(Help { open: !demo && std::env::var_os("COUNTERSTEER_SCREENSHOT").is_none(), auto_close: Some(12.0) })
        .insert_resource(Capture {
            path: std::env::var("COUNTERSTEER_SCREENSHOT").ok(),
            at: std::env::var("COUNTERSTEER_SCREENSHOT_AT").ok().and_then(|s| s.parse().ok()).unwrap_or(8.0),
            taken: false,
        })
        .insert_resource(Course(track))
        .init_resource::<GhostData>()
        .init_resource::<HitStop>()
        .init_resource::<Shake>()
        .init_resource::<Popup>()
        .init_resource::<Toast>()
        .init_resource::<Punch>()
        .init_resource::<Contacts>()
        .init_resource::<Damage>()
        .add_systems(
            Startup,
            (looks::setup_looks, world::setup_world, car_view::spawn_cars, camera::spawn_camera, fx::setup_fx, damage::setup_sparks, hud::spawn_hud)
                .chain(),
        )
        .add_systems(FixedUpdate, physics_step)
        .add_systems(
            Update,
            (
                read_input,
                hotkeys,
                repair_key,
                audio::feed_audio,
                damage::apply_damage,
                car_view::sync_car,
                car_view::sync_ghost,
                camera::follow_camera,
                fx::emit_fx,
                fx::update_smoke,
                damage::update_sparks,
                damage::update_debris,
                animate_clips,
                hud::update_hud,
                capture,
                crash_test,
            )
                .chain(),
        )
        .run();
}

fn approach(from: f32, to: f32, step: f32) -> f32 {
    from + (to - from).clamp(-step, step)
}

/// Keyboard is digital, so it ramps; a gamepad's analog values pass straight through.
fn read_input(time: Res<Time>, keys: Res<ButtonInput<KeyCode>>, pads: Query<&Gamepad>, mut car: ResMut<PlayerCar>) {
    let dt = time.delta_secs();
    let held = |a: KeyCode, b: KeyCode| keys.pressed(a) || keys.pressed(b);
    let mut throttle = if held(KeyCode::KeyW, KeyCode::ArrowUp) { 1.0 } else { 0.0 };
    let mut brake = if held(KeyCode::KeyS, KeyCode::ArrowDown) { 1.0 } else { 0.0 };
    let mut steer = held(KeyCode::KeyA, KeyCode::ArrowLeft) as i32 as f32 - held(KeyCode::KeyD, KeyCode::ArrowRight) as i32 as f32;
    let mut handbrake = if keys.pressed(KeyCode::Space) { 1.0 } else { 0.0 };

    let mut analog = false;
    for pad in &pads {
        let stick = pad.left_stick().x;
        let rt = pad.get(GamepadButton::RightTrigger2).unwrap_or(0.0);
        let lt = pad.get(GamepadButton::LeftTrigger2).unwrap_or(0.0);
        let hb = pad.pressed(GamepadButton::South) || pad.pressed(GamepadButton::RightTrigger);
        if stick.abs() > 0.08 || rt > 0.04 || lt > 0.04 || hb {
            analog = true;
            let s = (stick.abs() - 0.08).max(0.0) / 0.92 * stick.signum();
            steer = -s;
            throttle = f32::max(throttle, rt);
            brake = f32::max(brake, lt);
            if hb {
                handbrake = 1.0;
            }
        }
    }

    let input = &mut car.input;
    if analog {
        input.steer = steer;
        input.throttle = throttle;
        input.brake = brake;
    } else {
        let up = if throttle > input.throttle { 3.5 } else { 7.0 };
        input.throttle = approach(input.throttle, throttle, up * dt);
        input.brake = approach(input.brake, brake, 8.0 * dt);
        let rate = if steer == 0.0 || steer.signum() != input.steer.signum() { 7.0 } else { 4.0 };
        input.steer = approach(input.steer, steer, rate * dt);
    }
    input.handbrake = handbrake;
    // Manual shifts queue until the next physics step takes them.
    if keys.any_just_pressed([KeyCode::KeyE, KeyCode::ShiftLeft]) {
        input.shift = 1;
    }
    if keys.any_just_pressed([KeyCode::KeyQ, KeyCode::ControlLeft]) {
        input.shift = -1;
    }
    for pad in &pads {
        if pad.just_pressed(GamepadButton::East) {
            input.shift = 1;
        }
        if pad.just_pressed(GamepadButton::West) {
            input.shift = -1;
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn hotkeys(
    time: Res<Time>,
    keys: Res<ButtonInput<KeyCode>>,
    course: Res<Course>,
    mut tuning: ResMut<Tuning>,
    mut car: ResMut<PlayerCar>,
    mut session: ResMut<Session>,
    mut demo: ResMut<Demo>,
    mut help: ResMut<Help>,
    mut paint: ResMut<Paint>,
    mut materials: ResMut<Assets<StandardMaterial>>,
    mut cams: Query<&mut ChaseCam>,
    mut toast: ResMut<Toast>,
    mut fx: ResMut<FxPools>,
    mut exit: EventWriter<AppExit>,
) {
    if keys.just_pressed(KeyCode::Escape) {
        exit.write(AppExit::Success);
    }
    if keys.just_pressed(KeyCode::KeyH) {
        help.open = !help.open;
        help.auto_close = None;
    }
    if let Some(left) = help.auto_close.as_mut() {
        *left -= time.delta_secs();
        if *left <= 0.0 || keys.any_just_pressed([KeyCode::KeyW, KeyCode::ArrowUp, KeyCode::Space]) {
            help.open = false;
            help.auto_close = None;
        }
    }

    if keys.just_pressed(KeyCode::F1) {
        tuning.open = !tuning.open;
    }
    if tuning.open {
        let digits = [
            KeyCode::Digit1,
            KeyCode::Digit2,
            KeyCode::Digit3,
            KeyCode::Digit4,
            KeyCode::Digit5,
            KeyCode::Digit6,
            KeyCode::Digit7,
            KeyCode::Digit8,
        ];
        for (i, k) in digits.iter().enumerate() {
            if keys.just_pressed(*k) {
                tuning.selected = i;
            }
        }
        let sel = tuning.selected;
        if keys.any_just_pressed([KeyCode::Minus, KeyCode::NumpadSubtract]) {
            (TUNABLES[sel].step)(&mut tuning.params, -1.0);
        }
        if keys.any_just_pressed([KeyCode::Equal, KeyCode::NumpadAdd]) {
            (TUNABLES[sel].step)(&mut tuning.params, 1.0);
        }
        if keys.just_pressed(KeyCode::Digit0) {
            let keep = (tuning.params.abs, tuning.params.tcs, tuning.params.auto_gearbox);
            tuning.params = CarParams::default();
            (tuning.params.abs, tuning.params.tcs, tuning.params.auto_gearbox) = keep;
            toast.show("Tuning reset to defaults");
        }
    }
    let on_off = |b: bool| if b { "on" } else { "off" };
    if keys.just_pressed(KeyCode::KeyG) {
        tuning.params.auto_gearbox = !tuning.params.auto_gearbox;
        toast.show(if tuning.params.auto_gearbox { "Gearbox: automatic" } else { "Gearbox: manual (E up, Q down)" });
    }
    if keys.just_pressed(KeyCode::KeyB) {
        tuning.params.abs = !tuning.params.abs;
        toast.show(format!("ABS {}", on_off(tuning.params.abs)));
    }
    if keys.just_pressed(KeyCode::KeyX) {
        tuning.params.tcs = !tuning.params.tcs;
        toast.show(format!("Traction control {}", on_off(tuning.params.tcs)));
    }

    if keys.just_pressed(KeyCode::KeyC) {
        if let Ok(mut cam) = cams.single_mut() {
            cam.mode = cam.mode.next();
            toast.show(format!("Camera: {}", cam.mode.label()));
        }
    }
    if keys.just_pressed(KeyCode::KeyP) {
        paint.index = (paint.index + 1) % PAINTS.len();
        if let Some(mat) = materials.get_mut(&paint.material) {
            mat.base_color = paint_color(paint.index);
        }
        toast.show(format!("Paint: {}", PAINTS[paint.index].0));
    }
    if keys.just_pressed(KeyCode::KeyT) {
        demo.on = !demo.on;
        demo.pilot = Autopilot::new(car.idx, true);
        toast.show(if demo.on { "Autopilot on" } else { "Autopilot off" });
    }
    if keys.just_pressed(KeyCode::KeyR) {
        let track = &course.0;
        let i = track.project_global(car.state.pos).idx;
        // Back on the road, but the damage stays.
        let wear = car.state.wear;
        car.state = CarState::new(track.center[i], track.heading(i));
        car.state.wear = wear;
        car.prev = car.state;
        car.idx = i;
        session.scorer.wall_hit(&mut Vec::new());
        demo.pilot = Autopilot::new(i, true);
        fx.break_trails();
        toast.show("Reset to track");
    }
}

#[allow(clippy::too_many_arguments)]
fn physics_step(
    time: Res<Time>,
    course: Res<Course>,
    tuning: Res<Tuning>,
    mut car: ResMut<PlayerCar>,
    mut session: ResMut<Session>,
    mut demo: ResMut<Demo>,
    mut hitstop: ResMut<HitStop>,
    mut shake: ResMut<Shake>,
    mut popup: ResMut<Popup>,
    mut punch: ResMut<Punch>,
    mut ghost: ResMut<GhostData>,
    mut contacts: ResMut<Contacts>,
    mut rings: Query<&mut ClipRing>,
) {
    let dt = time.delta_secs();
    let track = &course.0;
    let p = tuning.params;
    car.prev = car.state;
    if hitstop.0 > 0.0 {
        hitstop.0 -= dt;
        return;
    }

    let input = if demo.on {
        let s = car.state;
        demo.pilot.drive(track, &s, &p, dt)
    } else {
        car.input
    };
    car.input.shift = 0;
    car.state.step(&p, &input, dt);

    let prev_idx = car.idx;
    let pr = track.project(car.state.pos, prev_idx, 14);
    car.idx = pr.idx;
    let contact = collide_walls(track, &mut car.state, pr);
    let impact = contact.map_or(0.0, |c| c.impact);
    if let Some(c) = contact {
        let s = car.state;
        let rel = c.point - s.pos;
        let to_local = |v: Vec2| Vec2::new(v.dot(s.forward()), v.dot(s.left()));
        if c.impact > 2.0 {
            contacts.impacts.push(Impact { local_point: to_local(rel), local_dir: to_local(-c.normal), speed: c.impact });
        }
        if c.sliding > 3.0 && contacts.scrapes.len() < 16 {
            contacts.scrapes.push(Scrape { point: c.point, along: c.along, speed: c.sliding });
        }
    }

    // Lap progress and the start line.
    let n = track.len() as isize;
    let mut d = pr.idx as isize - prev_idx as isize;
    if d > n / 2 {
        d -= n;
    } else if d < -n / 2 {
        d += n;
    }
    session.lap_progress += d as f32 * SAMPLE_SPACING;
    session.lap_time += dt;
    if prev_idx > track.len() - 30 && pr.idx < 30 {
        let full = session.lap_progress > track.length * 0.8;
        if session.racing && full {
            let pts = session.scorer.lap_points;
            session.last_lap_points = Some(pts);
            if pts > 0.0 && session.best_lap_points.is_none_or(|b| pts > b) {
                session.best_lap_points = Some(pts);
                ghost.best = Some(std::mem::take(&mut ghost.recording));
                popup.show(format!("NEW BEST LAP  {}", group(pts)), CYAN);
            } else {
                popup.show(format!("LAP {}  {}", session.lap, group(pts)), Color::WHITE);
            }
        }
        if !session.racing || full {
            session.racing = true;
            session.lap += 1;
            session.lap_time = 0.0;
            session.lap_progress = 0.0;
            session.scorer.lap_points = 0.0;
            ghost.recording.clear();
            ghost.tick = 0;
        }
    }

    // Scoring.
    let mut events = Vec::new();
    let speed = car.state.speed();
    session.scorer.update(dt, speed, car.state.slip_angle_deg(), &mut events);
    if impact > 2.5 {
        session.scorer.wall_hit(&mut events);
    }
    if impact > 4.0 {
        hitstop.0 = (0.03 + impact * 0.006).min(0.11);
    }
    if impact > 0.5 {
        shake.add((impact / 14.0).min(0.8));
    }

    // Clip zones: any rear wheel or the car's centre near the post while sliding.
    let rear = car.state.rear_wheels(&p);
    for (z, clip) in track.clips.iter().enumerate() {
        session.clip_cooldown[z] = (session.clip_cooldown[z] - dt).max(0.0);
        if session.clip_cooldown[z] > 0.0 || !session.scorer.drifting {
            continue;
        }
        let near = rear.iter().chain([&car.state.pos]).any(|w| w.distance(clip.pos) < 5.5);
        if near {
            session.scorer.clip(&mut events);
            session.clip_cooldown[z] = 5.0;
            for mut ring in &mut rings {
                if ring.zone == z {
                    ring.flash = 1.0;
                }
            }
        }
    }

    for e in events {
        match e {
            ScoreEvent::Banked(pts) => popup.show(format!("+{}", group(pts)), GREEN),
            ScoreEvent::Lost(pts) => {
                popup.show(format!("CHAIN LOST  -{}", group(pts)), RED);
                shake.add(0.25);
            }
            ScoreEvent::Multiplier(_) => punch.0 = 1.0,
            ScoreEvent::Clip(bonus) => {
                popup.show(format!("CLIP!  +{}", group(bonus)), ORANGE);
                punch.0 = 1.0;
            }
        }
    }

    if session.racing {
        ghost.tick += 1;
        if ghost.tick % (PHYSICS_HZ as u32 / GhostData::RATE as u32) == 0 {
            let s = car.state;
            ghost.recording.push((s.pos, s.yaw));
        }
    }
}

/// Where and how hard the car touched a wall.
#[derive(Clone, Copy, Debug)]
struct Contact {
    /// Speed into the wall at the moment of contact, m/s.
    impact: f32,
    /// World point on the car's outline that touched.
    point: Vec2,
    /// Unit vector from the car toward the wall.
    normal: Vec2,
    /// Speed along the wall and its direction.
    sliding: f32,
    along: Vec2,
}

/// Keep the car's footprint inside the walls.
fn collide_walls(track: &Track, s: &mut CarState, pr: Projection) -> Option<Contact> {
    let rel = s.yaw - track.heading(pr.idx);
    let extent = rel.cos().abs() * 0.95 + rel.sin().abs() * 2.2;
    let limit = track.wall_offset() - extent;
    if pr.lateral.abs() <= limit {
        return None;
    }
    let n = track.normal[pr.idx] * pr.lateral.signum();
    // The touching point: the outline corners that reach furthest toward the
    // wall, averaged when two are level (a flat side swipe).
    let corners = [Vec2::new(2.2, 0.95), Vec2::new(2.2, -0.95), Vec2::new(-2.2, 0.95), Vec2::new(-2.2, -0.95)].map(|c| s.to_world(c));
    let reach = corners.map(|c| (c - s.pos).dot(n));
    let best = reach.iter().cloned().fold(f32::MIN, f32::max);
    let (mut sum, mut count) = (Vec2::ZERO, 0.0);
    for (c, r) in corners.iter().zip(reach) {
        if r > best - 0.35 {
            sum += *c;
            count += 1.0;
        }
    }
    let point = sum / count;

    s.pos -= n * (pr.lateral.abs() - limit);
    let vn = s.vel.dot(n);
    let tangential = s.vel - n * vn;
    if vn > 0.0 {
        s.vel = tangential * 0.92 - n * vn * 0.25;
        s.yaw_rate *= 0.65;
    }
    let sliding = tangential.length();
    Some(Contact { impact: vn.max(0.0), point, normal: n, sliding, along: tangential.normalize_or_zero() })
}

/// F: full repair.
#[allow(clippy::too_many_arguments)]
fn repair_key(
    mut commands: Commands,
    keys: Res<ButtonInput<KeyCode>>,
    mut damage: ResMut<Damage>,
    mut car: ResMut<PlayerCar>,
    lights: Res<car_view::LightMats>,
    mut meshes: ResMut<Assets<Mesh>>,
    mut skins: Query<(&mut car_view::Deformable, &Mesh3d)>,
    mut parts: Query<(&car_view::Part, &mut MeshMaterial3d<StandardMaterial>, &mut Visibility)>,
    debris: Query<Entity, With<damage::Debris>>,
    mut toast: ResMut<Toast>,
) {
    if keys.just_pressed(KeyCode::KeyF) {
        damage::repair(&mut commands, &mut damage, &mut car, &lights, &mut meshes, &mut skins, &mut parts, &debris);
        toast.show("Car repaired");
    }
}

fn animate_clips(time: Res<Time>, mut rings: Query<(&mut ClipRing, &mut Transform)>) {
    let dt = time.delta_secs();
    let pulse = 1.0 + 0.04 * (time.elapsed_secs() * 4.0).sin();
    for (mut ring, mut t) in &mut rings {
        ring.flash = (ring.flash - dt * 1.5).max(0.0);
        t.scale = Vec3::splat(pulse + ring.flash * 0.7);
    }
}

/// COUNTERSTEER_CRASHTEST=1: stage a front and a side hit a few seconds in,
/// to check the damage model on screen.
fn crash_test(time: Res<Time>, mut contacts: ResMut<Contacts>, mut fired: Local<u8>) {
    if std::env::var_os("COUNTERSTEER_CRASHTEST").is_none() {
        return;
    }
    let t = time.elapsed_secs();
    let hits = [
        (2.0, Vec2::new(2.2, 0.5), Vec2::new(-1.0, -0.2), 16.0),
        (2.6, Vec2::new(0.3, -0.95), Vec2::new(0.0, 1.0), 11.0),
        (3.2, Vec2::new(2.2, -0.4), Vec2::new(-1.0, 0.1), 14.0),
    ];
    while (*fired as usize) < hits.len() && t > hits[*fired as usize].0 {
        let (_, local_point, dir, speed) = hits[*fired as usize];
        contacts.impacts.push(Impact { local_point, local_dir: dir.normalize(), speed });
        *fired += 1;
    }
}

fn capture(mut commands: Commands, time: Res<Time>, mut cap: ResMut<Capture>, mut exit: EventWriter<AppExit>) {
    let Some(path) = cap.path.clone() else { return };
    let t = time.elapsed_secs();
    if !cap.taken && t > cap.at {
        commands.spawn(Screenshot::primary_window()).observe(save_to_disk(path));
        cap.taken = true;
    }
    if cap.taken && t > cap.at + 3.0 {
        exit.write(AppExit::Success);
    }
}
