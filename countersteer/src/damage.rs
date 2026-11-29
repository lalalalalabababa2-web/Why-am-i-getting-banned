//! Crash damage: dents where the car actually hit, bumpers that tear off and
//! tumble down the road, broken lights, sparks along walls, a smoking engine,
//! and handling that gets worse (steering pull, power loss, bent corners).

use bevy::pbr::NotShadowCaster;
use bevy::prelude::*;

use crate::body;
use crate::car_view::{Deformable, LightMats, Part};
use crate::fx::FxPools;
use crate::hud::{Popup, RED};
use crate::physics::Wear;
use crate::world::{Rng, to3};
use crate::PlayerCar;

/// A wall hit, in the car's planar frame (x forward, y left).
#[derive(Clone, Copy, Debug)]
pub struct Impact {
    pub local_point: Vec2,
    /// Unit direction the metal is pushed (into the car).
    pub local_dir: Vec2,
    pub speed: f32,
}

/// The car grinding along a wall.
#[derive(Clone, Copy, Debug)]
pub struct Scrape {
    pub point: Vec2,
    pub along: Vec2,
    pub speed: f32,
}

#[derive(Resource, Default)]
pub struct Contacts {
    pub impacts: Vec<Impact>,
    pub scrapes: Vec<Scrape>,
}

pub const FRONT: usize = 0;
pub const REAR: usize = 1;
pub const LEFT: usize = 2;
pub const RIGHT: usize = 3;

#[derive(Resource, Default)]
pub struct Damage {
    /// 0..1 per zone: front, rear, left, right.
    pub zones: [f32; 4],
    /// Which way a bent front end pulls (+1 left, -1 right).
    steer_bias: f32,
    pub front_bumper_off: bool,
    pub rear_bumper_off: bool,
    pub headlights_broken: bool,
    pub taillights_broken: bool,
    smoke_budget: f32,
}

impl Damage {
    /// Overall 0..1.
    pub fn total(&self) -> f32 {
        (self.zones.iter().sum::<f32>() / 2.0).min(1.0)
    }

    pub fn wear(&self) -> Wear {
        let [f, r, l, rt] = self.zones;
        let pull = self.steer_bias * f * 2.5 + (l - rt) * 1.2;
        Wear {
            steer_offset: pull.clamp(-4.0, 4.0).to_radians(),
            power_loss: (f * 0.45).min(0.45),
            grip_loss: [
                ((0.5 * f + l) * 0.12).min(0.25),
                ((0.5 * f + rt) * 0.12).min(0.25),
                ((0.5 * r + l) * 0.1).min(0.25),
                ((0.5 * r + rt) * 0.1).min(0.25),
            ],
        }
    }

    fn zone_of(p: Vec2) -> usize {
        if p.x > 1.25 {
            FRONT
        } else if p.x < -1.35 {
            REAR
        } else if p.y > 0.0 {
            LEFT
        } else {
            RIGHT
        }
    }
}

#[derive(Component)]
pub struct Debris {
    vel: Vec3,
    spin: Vec3,
}

#[derive(Component)]
pub struct Spark {
    vel: Vec3,
    life: f32,
}

#[derive(Resource)]
pub struct SparkPool {
    pool: Vec<Entity>,
    next: usize,
    rng: Rng,
}

pub fn setup_sparks(mut commands: Commands, mut meshes: ResMut<Assets<Mesh>>, mut materials: ResMut<Assets<StandardMaterial>>) {
    let mesh = meshes.add(Cuboid::new(1.0, 1.0, 1.0));
    let hot = materials.add(StandardMaterial {
        base_color: Color::srgb(1.0, 0.75, 0.3),
        emissive: LinearRgba::rgb(30.0, 12.0, 2.0),
        unlit: true,
        ..default()
    });
    let pool = (0..240)
        .map(|_| {
            commands
                .spawn((Mesh3d(mesh.clone()), MeshMaterial3d(hot.clone()), Transform::default(), Visibility::Hidden, NotShadowCaster, Spark { vel: Vec3::ZERO, life: 0.0 }))
                .id()
        })
        .collect();
    commands.insert_resource(SparkPool { pool, next: 0, rng: Rng::new(99) });
}

#[allow(clippy::too_many_arguments)]
pub fn apply_damage(
    mut commands: Commands,
    time: Res<Time>,
    mut contacts: ResMut<Contacts>,
    mut damage: ResMut<Damage>,
    mut car: ResMut<PlayerCar>,
    mut popup: ResMut<Popup>,
    mut fx: ResMut<FxPools>,
    mut sparks: ResMut<SparkPool>,
    lights: Res<LightMats>,
    mut meshes: ResMut<Assets<Mesh>>,
    mut skins: Query<(&mut Deformable, &Mesh3d)>,
    mut parts: Query<(&Part, &GlobalTransform, &Mesh3d, &mut MeshMaterial3d<StandardMaterial>, &mut Visibility), Without<Spark>>,
    mut spark_q: Query<(&mut Spark, &mut Transform, &mut Visibility), Without<Part>>,
) {
    let s = car.state;
    let mut changed = false;
    for hit in contacts.impacts.drain(..) {
        let zone = Damage::zone_of(hit.local_point);
        let severity = ((hit.speed - 2.0) / 20.0).clamp(0.0, 0.6);
        if severity <= 0.0 {
            continue;
        }
        if zone == FRONT && damage.steer_bias == 0.0 {
            damage.steer_bias = if hit.local_point.y >= 0.0 { 1.0 } else { -1.0 };
        }
        damage.zones[zone] = (damage.zones[zone] + severity).min(1.0);

        // Dent the skins around the hit (mesh space: +Z is the car's right).
        let point = Vec3::new(hit.local_point.x, 0.6, -hit.local_point.y);
        let dir = Vec3::new(hit.local_dir.x, -0.08, -hit.local_dir.y).normalize();
        let depth = ((hit.speed - 2.0) * 0.022).min(0.24);
        let radius = (0.45 + hit.speed * 0.03).min(1.1);
        for (mut skin, _) in &mut skins {
            let rest = std::mem::take(&mut skin.rest);
            body::dent(&rest, &mut skin.current, point, dir, depth, radius);
            skin.rest = rest;
            skin.dirty = true;
        }
        changed = true;

        // Hard hits shower sparks at the contact too.
        let world = s.pos + s.forward() * hit.local_point.x + s.left() * hit.local_point.y;
        let burst = (hit.speed * 1.5) as usize;
        emit_sparks(&mut sparks, &mut spark_q, world, s.vel * 0.3, burst.min(40));
    }

    for scrape in contacts.scrapes.drain(..) {
        let n = ((scrape.speed - 3.0) * 0.25).clamp(0.0, 4.0) as usize;
        emit_sparks(&mut sparks, &mut spark_q, scrape.point, -scrape.along * scrape.speed * 0.35, n);
    }

    // Re-upload dented meshes.
    for (mut skin, mesh) in &mut skins {
        if !skin.dirty {
            continue;
        }
        skin.dirty = false;
        if let Some(m) = meshes.get_mut(&mesh.0) {
            m.insert_attribute(Mesh::ATTRIBUTE_POSITION, skin.current.clone());
            m.compute_smooth_normals();
        }
    }

    if changed {
        let [f, r, _, _] = damage.zones;
        let mut lost = Vec::new();
        if f > 0.45 && !damage.front_bumper_off {
            damage.front_bumper_off = true;
            lost.push(Part::FrontBumper);
            popup.show("FRONT BUMPER GONE", RED);
        }
        if r > 0.45 && !damage.rear_bumper_off {
            damage.rear_bumper_off = true;
            lost.push(Part::RearBumper);
            popup.show("REAR BUMPER GONE", RED);
        }
        if f > 0.28 {
            damage.headlights_broken = true;
        }
        if r > 0.28 {
            damage.taillights_broken = true;
        }
        let mut rng = Rng::new((time.elapsed_secs() * 1000.0) as u32 + 1);
        for (part, global, mesh, mut mat, mut vis) in &mut parts {
            match part {
                Part::HeadLight if damage.headlights_broken => mat.0 = lights.broken.clone(),
                Part::TailLight if damage.taillights_broken => mat.0 = lights.broken.clone(),
                p if lost.contains(p) && *vis != Visibility::Hidden => {
                    // Swap the attached part for a loose copy that keeps the car's momentum.
                    *vis = Visibility::Hidden;
                    let fling = to3(s.vel, 0.0) * 0.85
                        + Vec3::new(rng.range(-2.0, 2.0), rng.range(1.5, 3.5), rng.range(-2.0, 2.0));
                    commands.spawn((
                        Mesh3d(mesh.0.clone()),
                        MeshMaterial3d(mat.0.clone()),
                        global.compute_transform(),
                        Debris { vel: fling, spin: Vec3::new(rng.range(-6.0, 6.0), rng.range(-4.0, 4.0), rng.range(-6.0, 6.0)) },
                    ));
                }
                _ => {}
            }
        }
        car.state.wear = damage.wear();
    }

    // A wrecked front end smokes.
    let f = damage.zones[FRONT];
    if f > 0.5 {
        damage.smoke_budget += (f - 0.45) * 30.0 * time.delta_secs();
        while damage.smoke_budget >= 1.0 {
            damage.smoke_budget -= 1.0;
            let hood = s.pos + s.forward() * 1.55;
            fx.queue_puff(to3(hood, 0.95), to3(s.vel * 0.5, 0.8), true);
        }
    }
}

fn emit_sparks(
    pool: &mut SparkPool,
    q: &mut Query<(&mut Spark, &mut Transform, &mut Visibility), Without<Part>>,
    at: Vec2,
    base_vel: Vec2,
    count: usize,
) {
    for _ in 0..count {
        let e = pool.pool[pool.next];
        pool.next = (pool.next + 1) % pool.pool.len();
        let jitter = Vec3::new(pool.rng.range(-3.0, 3.0), pool.rng.range(0.5, 4.0), pool.rng.range(-3.0, 3.0));
        let life = pool.rng.range(0.2, 0.55);
        if let Ok((mut spark, mut t, mut vis)) = q.get_mut(e) {
            *spark = Spark { vel: to3(base_vel, 0.0) + jitter, life };
            t.translation = to3(at, pool.rng.range(0.25, 0.6));
            *vis = Visibility::Visible;
        }
    }
}

pub fn update_sparks(time: Res<Time>, mut q: Query<(&mut Spark, &mut Transform, &mut Visibility)>) {
    let dt = time.delta_secs();
    for (mut spark, mut t, mut vis) in &mut q {
        if spark.life <= 0.0 {
            continue;
        }
        spark.life -= dt;
        if spark.life <= 0.0 {
            *vis = Visibility::Hidden;
            continue;
        }
        spark.vel.y -= 9.81 * dt;
        t.translation += spark.vel * dt;
        if t.translation.y < 0.03 {
            t.translation.y = 0.03;
            spark.vel.y = spark.vel.y.abs() * 0.35;
            spark.vel *= 0.7;
        }
        // Stretch along the direction of travel, like a streak.
        let v = spark.vel;
        let len = (v.length() * 0.018).clamp(0.04, 0.35);
        t.rotation = Quat::from_rotation_arc(Vec3::X, v.normalize_or(Vec3::X));
        let w = 0.025 * (spark.life / 0.55).clamp(0.3, 1.0);
        t.scale = Vec3::new(len, w, w);
    }
}

pub fn update_debris(time: Res<Time>, mut q: Query<(&mut Debris, &mut Transform)>) {
    let dt = time.delta_secs();
    for (mut d, mut t) in &mut q {
        if d.vel.length_squared() < 0.01 && d.spin.length_squared() < 0.01 {
            continue;
        }
        d.vel.y -= 9.81 * dt;
        t.translation += d.vel * dt;
        t.rotate(Quat::from_scaled_axis(d.spin * dt));
        if t.translation.y < 0.12 {
            t.translation.y = 0.12;
            d.vel.y = d.vel.y.abs() * 0.3;
            let slide = Vec3::new(d.vel.x, 0.0, d.vel.z) * (1.0 - (4.0 * dt).min(1.0));
            d.vel = Vec3::new(slide.x, d.vel.y, slide.z);
            d.spin *= 0.9;
            if d.vel.y < 0.4 {
                d.vel.y = 0.0;
                // Settle flat-ish once it stops tumbling.
                if d.vel.length() < 0.3 {
                    d.vel = Vec3::ZERO;
                    d.spin = Vec3::ZERO;
                }
            }
        }
    }
}

/// Full repair: new panels, bumpers and lights back on, handling restored.
#[allow(clippy::too_many_arguments)]
pub fn repair(
    commands: &mut Commands,
    damage: &mut Damage,
    car: &mut PlayerCar,
    lights: &LightMats,
    meshes: &mut Assets<Mesh>,
    skins: &mut Query<(&mut Deformable, &Mesh3d)>,
    parts: &mut Query<(&Part, &mut MeshMaterial3d<StandardMaterial>, &mut Visibility)>,
    debris: &Query<Entity, With<Debris>>,
) {
    *damage = Damage::default();
    car.state.wear = Wear::default();
    for (mut skin, mesh) in skins.iter_mut() {
        skin.current = skin.rest.clone();
        if let Some(m) = meshes.get_mut(&mesh.0) {
            m.insert_attribute(Mesh::ATTRIBUTE_POSITION, skin.current.clone());
            m.compute_smooth_normals();
        }
    }
    for (part, mut mat, mut vis) in parts.iter_mut() {
        *vis = Visibility::Inherited;
        match part {
            Part::HeadLight => mat.0 = lights.head.clone(),
            Part::TailLight => mat.0 = lights.tail.clone(),
            _ => {}
        }
    }
    for e in debris.iter() {
        commands.entity(e).despawn();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zones_follow_the_hit() {
        assert_eq!(Damage::zone_of(Vec2::new(2.2, 0.3)), FRONT);
        assert_eq!(Damage::zone_of(Vec2::new(-2.2, -0.3)), REAR);
        assert_eq!(Damage::zone_of(Vec2::new(0.0, 0.95)), LEFT);
        assert_eq!(Damage::zone_of(Vec2::new(0.3, -0.95)), RIGHT);
    }

    #[test]
    fn a_wrecked_front_end_pulls_and_loses_power() {
        let mut d = Damage::default();
        d.zones[FRONT] = 0.8;
        d.steer_bias = 1.0;
        let w = d.wear();
        assert!(w.power_loss > 0.3);
        assert!(w.steer_offset > 0.02, "no steering pull");
        assert!(w.grip_loss[0] > 0.0 && w.grip_loss[2] == 0.0);
        assert_eq!(Damage::default().wear().power_loss, 0.0);
    }

    #[test]
    fn worn_car_is_slower_and_pulls() {
        use crate::physics::{CarInput, CarParams, CarState};
        let p = CarParams::default();
        let mut fresh = CarState::new(Vec2::ZERO, 0.0);
        let mut wrecked = fresh;
        let mut d = Damage::default();
        d.zones[FRONT] = 1.0;
        d.steer_bias = -1.0;
        wrecked.wear = d.wear();
        for _ in 0..(6.0 * 120.0) as usize {
            let go = CarInput { throttle: 1.0, ..Default::default() };
            fresh.step(&p, &go, 1.0 / 120.0);
            wrecked.step(&p, &go, 1.0 / 120.0);
        }
        assert!(wrecked.speed() < fresh.speed() * 0.95, "damage cost no speed");
        assert!(wrecked.pos.y < fresh.pos.y - 1.0, "bent steering should pull right, drift {}", wrecked.pos.y);
    }
}
