//! Procedural surfaces and lighting assets: tileable noise, textures for
//! asphalt, grass, concrete, smoke, skid marks and the car's contact shadow,
//! plus a sky cube map (with roughness mips) that the paint and glass reflect.
//! Generated once at startup; nothing is loaded from disk.

use bevy::asset::RenderAssetUsages;
use bevy::image::{ImageAddressMode, ImageFilterMode, ImageSampler, ImageSamplerDescriptor};
use bevy::prelude::*;
use bevy::render::render_resource::{Extent3d, TextureDimension, TextureFormat, TextureViewDescriptor, TextureViewDimension};

/// Direction the sunlight travels (from the sun toward the ground).
pub const SUN_TRAVEL: Vec3 = Vec3::new(-0.55, -0.48, -0.68);

#[derive(Resource, Clone)]
pub struct Looks {
    pub asphalt: Handle<Image>,
    pub asphalt_normal: Handle<Image>,
    pub asphalt_rough: Handle<Image>,
    pub grass: Handle<Image>,
    pub concrete: Handle<Image>,
    pub smoke: Handle<Image>,
    pub skid: Handle<Image>,
    pub blob: Handle<Image>,
    pub sky_diffuse: Handle<Image>,
    pub sky_specular: Handle<Image>,
}

pub fn setup_looks(mut commands: Commands, mut images: ResMut<Assets<Image>>) {
    let looks = Looks {
        asphalt: images.add(texture(512, true, true, asphalt_albedo)),
        asphalt_normal: images.add(texture(512, false, true, asphalt_normal)),
        asphalt_rough: images.add(texture(256, false, true, asphalt_roughness)),
        grass: images.add(texture(512, true, true, grass_albedo)),
        concrete: images.add(texture(256, true, true, concrete_albedo)),
        smoke: images.add(texture(128, true, false, smoke_sprite)),
        skid: images.add(texture(64, true, false, skid_sprite)),
        blob: images.add(texture(128, true, false, blob_sprite)),
        sky_diffuse: images.add(sky_cube(32, 1, true)),
        sky_specular: images.add(sky_cube(128, 8, false)),
    };
    commands.insert_resource(looks);
}

// --- Noise ------------------------------------------------------------------

fn hash(x: i32, y: i32, seed: u32) -> f32 {
    let mut h = (x as u32).wrapping_mul(0x8da6_b343) ^ (y as u32).wrapping_mul(0xd816_3841) ^ seed.wrapping_mul(0xcb1a_b31f);
    h ^= h >> 13;
    h = h.wrapping_mul(0x5bd1_e995);
    h ^= h >> 15;
    (h & 0x00ff_ffff) as f32 / 0x00ff_ffff as f32
}

/// Smooth value noise that tiles every `period` lattice cells.
fn value_noise(x: f32, y: f32, period: i32, seed: u32) -> f32 {
    let (xi, yi) = (x.floor() as i32, y.floor() as i32);
    let (fx, fy) = (x - xi as f32, y - yi as f32);
    let s = |t: f32| t * t * (3.0 - 2.0 * t);
    let at = |dx: i32, dy: i32| hash((xi + dx).rem_euclid(period), (yi + dy).rem_euclid(period), seed);
    let (u, v) = (s(fx), s(fy));
    let a = at(0, 0) + (at(1, 0) - at(0, 0)) * u;
    let b = at(0, 1) + (at(1, 1) - at(0, 1)) * u;
    a + (b - a) * v
}

/// Tileable fractal noise over a unit square, 0..1.
fn fbm(u: f32, v: f32, base: i32, octaves: u32, seed: u32) -> f32 {
    let (mut sum, mut amp, mut norm, mut period) = (0.0, 1.0, 0.0, base);
    for o in 0..octaves {
        sum += amp * value_noise(u * period as f32, v * period as f32, period, seed + o * 101);
        norm += amp;
        amp *= 0.5;
        period *= 2;
    }
    sum / norm
}

// --- Texture builders --------------------------------------------------------

/// Build a square RGBA8 texture from a per-texel function of (u, v) in 0..1,
/// with a full box-filtered mip chain when `mips` is set.
fn texture(size: u32, srgb: bool, tiled: bool, f: fn(f32, f32) -> [f32; 4]) -> Image {
    let mut level: Vec<[f32; 4]> = (0..size * size)
        .map(|i| {
            let (x, y) = (i % size, i / size);
            f((x as f32 + 0.5) / size as f32, (y as f32 + 0.5) / size as f32)
        })
        .collect();
    let encode = |c: f32, alpha: bool| {
        let c = c.clamp(0.0, 1.0);
        let c = if srgb && !alpha { c.powf(1.0 / 2.2) } else { c };
        (c * 255.0 + 0.5) as u8
    };
    let mut data = Vec::new();
    let mut s = size;
    let mut count = 0;
    loop {
        for t in &level {
            data.extend([encode(t[0], false), encode(t[1], false), encode(t[2], false), encode(t[3], true)]);
        }
        count += 1;
        if s == 1 {
            break;
        }
        // Average in linear space, then step down.
        let half = s / 2;
        level = (0..half * half)
            .map(|i| {
                let (x, y) = (i % half * 2, i / half * 2);
                let mut acc = [0.0; 4];
                for (dx, dy) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
                    let t = level[((y + dy) * s + x + dx) as usize];
                    for k in 0..4 {
                        acc[k] += t[k] * 0.25;
                    }
                }
                acc
            })
            .collect();
        s = half;
    }
    let format = if srgb { TextureFormat::Rgba8UnormSrgb } else { TextureFormat::Rgba8Unorm };
    let mut image = Image::new_uninit(
        Extent3d { width: size, height: size, depth_or_array_layers: 1 },
        TextureDimension::D2,
        format,
        RenderAssetUsages::RENDER_WORLD,
    );
    image.data = Some(data);
    image.texture_descriptor.mip_level_count = count;
    let address = if tiled { ImageAddressMode::Repeat } else { ImageAddressMode::ClampToEdge };
    image.sampler = ImageSampler::Descriptor(ImageSamplerDescriptor {
        address_mode_u: address,
        address_mode_v: address,
        mag_filter: ImageFilterMode::Linear,
        min_filter: ImageFilterMode::Linear,
        mipmap_filter: ImageFilterMode::Linear,
        anisotropy_clamp: 16,
        ..default()
    });
    image
}

fn asphalt_height(u: f32, v: f32) -> f32 {
    let grain = fbm(u, v, 64, 3, 11);
    let stones = if hash((u * 512.0) as i32, (v * 512.0) as i32, 5) > 0.93 { 0.35 } else { 0.0 };
    grain * 0.7 + stones
}

fn asphalt_albedo(u: f32, v: f32) -> [f32; 4] {
    let patches = fbm(u, v, 3, 4, 2);
    let grain = fbm(u, v, 96, 3, 7);
    let speck = hash((u * 512.0) as i32, (v * 512.0) as i32, 5);
    let mut c = 0.085 + grain * 0.045 - (patches - 0.5).max(0.0) * 0.05;
    if speck > 0.93 {
        c += 0.08 * (speck - 0.93) / 0.07;
    }
    // Slightly warm, slightly blue-grey depending on the patch.
    [c * 1.02, c, c * (0.98 + patches * 0.06), 1.0]
}

fn asphalt_normal(u: f32, v: f32) -> [f32; 4] {
    let e = 1.0 / 512.0;
    let dx = asphalt_height(u + e, v) - asphalt_height(u - e, v);
    let dy = asphalt_height(u, v + e) - asphalt_height(u, v - e);
    let n = Vec3::new(-dx * 2.2, -dy * 2.2, 1.0).normalize();
    [n.x * 0.5 + 0.5, n.y * 0.5 + 0.5, n.z * 0.5 + 0.5, 1.0]
}

/// Metallic-roughness map: green = roughness.
fn asphalt_roughness(u: f32, v: f32) -> [f32; 4] {
    let r = 0.72 + fbm(u, v, 8, 4, 31) * 0.22;
    [0.0, r, 0.0, 1.0]
}

fn grass_albedo(u: f32, v: f32) -> [f32; 4] {
    let big = fbm(u, v, 4, 4, 41);
    let blades = fbm(u, v, 128, 2, 43);
    let dry = (fbm(u, v, 6, 3, 47) - 0.55).max(0.0) * 1.5;
    let g = 0.16 + big * 0.1 + blades * 0.06;
    [g * (0.55 + dry * 0.6), g, g * (0.28 + dry * 0.1), 1.0]
}

fn concrete_albedo(u: f32, v: f32) -> [f32; 4] {
    let stain = fbm(u, v, 4, 4, 61);
    let fine = fbm(u, v, 64, 3, 67);
    let c = 0.58 + fine * 0.12 - (stain - 0.45).max(0.0) * 0.35;
    [c, c * 0.99, c * 0.96, 1.0]
}

fn smoke_sprite(u: f32, v: f32) -> [f32; 4] {
    let (x, y) = (u * 2.0 - 1.0, v * 2.0 - 1.0);
    let r = (x * x + y * y).sqrt();
    let billow = fbm(u, v, 4, 4, 77);
    let a = ((1.0 - r) * 1.3 - (1.0 - billow) * 0.55).clamp(0.0, 1.0);
    [1.0, 1.0, 1.0, a * a * (3.0 - 2.0 * a)]
}

fn skid_sprite(u: f32, v: f32) -> [f32; 4] {
    let edge = 1.0 - (v * 2.0 - 1.0).abs().powf(3.0);
    let streak = 0.7 + 0.3 * hash((u * 64.0) as i32, (v * 16.0) as i32, 9);
    [1.0, 1.0, 1.0, edge * streak]
}

fn blob_sprite(u: f32, v: f32) -> [f32; 4] {
    let (x, y) = (u * 2.0 - 1.0, v * 2.0 - 1.0);
    let r = (x * x + y * y).sqrt().min(1.0);
    let a = (1.0 - r * r).powi(2);
    [1.0, 1.0, 1.0, a]
}

// --- Sky cube map ------------------------------------------------------------

/// Sky radiance (roughly 0..1 away from the sun) in a direction; `blur` 0..1
/// widens the sun and softens the gradient for rougher reflections.
fn sky(dir: Vec3, blur: f32) -> Vec3 {
    let sun = -SUN_TRAVEL.normalize();
    let zenith = Vec3::new(0.16, 0.3, 0.62);
    let horizon = Vec3::new(0.62, 0.7, 0.8);
    let ground = Vec3::new(0.11, 0.12, 0.09);
    let e = dir.y;
    let mut c = if e >= 0.0 {
        horizon.lerp(zenith, e.powf(0.45 + blur * 0.4).min(1.0))
    } else {
        ground.lerp(horizon * 0.75, (e * (14.0 - blur * 10.0)).exp())
    };
    let cos = dir.dot(sun).max(0.0);
    let glow_exp = 8.0 / (1.0 + blur * 3.0);
    c += Vec3::new(1.0, 0.85, 0.6) * cos.powf(glow_exp) * 0.45;
    c += Vec3::new(1.0, 0.9, 0.75) * cos.powf(90.0 / (1.0 + blur * 20.0)) * (1.2 - blur);
    if blur == 0.0 && cos > 0.99985 {
        c += Vec3::splat(30.0);
    }
    c
}

/// Sky colour for the painted dome (slightly softened sun).
pub fn sky_color(dir: Vec3) -> Vec3 {
    sky(dir, 0.15).min(Vec3::splat(4.0))
}

/// Diffuse light arriving at a surface facing `n`, from the same sky.
fn irradiance(n: Vec3) -> Vec3 {
    let sky_avg = Vec3::new(0.42, 0.52, 0.7);
    let ground_avg = Vec3::new(0.14, 0.14, 0.11);
    let t = n.y * 0.5 + 0.5;
    ground_avg.lerp(sky_avg, t * t * (3.0 - 2.0 * t))
}

fn face_dir(face: u32, a: f32, b: f32) -> Vec3 {
    match face {
        0 => Vec3::new(1.0, -b, -a),
        1 => Vec3::new(-1.0, -b, a),
        2 => Vec3::new(a, 1.0, b),
        3 => Vec3::new(a, -1.0, -b),
        4 => Vec3::new(a, -b, 1.0),
        _ => Vec3::new(-a, -b, -1.0),
    }
    .normalize()
}

fn sky_cube(size: u32, mips: u32, diffuse: bool) -> Image {
    let mut data = Vec::new();
    // Layer-major: all mips of face 0, then face 1, ...
    for face in 0..6 {
        for level in 0..mips {
            let s = (size >> level).max(1);
            let blur = if mips > 1 { level as f32 / (mips - 1) as f32 } else { 0.0 };
            for y in 0..s {
                for x in 0..s {
                    let a = (x as f32 + 0.5) / s as f32 * 2.0 - 1.0;
                    let b = (y as f32 + 0.5) / s as f32 * 2.0 - 1.0;
                    let d = face_dir(face, a, b);
                    let c = if diffuse { irradiance(d) } else { sky(d, blur) };
                    for v in [c.x, c.y, c.z, 1.0] {
                        data.extend(f16_bits(v).to_le_bytes());
                    }
                }
            }
        }
    }
    let mut image = Image::new_uninit(
        Extent3d { width: size, height: size, depth_or_array_layers: 6 },
        TextureDimension::D2,
        TextureFormat::Rgba16Float,
        RenderAssetUsages::RENDER_WORLD,
    );
    image.data = Some(data);
    image.texture_descriptor.mip_level_count = mips;
    image.texture_view_descriptor = Some(TextureViewDescriptor { dimension: Some(TextureViewDimension::Cube), ..default() });
    image.sampler = ImageSampler::Descriptor(ImageSamplerDescriptor {
        mag_filter: ImageFilterMode::Linear,
        min_filter: ImageFilterMode::Linear,
        mipmap_filter: ImageFilterMode::Linear,
        ..default()
    });
    image
}

/// f32 to IEEE half-precision bits (finite, non-negative range is all we need).
fn f16_bits(v: f32) -> u16 {
    let v = v.clamp(0.0, 65_000.0);
    if v < 6.1e-5 {
        return (v / 5.96e-8) as u16;
    }
    let bits = v.to_bits();
    let exp = ((bits >> 23) & 0xff) as i32 - 127 + 15;
    let mant = (bits >> 13) & 0x3ff;
    ((exp as u32) << 10 | mant) as u16
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn noise_tiles_seamlessly() {
        for i in 0..20 {
            let v = i as f32 / 20.0;
            let a = fbm(0.0, v, 4, 4, 1);
            let b = fbm(1.0, v, 4, 4, 1);
            assert!((a - b).abs() < 1e-4, "edge mismatch at {v}: {a} vs {b}");
        }
    }

    #[test]
    fn half_floats_round_trip_closely() {
        for v in [0.0f32, 0.25, 0.5, 1.0, 3.7, 30.0] {
            let h = f16_bits(v);
            let exp = ((h >> 10) & 0x1f) as i32;
            let mant = (h & 0x3ff) as f32;
            let back = if exp == 0 { mant * 5.96e-8 } else { (1.0 + mant / 1024.0) * 2f32.powi(exp - 15) };
            assert!((back - v).abs() <= v * 0.002 + 1e-4, "{v} -> {back}");
        }
    }

    #[test]
    fn textures_have_full_mip_chains() {
        let img = texture(64, true, true, asphalt_albedo);
        assert_eq!(img.texture_descriptor.mip_level_count, 7);
        let expected: u32 = (0..7).map(|l| (64u32 >> l).pow(2) * 4).sum();
        assert_eq!(img.data.as_ref().unwrap().len() as u32, expected);
        let cube = sky_cube(16, 5, false);
        let per_face: u32 = (0..5).map(|l| (16u32 >> l).max(1).pow(2) * 8).sum();
        assert_eq!(cube.data.as_ref().unwrap().len() as u32, per_face * 6);
    }

    #[test]
    fn sky_is_brighter_up_than_down_and_peaks_at_the_sun() {
        let up = sky(Vec3::Y, 0.0).length();
        let down = sky(Vec3::NEG_Y, 0.0).length();
        let sun = sky(-SUN_TRAVEL.normalize(), 0.0).length();
        assert!(up > down * 2.0 && sun > up * 5.0);
    }
}

/// Large-scale tileable noise for terrain, 0..1.
pub fn terrain_noise(u: f32, v: f32) -> f32 {
    fbm(u.rem_euclid(1.0), v.rem_euclid(1.0), 4, 5, 91)
}
