//! Graphics presets. Phones start on Medium: no screen-space AO, temporal AA
//! or motion blur, 4x MSAA and a smaller shadow map. Desktop starts on High.
//! Every level uses the painted sky dome (it matches the reflections and
//! looks the same on every GPU). Switchable at runtime from the pause menu
//! (V on a keyboard).

use bevy::core_pipeline::bloom::Bloom;
use bevy::core_pipeline::experimental::taa::TemporalAntiAliasing;
use bevy::core_pipeline::motion_blur::MotionBlur;
use bevy::core_pipeline::prepass::{DepthPrepass, MotionVectorPrepass, NormalPrepass};
use bevy::pbr::{NotShadowCaster, ScreenSpaceAmbientOcclusion};
use bevy::prelude::*;
use bevy::render::camera::{MipBias, TemporalJitter};

use crate::camera::ChaseCam;
use crate::looks::sky_color;

#[derive(Resource, Clone, Copy, PartialEq, Eq, Debug)]
pub enum Quality {
    Low,
    Medium,
    High,
}

impl Quality {
    /// COUNTERSTEER_QUALITY=low|medium|high overrides the platform default.
    pub fn at_start() -> Self {
        match std::env::var("COUNTERSTEER_QUALITY").as_deref() {
            Ok("low") => Quality::Low,
            Ok("medium") => Quality::Medium,
            Ok("high") => Quality::High,
            _ if crate::MOBILE => Quality::Medium,
            _ => Quality::High,
        }
    }

    pub fn next(self) -> Self {
        match self {
            Quality::Low => Quality::Medium,
            Quality::Medium => Quality::High,
            Quality::High => Quality::Low,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Quality::Low => "Low",
            Quality::Medium => "Medium",
            Quality::High => "High",
        }
    }

    /// Scenery density, fixed when the world is built.
    pub fn trees(self) -> usize {
        match self {
            Quality::Low => 120,
            Quality::Medium => 230,
            Quality::High => 420,
        }
    }

    pub fn terrain_cells(self) -> u32 {
        match self {
            Quality::Low => 90,
            Quality::Medium => 130,
            Quality::High => 220,
        }
    }
}

#[derive(Component)]
pub struct SkyDome;

/// A big inverted sphere painted with the same sky the reflections use.
pub fn spawn_sky_dome(mut commands: Commands, mut meshes: ResMut<Assets<Mesh>>, mut materials: ResMut<Assets<StandardMaterial>>) {
    let mut mesh = Sphere::new(3000.0).mesh().uv(64, 32);
    let colors: Vec<[f32; 4]> = match mesh.attribute(Mesh::ATTRIBUTE_POSITION) {
        Some(bevy::render::mesh::VertexAttributeValues::Float32x3(p)) => p
            .iter()
            .map(|v| {
                let c = sky_color(Vec3::from_array(*v).normalize());
                [c.x, c.y, c.z, 1.0]
            })
            .collect(),
        _ => Vec::new(),
    };
    mesh.insert_attribute(Mesh::ATTRIBUTE_COLOR, colors);
    commands.spawn((
        Mesh3d(meshes.add(mesh)),
        MeshMaterial3d(materials.add(StandardMaterial {
            base_color: Color::WHITE,
            unlit: true,
            fog_enabled: false,
            cull_mode: None,
            ..default()
        })),
        Transform::default(),
        Visibility::Visible,
        NotShadowCaster,
        SkyDome,
    ));
}

/// Keep the dome centred on the camera so the horizon never moves.
pub fn follow_dome(cam: Query<&Transform, (With<ChaseCam>, Without<SkyDome>)>, mut dome: Query<&mut Transform, With<SkyDome>>) {
    if let (Ok(c), Ok(mut d)) = (cam.single(), dome.single_mut()) {
        d.translation = c.translation;
    }
}

/// Add or strip camera effects when the preset changes (and once at start).
pub fn apply_quality(
    mut commands: Commands,
    quality: Res<Quality>,
    mut applied: Local<Option<Quality>>,
    cams: Query<Entity, With<ChaseCam>>,
    mut lights: Query<&mut DirectionalLight>,
) {
    let Ok(cam) = cams.single() else { return };
    if *applied == Some(*quality) {
        return;
    }
    *applied = Some(*quality);
    let mut e = commands.entity(cam);
    // Start from a clean camera, then add what this level uses.
    e.remove::<(ScreenSpaceAmbientOcclusion, TemporalAntiAliasing, TemporalJitter, MipBias)>();
    e.remove::<(MotionBlur, DepthPrepass, NormalPrepass, MotionVectorPrepass, Bloom)>();
    match *quality {
        Quality::High => {
            e.insert((
                Msaa::Off,
                ScreenSpaceAmbientOcclusion::default(),
                TemporalAntiAliasing::default(),
                MotionBlur { shutter_angle: 0.3, samples: 3 },
                Bloom::NATURAL,
            ));
        }
        Quality::Medium => {
            e.insert((Msaa::Sample4, Bloom::NATURAL));
        }
        Quality::Low => {
            e.insert(Msaa::Sample2);
        }
    }
    for mut light in &mut lights {
        light.shadows_enabled = *quality != Quality::Low;
    }
}
