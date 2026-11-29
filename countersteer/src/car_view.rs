//! The car you see: lofted, dentable body panels in clear-coated paint, a
//! glass greenhouse with a painted roof, detachable bumpers, lights that can
//! break, five-spoke wheels with brake discs and calipers, and a suspension
//! that rolls and pitches with the load on each tire. Also the ghost car.

use bevy::pbr::NotShadowCaster;
use bevy::prelude::*;

use crate::body;
use crate::looks::Looks;
use crate::physics::wrap_angle;
use crate::world::{to3, yaw_quat};
use crate::{GhostData, PlayerCar, Session, Tuning};

#[derive(Component)]
pub struct CarRoot;

/// The sprung part of the car: rolls and pitches.
#[derive(Component)]
pub struct CarBody;

/// A wheel's steering pivot.
#[derive(Component)]
pub struct Wheel {
    pub index: usize,
}

#[derive(Component)]
pub struct WheelSpin;

#[derive(Component)]
pub struct GhostRoot;

/// A panel that dents: the untouched positions and the current ones.
#[derive(Component)]
pub struct Deformable {
    pub rest: Vec<[f32; 3]>,
    pub current: Vec<[f32; 3]>,
    pub dirty: bool,
}

/// Pieces the damage model breaks or tears off.
#[derive(Component, Clone, Copy, PartialEq, Eq, Debug)]
pub enum Part {
    FrontBumper,
    RearBumper,
    HeadLight,
    TailLight,
}

#[derive(Resource)]
pub struct LightMats {
    pub head: Handle<StandardMaterial>,
    pub tail: Handle<StandardMaterial>,
    pub broken: Handle<StandardMaterial>,
}

/// Original paint schemes, cycled with P.
pub const PAINTS: [(&str, (f32, f32, f32)); 7] = [
    ("Ember orange", (0.95, 0.32, 0.05)),
    ("Glacier white", (0.9, 0.9, 0.88)),
    ("Midnight blue", (0.04, 0.09, 0.28)),
    ("Racing green", (0.04, 0.2, 0.1)),
    ("Gunmetal", (0.2, 0.21, 0.23)),
    ("Signal yellow", (0.95, 0.75, 0.05)),
    ("Deep red", (0.45, 0.02, 0.03)),
];

#[derive(Resource)]
pub struct Paint {
    pub material: Handle<StandardMaterial>,
    pub index: usize,
}

pub fn paint_color(index: usize) -> Color {
    let (_, (r, g, b)) = PAINTS[index % PAINTS.len()];
    Color::srgb(r, g, b)
}

pub fn spawn_cars(
    mut commands: Commands,
    mut meshes: ResMut<Assets<Mesh>>,
    mut materials: ResMut<Assets<StandardMaterial>>,
    tuning: Res<Tuning>,
    looks: Res<Looks>,
) {
    // Soft darkening under the car, so it sits on the road.
    let blob = meshes.add(Plane3d::default().mesh().size(5.2, 2.7));
    let blob_mat = materials.add(StandardMaterial {
        base_color: Color::srgba(0.0, 0.0, 0.0, 0.7),
        base_color_texture: Some(looks.blob.clone()),
        alpha_mode: AlphaMode::Blend,
        unlit: true,
        depth_bias: 6.0,
        ..default()
    });
    let paint = materials.add(StandardMaterial {
        base_color: paint_color(0),
        metallic: 0.0,
        perceptual_roughness: 0.4,
        clearcoat: 1.0,
        clearcoat_perceptual_roughness: 0.05,
        reflectance: 0.3,
        ..default()
    });
    commands.insert_resource(Paint { material: paint.clone(), index: 0 });

    let glass = materials.add(StandardMaterial {
        base_color: Color::srgb(0.03, 0.04, 0.05),
        metallic: 0.0,
        perceptual_roughness: 0.03,
        reflectance: 0.9,
        ..default()
    });
    let trim = materials.add(StandardMaterial { base_color: Color::srgb(0.05, 0.05, 0.055), perceptual_roughness: 0.55, ..default() });
    let chrome = materials.add(StandardMaterial { base_color: Color::srgb(0.8, 0.8, 0.82), metallic: 1.0, perceptual_roughness: 0.15, ..default() });
    let head = materials.add(StandardMaterial {
        base_color: Color::srgb(0.95, 0.95, 1.0),
        emissive: LinearRgba::rgb(14.0, 14.0, 12.0),
        ..default()
    });
    let tail = materials.add(StandardMaterial {
        base_color: Color::srgb(0.5, 0.02, 0.02),
        emissive: LinearRgba::rgb(9.0, 0.3, 0.2),
        ..default()
    });
    let broken = materials.add(StandardMaterial { base_color: Color::srgb(0.08, 0.08, 0.08), perceptual_roughness: 0.9, ..default() });
    commands.insert_resource(LightMats { head: head.clone(), tail: tail.clone(), broken });

    let rubber = materials.add(StandardMaterial { base_color: Color::srgb(0.035, 0.035, 0.035), perceptual_roughness: 0.92, ..default() });
    let rim_mat = materials.add(StandardMaterial { base_color: Color::srgb(0.62, 0.63, 0.66), metallic: 0.9, perceptual_roughness: 0.28, ..default() });
    let disc_mat = materials.add(StandardMaterial { base_color: Color::srgb(0.35, 0.34, 0.33), metallic: 0.8, perceptual_roughness: 0.45, ..default() });
    let caliper_mat = materials.add(StandardMaterial { base_color: Color::srgb(0.75, 0.08, 0.05), perceptual_roughness: 0.4, ..default() });

    let p = tuning.params;
    let skin = |mesh: Mesh, meshes: &mut Assets<Mesh>| {
        let rest = body::positions(&mesh);
        (Mesh3d(meshes.add(mesh)), Deformable { current: rest.clone(), rest, dirty: false })
    };
    let (body_mesh, body_def) = skin(body::body_mesh(), &mut meshes);
    let (cabin_mesh, cabin_def) = skin(body::cabin_mesh(), &mut meshes);
    let (roof_mesh, roof_def) = skin(body::roof_mesh(), &mut meshes);

    let mut cube = |x: f32, y: f32, z: f32| meshes.add(Cuboid::new(x, y, z));
    let nose_slope = Quat::from_rotation_z(-0.6);
    // (mesh, material, transform, part)
    let details: Vec<(Handle<Mesh>, Handle<StandardMaterial>, Transform, Option<Part>)> = vec![
        (cube(0.3, 0.17, 1.74), trim.clone(), Transform::from_xyz(2.06, 0.33, 0.0), Some(Part::FrontBumper)),
        (cube(0.28, 0.2, 1.76), trim.clone(), Transform::from_xyz(-2.09, 0.39, 0.0), Some(Part::RearBumper)),
        (cube(0.05, 0.13, 0.86), trim.clone(), Transform::from_xyz(2.17, 0.5, 0.0), None),
        (cube(0.16, 0.06, 0.42), head.clone(), Transform::from_xyz(2.06, 0.66, 0.6).with_rotation(nose_slope), Some(Part::HeadLight)),
        (cube(0.16, 0.06, 0.42), head.clone(), Transform::from_xyz(2.06, 0.66, -0.6).with_rotation(nose_slope), Some(Part::HeadLight)),
        (cube(0.05, 0.09, 0.52), tail.clone(), Transform::from_xyz(-2.19, 0.7, 0.56), Some(Part::TailLight)),
        (cube(0.05, 0.09, 0.52), tail.clone(), Transform::from_xyz(-2.19, 0.7, -0.56), Some(Part::TailLight)),
        (cube(0.1, 0.08, 0.15), paint.clone(), Transform::from_xyz(0.66, 0.99, 0.9), None),
        (cube(0.1, 0.08, 0.15), paint.clone(), Transform::from_xyz(0.66, 0.99, -0.9), None),
        (cube(0.32, 0.035, 1.5), paint.clone(), Transform::from_xyz(-1.98, 0.93, 0.0).with_rotation(Quat::from_rotation_z(0.12)), None),
    ];
    let exhaust = meshes.add(Cylinder::new(0.045, 0.22));
    let tire = meshes.add(Cylinder::new(p.wheel_radius, 0.245));
    let rim = meshes.add(Cylinder::new(p.wheel_radius * 0.72, 0.25));
    let spoke = meshes.add(Cuboid::new(p.wheel_radius * 0.68, 0.055, 0.04));
    let hub = meshes.add(Cylinder::new(0.05, 0.27));
    let disc = meshes.add(Cylinder::new(p.wheel_radius * 0.62, 0.03));
    let caliper = meshes.add(Cuboid::new(0.16, 0.09, 0.07));

    // FL, FR, RL, RR; the car's left is -Z.
    let mounts: Vec<Vec3> = p.wheel_mounts().iter().map(|m| Vec3::new(m.x, p.wheel_radius, -m.y)).collect();
    let axle = Quat::from_rotation_x(std::f32::consts::FRAC_PI_2);

    commands
        .spawn((CarRoot, Transform::default(), Visibility::default()))
        .with_children(|root| {
            root.spawn((Mesh3d(blob), MeshMaterial3d(blob_mat), Transform::from_xyz(0.0, 0.045, 0.0), NotShadowCaster));
            root.spawn((CarBody, Transform::default(), Visibility::default())).with_children(|b| {
                b.spawn((body_mesh, MeshMaterial3d(paint.clone()), body_def));
                b.spawn((cabin_mesh, MeshMaterial3d(glass.clone()), cabin_def));
                b.spawn((roof_mesh, MeshMaterial3d(paint.clone()), roof_def));
                for (mesh, mat, t, part) in &details {
                    let mut e = b.spawn((Mesh3d(mesh.clone()), MeshMaterial3d(mat.clone()), *t, Visibility::Inherited));
                    if let Some(part) = part {
                        e.insert(*part);
                    }
                }
                for z in [0.45, 0.6] {
                    b.spawn((
                        Mesh3d(exhaust.clone()),
                        MeshMaterial3d(chrome.clone()),
                        Transform::from_xyz(-2.16, 0.3, z).with_rotation(Quat::from_rotation_z(std::f32::consts::FRAC_PI_2)),
                    ));
                }
            });
            for (index, at) in mounts.iter().enumerate() {
                // Outer face of the wheel is away from the car's centre.
                let out = at.z.signum();
                root.spawn((Wheel { index }, Transform::from_translation(*at), Visibility::default())).with_children(|pivot| {
                    pivot.spawn((
                        Mesh3d(caliper.clone()),
                        MeshMaterial3d(caliper_mat.clone()),
                        Transform::from_xyz(-0.12, 0.1, out * 0.06),
                    ));
                    pivot.spawn((WheelSpin, Transform::default(), Visibility::default())).with_children(|spin| {
                        spin.spawn((Mesh3d(tire.clone()), MeshMaterial3d(rubber.clone()), Transform::from_rotation(axle)));
                        spin.spawn((Mesh3d(rim.clone()), MeshMaterial3d(disc_mat.clone()), Transform::from_rotation(axle).with_scale(Vec3::new(1.0, 0.96, 1.0))));
                        spin.spawn((Mesh3d(disc.clone()), MeshMaterial3d(disc_mat.clone()), Transform::from_xyz(0.0, 0.0, -out * 0.02).with_rotation(axle)));
                        spin.spawn((Mesh3d(hub.clone()), MeshMaterial3d(rim_mat.clone()), Transform::from_xyz(0.0, 0.0, out * 0.01).with_rotation(axle)));
                        for k in 0..5 {
                            let a = k as f32 * std::f32::consts::TAU / 5.0;
                            let dir = Vec3::new(a.cos(), a.sin(), 0.0);
                            spin.spawn((
                                Mesh3d(spoke.clone()),
                                MeshMaterial3d(rim_mat.clone()),
                                Transform::from_translation(dir * p.wheel_radius * 0.36 + Vec3::Z * out * 0.115).with_rotation(Quat::from_rotation_z(a)),
                            ));
                        }
                    });
                });
            }
        });

    // Ghost: the same silhouette, see-through and shadowless.
    let ghost_mat = materials.add(StandardMaterial {
        base_color: Color::srgba(0.45, 0.85, 1.0, 0.22),
        emissive: LinearRgba::rgb(0.15, 0.45, 0.8),
        alpha_mode: AlphaMode::Blend,
        unlit: true,
        ..default()
    });
    let ghost_body = meshes.add(body::body_mesh());
    let ghost_cabin = meshes.add(body::cabin_mesh());
    commands
        .spawn((GhostRoot, Transform::default(), Visibility::Hidden))
        .with_children(|g| {
            g.spawn((Mesh3d(ghost_body), MeshMaterial3d(ghost_mat.clone()), NotShadowCaster));
            g.spawn((Mesh3d(ghost_cabin), MeshMaterial3d(ghost_mat.clone()), NotShadowCaster));
            for at in &mounts {
                g.spawn((Mesh3d(tire.clone()), MeshMaterial3d(ghost_mat.clone()), Transform::from_translation(*at).with_rotation(axle), NotShadowCaster));
            }
        });
}

/// Car pose between the last two physics steps, for smooth rendering.
pub fn visual_pose(car: &PlayerCar, alpha: f32) -> (Vec2, f32) {
    let pos = car.prev.pos.lerp(car.state.pos, alpha);
    let yaw = car.prev.yaw + wrap_angle(car.state.yaw - car.prev.yaw) * alpha;
    (pos, yaw)
}

pub fn sync_car(
    car: Res<PlayerCar>,
    tuning: Res<Tuning>,
    fixed: Res<Time<Fixed>>,
    mut root: Query<&mut Transform, (With<CarRoot>, Without<CarBody>, Without<Wheel>, Without<WheelSpin>)>,
    mut body: Query<&mut Transform, (With<CarBody>, Without<CarRoot>, Without<Wheel>, Without<WheelSpin>)>,
    mut wheels: Query<(&Wheel, &mut Transform, &Children), (Without<CarRoot>, Without<CarBody>, Without<WheelSpin>)>,
    mut spins: Query<&mut Transform, (With<WheelSpin>, Without<CarRoot>, Without<CarBody>, Without<Wheel>)>,
) {
    let (pos, yaw) = visual_pose(&car, fixed.overstep_fraction());
    let s = &car.state;
    if let Ok(mut t) = root.single_mut() {
        t.translation = to3(pos, 0.0);
        t.rotation = yaw_quat(yaw);
    }
    if let Ok(mut t) = body.single_mut() {
        // Body rides on the suspension: roll and pitch from each corner's travel.
        let c = |i: usize| s.wheels[i].compression;
        let p = &tuning.params;
        let roll = ((c(1) + c(3)) - (c(0) + c(2))) * 0.5 / p.track_width * 1.6;
        let pitch = ((c(2) + c(3)) - (c(0) + c(1))) * 0.5 / p.wheelbase * 1.6;
        t.rotation = Quat::from_rotation_x(roll) * Quat::from_rotation_z(pitch);
        t.translation.y = -(c(0) + c(1) + c(2) + c(3)) * 0.25;
    }
    for (wheel, mut t, children) in &mut wheels {
        let w = &s.wheels[wheel.index];
        t.rotation = Quat::from_rotation_y(w.steer);
        for i in 0..children.len() {
            if let Ok(mut st) = spins.get_mut(children[i]) {
                st.rotation = Quat::from_rotation_z(-w.spin);
            }
        }
    }
}

pub fn sync_ghost(
    ghost: Res<GhostData>,
    session: Res<Session>,
    mut q: Query<(&mut Transform, &mut Visibility), With<GhostRoot>>,
) {
    let Ok((mut t, mut vis)) = q.single_mut() else { return };
    let Some(best) = ghost.best.as_ref().filter(|b| !b.is_empty() && session.racing) else {
        *vis = Visibility::Hidden;
        return;
    };
    let f = session.lap_time * GhostData::RATE;
    let i = f.floor() as usize;
    if i + 1 >= best.len() {
        *vis = Visibility::Hidden;
        return;
    }
    let a = f.fract();
    let (p0, y0) = best[i];
    let (p1, y1) = best[i + 1];
    t.translation = to3(p0.lerp(p1, a), 0.0);
    t.rotation = yaw_quat(y0 + wrap_angle(y1 - y0) * a);
    *vis = Visibility::Visible;
}
