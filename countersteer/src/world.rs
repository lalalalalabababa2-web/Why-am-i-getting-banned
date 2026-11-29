//! Builds the scene from the track: textured road with a bump map, curbs and
//! painted lines, run-off, concrete walls, the start line, clip-zone posts,
//! rolling terrain and trees. Every shape and texture is generated here; the
//! game ships no art files.

use bevy::asset::RenderAssetUsages;
use bevy::pbr::{CascadeShadowConfigBuilder, NotShadowCaster, light_consts::lux};
use bevy::prelude::*;
use bevy::render::mesh::{Indices, PrimitiveTopology};

use crate::looks::{Looks, SUN_TRAVEL, terrain_noise};
use crate::quality::Quality;
use crate::track::{SAMPLE_SPACING, Track};

/// Horizon haze colour (also the fog colour).
pub const SKY: Color = Color::srgb(0.66, 0.74, 0.84);
const ROAD_Y: f32 = 0.02;
/// Metres per texture repeat on the road and walls.
const TILE: f32 = 4.0;

#[derive(Resource)]
pub struct Course(pub Track);

/// Marker post at a clip zone's apex.
#[derive(Component)]
pub struct ClipPost;

/// The glowing disc at a clip zone; flashes when clipped.
#[derive(Component)]
pub struct ClipRing {
    pub zone: usize,
    pub flash: f32,
}

/// Planar (x, y) to Bevy world space: y on the ground maps to -z.
pub fn to3(p: Vec2, h: f32) -> Vec3 {
    Vec3::new(p.x, h, -p.y)
}

/// Planar heading to a Bevy rotation about +Y (model forward is +X).
pub fn yaw_quat(yaw: f32) -> Quat {
    Quat::from_rotation_y(yaw)
}

fn track_center(track: &Track) -> Vec2 {
    let (min, max) = track.center.iter().fold((Vec2::MAX, Vec2::MIN), |(lo, hi), p| (lo.min(*p), hi.max(*p)));
    (min + max) * 0.5
}

/// Ground height: flat around the circuit, rolling hills toward the horizon.
pub fn terrain_height(track_mid: Vec2, p: Vec2) -> f32 {
    let r = p.distance(track_mid);
    let t = ((r - 330.0) / 380.0).clamp(0.0, 1.0);
    let rise = t * t * (3.0 - 2.0 * t);
    -0.03 + rise * (12.0 + 70.0 * terrain_noise(p.x / 1800.0, p.y / 1800.0))
}

pub fn setup_world(
    mut commands: Commands,
    course: Res<Course>,
    looks: Res<Looks>,
    quality: Res<Quality>,
    mut meshes: ResMut<Assets<Mesh>>,
    mut materials: ResMut<Assets<StandardMaterial>>,
) {
    let track = &course.0;
    let hw = track.half_width;
    let wall = track.wall_offset();
    let mid = track_center(track);

    // Real-strength sunlight; the camera's exposure is set for a sunny day.
    commands.spawn((
        DirectionalLight { color: Color::srgb(1.0, 0.95, 0.88), illuminance: lux::RAW_SUNLIGHT * 0.85, shadows_enabled: true, ..default() },
        Transform::default().looking_to(SUN_TRAVEL, Vec3::Y),
        CascadeShadowConfigBuilder { first_cascade_far_bound: 16.0, maximum_distance: 160.0, ..default() }.build(),
    ));
    commands.insert_resource(AmbientLight { color: Color::srgb(0.7, 0.8, 1.0), brightness: 600.0, ..default() });
    commands.insert_resource(ClearColor(SKY));

    // Terrain.
    commands.spawn((
        Mesh3d(meshes.add(terrain_mesh(mid, quality.terrain_cells()))),
        MeshMaterial3d(materials.add(StandardMaterial {
            base_color_texture: Some(looks.grass.clone()),
            perceptual_roughness: 0.95,
            reflectance: 0.3,
            ..default()
        })),
    ));

    let textured = |materials: &mut Assets<StandardMaterial>, tex: &Handle<Image>, tint: Color, rough: f32| {
        materials.add(StandardMaterial {
            base_color: tint,
            base_color_texture: Some(tex.clone()),
            perceptual_roughness: rough,
            cull_mode: None,
            ..default()
        })
    };

    // Road: albedo, bump and roughness maps.
    let mut road = ribbon(track, hw, -hw, ROAD_Y, |_| true, |_| [1.0; 4]);
    road.generate_tangents().expect("road mesh has normals, uvs and indices");
    commands.spawn((
        Mesh3d(meshes.add(road)),
        MeshMaterial3d(materials.add(StandardMaterial {
            base_color_texture: Some(looks.asphalt.clone()),
            normal_map_texture: Some(looks.asphalt_normal.clone()),
            metallic_roughness_texture: Some(looks.asphalt_rough.clone()),
            perceptual_roughness: 1.0,
            metallic: 0.0,
            reflectance: 0.35,
            ..default()
        })),
    ));

    // Run-off: weathered concrete.
    let runoff = textured(&mut materials, &looks.concrete, Color::srgb(0.62, 0.6, 0.56), 0.95);
    for (a, b) in [(wall, hw), (-hw, -wall)] {
        commands.spawn((Mesh3d(meshes.add(ribbon(track, a, b, 0.0, |_| true, |_| [1.0; 4]))), MeshMaterial3d(runoff.clone())));
    }

    // Paint: edge lines, centre dashes and curbs share a grainy painted look.
    let painted = textured(&mut materials, &looks.concrete, Color::srgb(1.4, 1.4, 1.4), 0.7);
    let line = [0.9, 0.9, 0.87, 1.0];
    for side in [1.0, -1.0] {
        let edge = side * (hw - 0.45);
        commands.spawn((
            Mesh3d(meshes.add(ribbon(track, edge + 0.14, edge - 0.14, ROAD_Y + 0.005, |_| true, |_| line))),
            MeshMaterial3d(painted.clone()),
        ));
    }
    commands.spawn((
        Mesh3d(meshes.add(ribbon(track, 0.11, -0.11, ROAD_Y + 0.005, |i| i % 5 < 2, |_| [0.9, 0.78, 0.3, 1.0]))),
        MeshMaterial3d(painted.clone()),
    ));
    let n = track.len();
    let curb_here = move |track: &Track, i: usize| (0..4).any(|d| track.curvature[(i + n + d - 2) % n].abs() > 1.0 / 140.0);
    for side in [1.0f32, -1.0] {
        let (a, b) = if side > 0.0 { (hw + 1.1, hw - 0.05) } else { (-hw + 0.05, -hw - 1.1) };
        commands.spawn((
            Mesh3d(meshes.add(ribbon(
                track,
                a,
                b,
                ROAD_Y + 0.012,
                |i| curb_here(track, i) && track.curvature[i].signum() == side,
                |i| if (i / 2) % 2 == 0 { [0.72, 0.1, 0.08, 1.0] } else { [0.85, 0.85, 0.83, 1.0] },
            ))),
            MeshMaterial3d(painted.clone()),
        ));
    }
    commands.spawn((Mesh3d(meshes.add(checker_line(track))), MeshMaterial3d(painted.clone())));

    // Walls: concrete barriers with a painted top rail.
    let concrete = materials.add(StandardMaterial {
        base_color: Color::srgb(0.95, 0.95, 0.93),
        base_color_texture: Some(looks.concrete.clone()),
        perceptual_roughness: 0.9,
        cull_mode: None,
        double_sided: true,
        ..default()
    });
    let rail = materials.add(StandardMaterial {
        base_color: Color::srgb(0.16, 0.3, 0.55),
        perceptual_roughness: 0.55,
        cull_mode: None,
        double_sided: true,
        ..default()
    });
    for side in [1.0, -1.0] {
        commands.spawn((Mesh3d(meshes.add(wall_mesh(track, side * wall, 0.0, 0.85))), MeshMaterial3d(concrete.clone())));
        commands.spawn((Mesh3d(meshes.add(wall_mesh(track, side * wall, 0.85, 1.05))), MeshMaterial3d(rail.clone())));
    }

    // Clip zones: an emissive post and a ring on the ground.
    let post_mesh = meshes.add(Cylinder::new(0.22, 2.4));
    let ring_mesh = meshes.add(Annulus::new(3.6, 4.0).mesh().resolution(48));
    let post_mat = materials.add(StandardMaterial {
        base_color: Color::srgb(1.0, 0.5, 0.1),
        emissive: LinearRgba::rgb(8.0, 3.0, 0.4),
        ..default()
    });
    for (zone, clip) in track.clips.iter().enumerate() {
        commands.spawn((Mesh3d(post_mesh.clone()), MeshMaterial3d(post_mat.clone()), Transform::from_translation(to3(clip.pos, 1.2)), ClipPost));
        commands.spawn((
            Mesh3d(ring_mesh.clone()),
            MeshMaterial3d(materials.add(StandardMaterial {
                base_color: Color::srgba(1.0, 0.55, 0.15, 0.45),
                alpha_mode: AlphaMode::Blend,
                unlit: true,
                ..default()
            })),
            Transform::from_translation(to3(clip.pos, ROAD_Y + 0.03)).with_rotation(Quat::from_rotation_x(-std::f32::consts::FRAC_PI_2)),
            NotShadowCaster,
            ClipRing { zone, flash: 0.0 },
        ));
    }

    spawn_scenery(&mut commands, track, mid, quality.trees(), &looks, &mut meshes, &mut materials);
}

/// A flat strip between two lateral offsets (`left` > `right`), optionally only
/// over some segments, with per-segment vertex colours and world-scaled UVs.
fn ribbon(track: &Track, left: f32, right: f32, y: f32, include: impl Fn(usize) -> bool, color: impl Fn(usize) -> [f32; 4]) -> Mesh {
    let n = track.len();
    let mut pos = Vec::new();
    let mut uv = Vec::new();
    let mut col = Vec::new();
    let mut idx = Vec::new();
    for i in 0..n {
        if !include(i) {
            continue;
        }
        let base = pos.len() as u32;
        for k in [i, i + 1] {
            let w = k % n;
            let v = k as f32 * SAMPLE_SPACING / TILE;
            pos.push(to3(track.center[w] + track.normal[w] * left, y).to_array());
            pos.push(to3(track.center[w] + track.normal[w] * right, y).to_array());
            uv.push([left / TILE, v]);
            uv.push([right / TILE, v]);
        }
        let c = color(i);
        col.extend([c; 4]);
        // l_i, r_i, l_j, r_j  ->  (l_i, r_i, l_j), (r_i, r_j, l_j): faces up.
        idx.extend([base, base + 1, base + 2, base + 1, base + 3, base + 2]);
    }
    let count = pos.len();
    Mesh::new(PrimitiveTopology::TriangleList, RenderAssetUsages::default())
        .with_inserted_attribute(Mesh::ATTRIBUTE_POSITION, pos)
        .with_inserted_attribute(Mesh::ATTRIBUTE_NORMAL, vec![[0.0, 1.0, 0.0]; count])
        .with_inserted_attribute(Mesh::ATTRIBUTE_UV_0, uv)
        .with_inserted_attribute(Mesh::ATTRIBUTE_COLOR, col)
        .with_inserted_indices(Indices::U32(idx))
}

/// A vertical band at a lateral offset, from `y0` to `y1`, facing the road.
fn wall_mesh(track: &Track, offset: f32, y0: f32, y1: f32) -> Mesh {
    let n = track.len();
    let mut pos = Vec::new();
    let mut nor = Vec::new();
    let mut uv = Vec::new();
    for k in 0..=n {
        let i = k % n;
        let p = track.center[i] + track.normal[i] * offset;
        let facing = to3(-track.normal[i] * offset.signum(), 0.0);
        let u = k as f32 * SAMPLE_SPACING / TILE;
        pos.push(to3(p, y0).to_array());
        pos.push(to3(p, y1).to_array());
        nor.extend([facing.to_array(); 2]);
        uv.push([u, y0 / TILE]);
        uv.push([u, y1 / TILE]);
    }
    let mut idx = Vec::new();
    for k in 0..n as u32 {
        let (b0, t0, b1, t1) = (k * 2, k * 2 + 1, k * 2 + 2, k * 2 + 3);
        idx.extend([b0, b1, t0, t0, b1, t1]);
    }
    Mesh::new(PrimitiveTopology::TriangleList, RenderAssetUsages::default())
        .with_inserted_attribute(Mesh::ATTRIBUTE_POSITION, pos)
        .with_inserted_attribute(Mesh::ATTRIBUTE_NORMAL, nor)
        .with_inserted_attribute(Mesh::ATTRIBUTE_UV_0, uv)
        .with_inserted_indices(Indices::U32(idx))
}

/// Two rows of black and white squares across the road at sample 0.
fn checker_line(track: &Track) -> Mesh {
    let c = track.center[0];
    let t = track.tangent[0];
    let nrm = track.normal[0];
    let size = 1.0;
    let cols = (track.half_width * 2.0 / size) as i32;
    let mut pos = Vec::new();
    let mut col = Vec::new();
    let mut uv = Vec::new();
    let mut idx = Vec::new();
    for row in 0..2 {
        for k in 0..cols {
            let lat = track.half_width - k as f32 * size;
            let along = row as f32 * size - size;
            let corner = |dl: f32, da: f32| to3(c + nrm * (lat - dl) + t * (along + da), ROAD_Y + 0.01).to_array();
            let base = pos.len() as u32;
            pos.extend([corner(0.0, 0.0), corner(size, 0.0), corner(0.0, size), corner(size, size)]);
            uv.extend([[0.0, 0.0], [0.25, 0.0], [0.0, 0.25], [0.25, 0.25]]);
            let shade = if (row + k) % 2 == 0 { 0.04 } else { 0.8 };
            col.extend([[shade, shade, shade, 1.0]; 4]);
            idx.extend([base, base + 1, base + 2, base + 1, base + 3, base + 2]);
        }
    }
    let count = pos.len();
    Mesh::new(PrimitiveTopology::TriangleList, RenderAssetUsages::default())
        .with_inserted_attribute(Mesh::ATTRIBUTE_POSITION, pos)
        .with_inserted_attribute(Mesh::ATTRIBUTE_NORMAL, vec![[0.0, 1.0, 0.0]; count])
        .with_inserted_attribute(Mesh::ATTRIBUTE_UV_0, uv)
        .with_inserted_attribute(Mesh::ATTRIBUTE_COLOR, col)
        .with_inserted_indices(Indices::U32(idx))
}

/// A square grid of ground around the circuit, with hills toward the edge.
fn terrain_mesh(mid: Vec2, cells: u32) -> Mesh {
    let size = 2600.0;
    let step = size / cells as f32;
    let mut pos = Vec::new();
    let mut uv = Vec::new();
    for j in 0..=cells {
        for i in 0..=cells {
            let p = mid + Vec2::new(i as f32 * step - size * 0.5, j as f32 * step - size * 0.5);
            pos.push(to3(p, terrain_height(mid, p)).to_array());
            uv.push([p.x / 9.0, p.y / 9.0]);
        }
    }
    let row = cells + 1;
    let mut idx = Vec::new();
    for j in 0..cells {
        for i in 0..cells {
            let a = j * row + i;
            let (b, c, d) = (a + 1, a + row, a + row + 1);
            // Planar +y is Bevy -z, so this winding faces up.
            idx.extend([a, b, c, b, d, c]);
        }
    }
    let mut mesh = Mesh::new(PrimitiveTopology::TriangleList, RenderAssetUsages::default())
        .with_inserted_attribute(Mesh::ATTRIBUTE_POSITION, pos)
        .with_inserted_attribute(Mesh::ATTRIBUTE_UV_0, uv)
        .with_inserted_indices(Indices::U32(idx));
    mesh.compute_smooth_normals();
    mesh
}

/// Tiny deterministic RNG so the scenery is the same every run.
pub struct Rng(u32);

impl Rng {
    pub fn new(seed: u32) -> Self {
        Self(seed.max(1))
    }
    pub fn next_f32(&mut self) -> f32 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 17;
        self.0 ^= self.0 << 5;
        (self.0 >> 8) as f32 / (1u32 << 24) as f32
    }
    pub fn range(&mut self, lo: f32, hi: f32) -> f32 {
        lo + (hi - lo) * self.next_f32()
    }
}

fn spawn_scenery(
    commands: &mut Commands,
    track: &Track,
    mid: Vec2,
    trees: usize,
    looks: &Looks,
    meshes: &mut Assets<Mesh>,
    materials: &mut Assets<StandardMaterial>,
) {
    let mut rng = Rng::new(0xC0FFEE);
    let wall = track.wall_offset();
    let (min, max) = track.center.iter().fold((Vec2::MAX, Vec2::MIN), |(lo, hi), p| (lo.min(*p), hi.max(*p)));

    let trunk = meshes.add(Cylinder::new(0.2, 3.0));
    let tiers = [
        meshes.add(Cone { radius: 2.4, height: 3.4 }),
        meshes.add(Cone { radius: 1.9, height: 3.0 }),
        meshes.add(Cone { radius: 1.3, height: 2.6 }),
    ];
    let lump = meshes.add(Sphere::new(1.0).mesh().ico(2).expect("icosphere"));
    let bark = materials.add(StandardMaterial { base_color: Color::srgb(0.27, 0.2, 0.14), perceptual_roughness: 0.95, ..default() });
    let needles: Vec<_> = [(0.09, 0.2, 0.1), (0.11, 0.24, 0.12), (0.08, 0.17, 0.1)]
        .iter()
        .map(|&(r, g, b)| materials.add(StandardMaterial { base_color: Color::srgb(r, g, b), perceptual_roughness: 0.9, ..default() }))
        .collect();
    let leaves: Vec<_> = [(0.18, 0.3, 0.1), (0.22, 0.34, 0.12), (0.15, 0.26, 0.09), (0.28, 0.33, 0.12)]
        .iter()
        .map(|&(r, g, b)| materials.add(StandardMaterial { base_color: Color::srgb(r, g, b), perceptual_roughness: 0.85, ..default() }))
        .collect();

    let mut placed = 0;
    let mut tries = 0;
    while placed < trees && tries < 9000 {
        tries += 1;
        let p = Vec2::new(rng.range(min.x - 180.0, max.x + 180.0), rng.range(min.y - 180.0, max.y + 180.0));
        if track.project_global(p).lateral.abs() < wall + 8.0 {
            continue;
        }
        // Thin out the infield a little so the circuit stays visible.
        let inside = p.x > min.x && p.x < max.x && p.y > min.y && p.y < max.y;
        if inside && rng.next_f32() < 0.45 {
            continue;
        }
        let scale = rng.range(0.75, 1.45);
        let turn = Quat::from_rotation_y(rng.range(0.0, std::f32::consts::TAU));
        let ground = terrain_height(mid, p);
        let pine = rng.next_f32() < 0.45;
        let at = Transform::from_translation(to3(p, ground)).with_scale(Vec3::splat(scale)).with_rotation(turn);
        if pine {
            let mat = needles[(rng.next_f32() * needles.len() as f32) as usize % needles.len()].clone();
            commands.spawn((at, Visibility::default())).with_children(|t| {
                t.spawn((Mesh3d(trunk.clone()), MeshMaterial3d(bark.clone()), Transform::from_xyz(0.0, 1.5, 0.0)));
                for (y, tier) in [(3.4, 0usize), (5.2, 1), (6.8, 2)] {
                    t.spawn((Mesh3d(tiers[tier].clone()), MeshMaterial3d(mat.clone()), Transform::from_xyz(0.0, y, 0.0)));
                }
            });
        } else {
            let mat = leaves[(rng.next_f32() * leaves.len() as f32) as usize % leaves.len()].clone();
            let lumps: Vec<(Vec3, Vec3)> = (0..5)
                .map(|_| {
                    let at = Vec3::new(rng.range(-1.2, 1.2), rng.range(3.6, 5.4), rng.range(-1.2, 1.2));
                    let size = Vec3::new(rng.range(1.4, 2.1), rng.range(1.2, 1.7), rng.range(1.4, 2.1));
                    (at, size)
                })
                .collect();
            commands.spawn((at, Visibility::default())).with_children(|t| {
                t.spawn((Mesh3d(trunk.clone()), MeshMaterial3d(bark.clone()), Transform::from_xyz(0.0, 1.5, 0.0)));
                for (pos, size) in lumps {
                    t.spawn((Mesh3d(lump.clone()), MeshMaterial3d(mat.clone()), Transform::from_translation(pos).with_scale(size)));
                }
            });
        }
        placed += 1;
    }

    // Tire stacks just outside the walls on the tightest corners.
    let tire = meshes.add(Torus::new(0.22, 0.48));
    let rubber = materials.add(StandardMaterial { base_color: Color::srgb(0.04, 0.04, 0.045), perceptual_roughness: 0.95, ..default() });
    for clip in &track.clips {
        let side = -track.curvature[clip.idx].signum();
        for k in -6i32..=6 {
            let i = track.wrap(clip.idx as isize + k as isize * 2);
            let p = track.center[i] + track.normal[i] * side * (wall + 0.7);
            for h in 0..3 {
                commands.spawn((Mesh3d(tire.clone()), MeshMaterial3d(rubber.clone()), Transform::from_translation(to3(p, 0.12 + h as f32 * 0.24))));
            }
        }
    }

    // Grandstand beside the start straight, outside the loop.
    let start = 12usize;
    let base = track.center[start] + track.normal[start] * -(wall + 9.0);
    let heading = track.heading(start);
    let seat = materials.add(StandardMaterial {
        base_color: Color::srgb(0.8, 0.8, 0.78),
        base_color_texture: Some(looks.concrete.clone()),
        perceptual_roughness: 0.9,
        ..default()
    });
    let roof = materials.add(StandardMaterial { base_color: Color::srgb(0.75, 0.76, 0.78), metallic: 0.7, perceptual_roughness: 0.4, ..default() });
    commands
        .spawn((Transform::from_translation(to3(base, 0.0)).with_rotation(yaw_quat(heading)), Visibility::default()))
        .with_children(|g| {
            for step in 0..6 {
                let h = 0.6 + step as f32 * 0.7;
                g.spawn((Mesh3d(meshes.add(Cuboid::new(48.0, h * 2.0, 2.0))), MeshMaterial3d(seat.clone()), Transform::from_xyz(0.0, h, step as f32 * 2.0)));
            }
            g.spawn((Mesh3d(meshes.add(Cuboid::new(50.0, 0.25, 14.0))), MeshMaterial3d(roof.clone()), Transform::from_xyz(0.0, 8.0, 5.0)));
            for x in [-24.0, -8.0, 8.0, 24.0] {
                g.spawn((Mesh3d(meshes.add(Cuboid::new(0.35, 8.0, 0.35))), MeshMaterial3d(roof.clone()), Transform::from_xyz(x, 4.0, 11.5)));
            }
        });
}
