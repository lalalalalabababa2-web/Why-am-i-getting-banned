//! Chase camera that swings toward the direction of travel in a slide, widens
//! its field of view with speed and shakes on impacts.

use bevy::core_pipeline::bloom::Bloom;
use bevy::core_pipeline::experimental::taa::TemporalAntiAliasing;
use bevy::core_pipeline::motion_blur::MotionBlur;
use bevy::core_pipeline::tonemapping::Tonemapping;
use bevy::pbr::{Atmosphere, AtmosphereSettings, DistanceFog, FogFalloff, ScreenSpaceAmbientOcclusion};
use bevy::prelude::*;
use bevy::render::camera::Exposure;
use bevy::render::view::{ColorGrading, ColorGradingGlobal, ColorGradingSection};

use crate::PlayerCar;
use crate::car_view::CarRoot;
use crate::looks::Looks;
use crate::world::{SKY, to3};

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum CamMode {
    Chase,
    Close,
    Hood,
    High,
    /// Slow orbit around the car (photo mode).
    Showcase,
}

impl CamMode {
    pub fn next(self) -> Self {
        match self {
            CamMode::Chase => CamMode::Close,
            CamMode::Close => CamMode::Hood,
            CamMode::Hood => CamMode::High,
            CamMode::High => CamMode::Showcase,
            CamMode::Showcase => CamMode::Chase,
        }
    }
    pub fn label(self) -> &'static str {
        match self {
            CamMode::Chase => "Chase",
            CamMode::Close => "Close chase",
            CamMode::Hood => "Hood",
            CamMode::High => "High",
            CamMode::Showcase => "Showcase",
        }
    }
}

#[derive(Component)]
pub struct ChaseCam {
    pub mode: CamMode,
    dir: Vec2,
    pos: Vec3,
    fov: f32,
    clock: f32,
}

/// Impact energy; decays on its own. Shake scales with its square.
#[derive(Resource, Default)]
pub struct Shake {
    pub trauma: f32,
}

impl Shake {
    pub fn add(&mut self, amount: f32) {
        self.trauma = (self.trauma + amount).min(1.0);
    }
}

pub fn spawn_camera(mut commands: Commands, car: Res<PlayerCar>, looks: Res<Looks>) {
    let fwd = car.state.forward();
    let pos = to3(car.state.pos - fwd * 8.0, 3.0);
    commands.spawn((
        (
            Camera3d::default(),
            Camera { hdr: true, ..default() },
            Projection::from(PerspectiveProjection { fov: 62f32.to_radians(), near: 0.1, far: 4000.0, ..default() }),
            Transform::from_translation(pos).looking_at(to3(car.state.pos, 1.0), Vec3::Y),
            ChaseCam { mode: start_mode(), dir: fwd, pos, fov: 62.0, clock: 0.0 },
        ),
        // Physically based sky and real sunlight exposure.
        // Earth's atmosphere with less dust and haze: a clear summer day.
        (Atmosphere { mie_scattering: Atmosphere::EARTH.mie_scattering * 0.35, ..Atmosphere::EARTH }, AtmosphereSettings::default(), exposure(), tonemapping()),
        // The paint, glass and road reflect the sky.
        EnvironmentMapLight {
            diffuse_map: looks.sky_diffuse.clone(),
            specular_map: looks.sky_specular.clone(),
            intensity: 10_000.0,
            ..default()
        },
        DistanceFog { color: SKY, falloff: FogFalloff::Linear { start: 450.0, end: 3200.0 }, ..default() },
        // Contact shadows, clean edges, a touch of speed blur, glow on bright lights.
        (Msaa::Off, ScreenSpaceAmbientOcclusion::default(), TemporalAntiAliasing::default(), MotionBlur { shutter_angle: 0.3, samples: 3 }),
        Bloom::NATURAL,
        // A light grade: a little more colour and midtone contrast.
        ColorGrading {
            global: ColorGradingGlobal { post_saturation: 1.18, ..default() },
            midtones: ColorGradingSection { contrast: 1.07, ..default() },
            ..default()
        },
    ));
}

/// Starting view; COUNTERSTEER_CAMERA=chase|close|hood|high|showcase.
fn start_mode() -> CamMode {
    match std::env::var("COUNTERSTEER_CAMERA").as_deref() {
        Ok("close") => CamMode::Close,
        Ok("hood") => CamMode::Hood,
        Ok("high") => CamMode::High,
        Ok("showcase") => CamMode::Showcase,
        _ => CamMode::Chase,
    }
}

/// Exposure in EV100; COUNTERSTEER_EV overrides it for tuning.
fn exposure() -> Exposure {
    let ev = std::env::var("COUNTERSTEER_EV").ok().and_then(|v| v.parse().ok()).unwrap_or(14.7);
    Exposure { ev100: ev }
}

/// Tonemapper; COUNTERSTEER_TONEMAP=agx|aces|tony|blender overrides it.
fn tonemapping() -> Tonemapping {
    match std::env::var("COUNTERSTEER_TONEMAP").as_deref() {
        Ok("agx") => Tonemapping::AgX,
        Ok("tony") => Tonemapping::TonyMcMapface,
        Ok("blender") => Tonemapping::BlenderFilmic,
        _ => Tonemapping::AcesFitted,
    }
}

pub fn follow_camera(
    time: Res<Time>,
    car: Res<PlayerCar>,
    mut shake: ResMut<Shake>,
    root: Query<&Transform, (With<CarRoot>, Without<ChaseCam>)>,
    mut cam: Query<(&mut ChaseCam, &mut Transform, &mut Projection)>,
) {
    let Ok(car_t) = root.single() else { return };
    let Ok((mut cam, mut t, mut proj)) = cam.single_mut() else { return };
    let dt = time.delta_secs().min(0.05);
    cam.clock += dt;
    let s = &car.state;
    let speed = s.speed();
    let car_pos = Vec2::new(car_t.translation.x, -car_t.translation.z);
    let fwd = s.forward();

    // Look partly along the travel direction so a slide stays framed.
    let travel = if speed > 4.0 { s.vel / speed } else { fwd };
    let want = (fwd * 0.45 + travel * 0.55).normalize_or(fwd);
    let k = 1.0 - (-dt * 4.0).exp();
    cam.dir = cam.dir.lerp(want, k).normalize_or(fwd);
    let dir = cam.dir;

    let (desired, look, snap) = match cam.mode {
        CamMode::Chase => (to3(car_pos - dir * (5.9 + speed * 0.025), 2.05), to3(car_pos + dir * 3.0, 0.95), 10.0),
        CamMode::Close => (to3(car_pos - dir * 4.4, 1.45), to3(car_pos + dir * 4.0, 0.85), 14.0),
        CamMode::Hood => {
            let p = car_t.transform_point(Vec3::new(0.4, 1.3, 0.0));
            (p, p + to3(fwd, 0.0) * 10.0 - Vec3::Y * 0.4, 1000.0)
        }
        CamMode::High => (to3(car_pos - dir * 18.0, 26.0), to3(car_pos + dir * 4.0, 0.0), 6.0),
        CamMode::Showcase => {
            let a = 0.7 + cam.clock * 0.18;
            let around = Vec2::new(a.cos(), a.sin());
            let side = Vec2::new(fwd.x * around.x - fwd.y * around.y, fwd.x * around.y + fwd.y * around.x);
            (to3(car_pos + side * 6.2, 1.5), to3(car_pos, 0.65), 1000.0)
        }
    };
    let k = 1.0 - (-dt * snap).exp();
    cam.pos = cam.pos.lerp(desired, k);

    // Shake: smooth pseudo-noise scaled by trauma squared.
    shake.trauma = (shake.trauma - dt * 1.6).max(0.0);
    let amp = shake.trauma * shake.trauma;
    let c = cam.clock;
    let jitter = Vec3::new((c * 31.0).sin() + (c * 17.3).sin() * 0.5, (c * 29.0 + 1.3).sin(), (c * 37.0 + 2.1).sin()) * amp * 0.35;

    t.translation = cam.pos + jitter;
    t.look_at(look + jitter * 0.5, Vec3::Y);

    let target_fov = 60.0 + (speed * 0.36).min(22.0) + if cam.mode == CamMode::Hood { 8.0 } else { 0.0 };
    cam.fov += (target_fov - cam.fov) * (1.0 - (-dt * 3.0).exp());
    if let Projection::Perspective(p) = proj.as_mut() {
        p.fov = cam.fov.to_radians();
    }
}
