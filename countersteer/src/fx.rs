//! Tire smoke and skid marks, both from fixed pools so nothing allocates
//! while driving. Smoke fades by swapping through a ladder of shared
//! materials instead of owning one material per puff.

use bevy::pbr::{NotShadowCaster, NotShadowReceiver};
use bevy::prelude::*;

use crate::camera::ChaseCam;
use crate::car_view::visual_pose;
use crate::looks::Looks;
use crate::world::{Rng, to3, yaw_quat};
use crate::{PlayerCar, Tuning};

const SMOKE_POOL: usize = 320;
const SMOKE_STEPS: usize = 12;
const SKID_POOL: usize = 2600;

#[derive(Component)]
pub struct Smoke {
    vel: Vec3,
    life: f32,
    max_life: f32,
    size: f32,
    dark: bool,
    /// Sprite roll, so puffs don't all look the same.
    roll: f32,
}

#[derive(Component)]
pub struct Skid;

#[derive(Resource)]
pub struct FxPools {
    smoke: Vec<Entity>,
    smoke_mats: Vec<Handle<StandardMaterial>>,
    dark_mats: Vec<Handle<StandardMaterial>>,
    next_smoke: usize,
    /// Extra puffs requested by other systems: (position, velocity, dark).
    queue: Vec<(Vec3, Vec3, bool)>,
    budget: [f32; 2],
    skids: Vec<Entity>,
    next_skid: usize,
    last_mark: [Option<Vec2>; 2],
    rng: Rng,
}

impl FxPools {
    /// Forget skid trails (after a reset or teleport).
    pub fn break_trails(&mut self) {
        self.last_mark = [None, None];
    }

    pub fn queue_puff(&mut self, at: Vec3, vel: Vec3, dark: bool) {
        if self.queue.len() < 64 {
            self.queue.push((at, vel, dark));
        }
    }
}

pub fn setup_fx(
    mut commands: Commands,
    looks: Res<Looks>,
    mut meshes: ResMut<Assets<Mesh>>,
    mut materials: ResMut<Assets<StandardMaterial>>,
) {
    // Camera-facing soft sprites; the fade is a ladder of shared materials.
    let puff = meshes.add(Rectangle::new(1.0, 1.0));
    let ladder = |materials: &mut Assets<StandardMaterial>, shade: f32, alpha: f32| -> Vec<Handle<StandardMaterial>> {
        (0..SMOKE_STEPS)
            .map(|k| {
                let fade = 1.0 - k as f32 / SMOKE_STEPS as f32;
                materials.add(StandardMaterial {
                    base_color: Color::srgba(shade, shade, shade * 1.02, alpha * fade.powf(1.4)),
                    base_color_texture: Some(looks.smoke.clone()),
                    alpha_mode: AlphaMode::Blend,
                    unlit: true,
                    double_sided: true,
                    cull_mode: None,
                    ..default()
                })
            })
            .collect()
    };
    let smoke_mats = ladder(&mut materials, 0.82, 0.32);
    let dark_mats = ladder(&mut materials, 0.12, 0.55);
    let smoke = (0..SMOKE_POOL)
        .map(|_| {
            commands
                .spawn((
                    Mesh3d(puff.clone()),
                    MeshMaterial3d(smoke_mats[0].clone()),
                    Transform::default(),
                    Visibility::Hidden,
                    NotShadowCaster,
                    NotShadowReceiver,
                    Smoke { vel: Vec3::ZERO, life: 0.0, max_life: 1.0, size: 1.0, dark: false, roll: 0.0 },
                ))
                .id()
        })
        .collect();

    let quad = meshes.add(Plane3d::default().mesh().size(1.0, 1.0));
    let rubber = materials.add(StandardMaterial {
        base_color: Color::srgba(0.02, 0.02, 0.02, 0.6),
        base_color_texture: Some(looks.skid.clone()),
        alpha_mode: AlphaMode::Blend,
        unlit: true,
        depth_bias: 4.0,
        ..default()
    });
    let skids = (0..SKID_POOL)
        .map(|_| {
            commands
                .spawn((Mesh3d(quad.clone()), MeshMaterial3d(rubber.clone()), Transform::default(), Visibility::Hidden, NotShadowCaster, Skid))
                .id()
        })
        .collect();

    commands.insert_resource(FxPools {
        smoke,
        smoke_mats,
        dark_mats,
        next_smoke: 0,
        queue: Vec::new(),
        budget: [0.0; 2],
        skids,
        next_skid: 0,
        last_mark: [None, None],
        rng: Rng::new(7),
    });
}

pub fn emit_fx(
    time: Res<Time>,
    fixed: Res<Time<Fixed>>,
    car: Res<PlayerCar>,
    tuning: Res<Tuning>,
    mut pools: ResMut<FxPools>,
    mut smoke: Query<(&mut Smoke, &mut Transform, &mut Visibility), Without<Skid>>,
    mut skids: Query<(&mut Transform, &mut Visibility), (With<Skid>, Without<Smoke>)>,
) {
    let dt = time.delta_secs();
    let s = &car.state;
    let (pos, yaw) = visual_pose(&car, fixed.overstep_fraction());
    let mut posed = *s;
    posed.pos = pos;
    posed.yaw = yaw;
    let wheels = posed.rear_wheels(&tuning.params);
    let speed = s.speed();
    let slide = s.rear_slide;

    // Smoke from each rear tire, rate by how hard it's sliding.
    for (w, wheel) in wheels.iter().enumerate() {
        let rate = if slide > 0.15 { 55.0 * slide } else { 0.0 };
        pools.budget[w] += rate * dt;
        while pools.budget[w] >= 1.0 {
            pools.budget[w] -= 1.0;
            let e = pools.smoke[pools.next_smoke];
            pools.next_smoke = (pools.next_smoke + 1) % SMOKE_POOL;
            let jitter = Vec3::new(pools.rng.range(-0.4, 0.4), pools.rng.range(0.0, 0.3), pools.rng.range(-0.4, 0.4));
            let drift_vel = to3(s.vel * 0.25, 0.0);
            let rise = Vec3::new(pools.rng.range(-0.8, 0.8), pools.rng.range(0.4, 1.1), pools.rng.range(-0.8, 0.8));
            let life = pools.rng.range(1.1, 2.0) * (0.7 + 0.5 * slide);
            if let Ok((mut puff, mut t, mut vis)) = smoke.get_mut(e) {
                let roll = pools.rng.range(0.0, std::f32::consts::TAU);
                *puff = Smoke { vel: drift_vel + rise, life, max_life: life, size: pools.rng.range(0.9, 1.4), dark: false, roll };
                t.translation = to3(*wheel, 0.35) + jitter;
                t.scale = Vec3::splat(puff.size);
                *vis = Visibility::Visible;
            }
        }
    }

    // Puffs other systems asked for (engine smoke from a wrecked front end).
    let queued = std::mem::take(&mut pools.queue);
    for (at, vel, dark) in queued {
        let e = pools.smoke[pools.next_smoke];
        pools.next_smoke = (pools.next_smoke + 1) % SMOKE_POOL;
        let life = pools.rng.range(1.4, 2.4);
        if let Ok((mut puff, mut t, mut vis)) = smoke.get_mut(e) {
            let roll = pools.rng.range(0.0, std::f32::consts::TAU);
            *puff = Smoke { vel, life, max_life: life, size: pools.rng.range(0.6, 0.9), dark, roll };
            t.translation = at;
            t.scale = Vec3::splat(puff.size);
            *vis = Visibility::Visible;
        }
    }

    // Skid marks: lay a dark quad each time a sliding wheel moves far enough.
    let marking = (slide > 0.3 || s.front_slide > 0.6) && speed > 3.0;
    for (w, wheel) in wheels.iter().enumerate() {
        if !marking {
            pools.last_mark[w] = None;
            continue;
        }
        let Some(last) = pools.last_mark[w] else {
            pools.last_mark[w] = Some(*wheel);
            continue;
        };
        let seg = *wheel - last;
        let len = seg.length();
        if len < 0.45 {
            continue;
        }
        if len > 4.0 {
            // A jump (reset, hitstop catch-up): start a new trail.
            pools.last_mark[w] = Some(*wheel);
            continue;
        }
        let e = pools.skids[pools.next_skid];
        pools.next_skid = (pools.next_skid + 1) % SKID_POOL;
        if let Ok((mut t, mut vis)) = skids.get_mut(e) {
            let mid = (last + *wheel) * 0.5;
            t.translation = to3(mid, 0.036);
            t.rotation = yaw_quat(seg.y.atan2(seg.x));
            t.scale = Vec3::new(len + 0.06, 1.0, 0.27);
            *vis = Visibility::Visible;
        }
        pools.last_mark[w] = Some(*wheel);
    }
}

pub fn update_smoke(
    time: Res<Time>,
    pools: Res<FxPools>,
    cam: Query<&Transform, (With<ChaseCam>, Without<Smoke>)>,
    mut q: Query<(&mut Smoke, &mut Transform, &mut Visibility, &mut MeshMaterial3d<StandardMaterial>)>,
) {
    let dt = time.delta_secs();
    let facing = cam.single().map(|t| t.rotation).unwrap_or_default();
    let drag = (-1.6 * dt).exp();
    for (mut puff, mut t, mut vis, mut mat) in &mut q {
        if puff.life <= 0.0 {
            continue;
        }
        puff.life -= dt;
        if puff.life <= 0.0 {
            *vis = Visibility::Hidden;
            continue;
        }
        puff.vel *= drag;
        puff.vel.y += 0.3 * dt;
        t.translation += puff.vel * dt;
        let age = 1.0 - puff.life / puff.max_life;
        t.scale = Vec3::splat(puff.size * (1.0 + 4.0 * age));
        t.rotation = facing * Quat::from_rotation_z(puff.roll + age * 0.6);
        let step = ((age * SMOKE_STEPS as f32) as usize).min(SMOKE_STEPS - 1);
        let ladder = if puff.dark { &pools.dark_mats } else { &pools.smoke_mats };
        if mat.0 != ladder[step] {
            mat.0 = ladder[step].clone();
        }
    }
}
