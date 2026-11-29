//! Synthesised car sound, generated sample by sample (no audio files):
//! a six-cylinder engine whose firing pulses follow the simulated rpm and
//! load, overrun crackle when you lift at high revs, tire squeal from
//! band-passed noise that tracks how hard the tires slide, wind that rises
//! with speed, and a thump on impacts.
//!
//! The game thread writes a few numbers into atomics every frame; the audio
//! thread reads them and smooths toward them, so nothing locks.

use std::sync::Arc;
use std::sync::atomic::{AtomicU32, Ordering};
use std::time::Duration;

use bevy::audio::{AddAudioSource, Source, Volume};
use bevy::prelude::*;

use crate::PlayerCar;
use crate::damage::Contacts;

const SAMPLE_RATE: u32 = 44_100;
const CONTROL_EVERY: u32 = 128;

/// Live values the audio thread reads.
#[derive(Default)]
pub struct Shared {
    rpm: AtomicU32,
    load: AtomicU32,
    slide: AtomicU32,
    speed: AtomicU32,
    impact: AtomicU32,
    muted: AtomicU32,
}

impl Shared {
    fn put(cell: &AtomicU32, v: f32) {
        cell.store(v.to_bits(), Ordering::Relaxed);
    }
    fn get(cell: &AtomicU32) -> f32 {
        f32::from_bits(cell.load(Ordering::Relaxed))
    }
}

#[derive(Resource)]
pub struct CarAudio(pub Arc<Shared>);

#[derive(Asset, TypePath)]
pub struct CarSound {
    shared: Arc<Shared>,
}

impl Decodable for CarSound {
    type DecoderItem = f32;
    type Decoder = CarVoice;

    fn decoder(&self) -> Self::Decoder {
        CarVoice::new(self.shared.clone())
    }
}

/// Second-order band-pass (RBJ cookbook).
#[derive(Default, Clone, Copy)]
struct BandPass {
    b0: f32,
    b2: f32,
    a1: f32,
    a2: f32,
    x1: f32,
    x2: f32,
    y1: f32,
    y2: f32,
}

impl BandPass {
    fn tune(&mut self, freq: f32, q: f32) {
        let w = std::f32::consts::TAU * freq / SAMPLE_RATE as f32;
        let alpha = w.sin() / (2.0 * q);
        let a0 = 1.0 + alpha;
        self.b0 = alpha / a0;
        self.b2 = -alpha / a0;
        self.a1 = -2.0 * w.cos() / a0;
        self.a2 = (1.0 - alpha) / a0;
    }
    fn run(&mut self, x: f32) -> f32 {
        let y = self.b0 * x + self.b2 * self.x2 - self.a1 * self.y1 - self.a2 * self.y2;
        self.x2 = self.x1;
        self.x1 = x;
        self.y2 = self.y1;
        self.y1 = y;
        y
    }
}

pub struct CarVoice {
    shared: Arc<Shared>,
    counter: u32,
    // Smoothed controls.
    rpm: f32,
    load: f32,
    slide: f32,
    speed: f32,
    muted: bool,
    // Targets read at control rate.
    t_rpm: f32,
    t_load: f32,
    t_slide: f32,
    t_speed: f32,
    // Oscillator and filter state.
    phase: f32,
    sub_phase: f32,
    engine_lp: f32,
    wind_lp: f32,
    squeal: BandPass,
    squeal2: BandPass,
    wobble: f32,
    pop: f32,
    thump: f32,
    thump_phase: f32,
    noise: u32,
}

impl CarVoice {
    fn new(shared: Arc<Shared>) -> Self {
        let mut v = Self {
            shared,
            counter: 0,
            rpm: 900.0,
            load: 0.0,
            slide: 0.0,
            speed: 0.0,
            muted: false,
            t_rpm: 900.0,
            t_load: 0.0,
            t_slide: 0.0,
            t_speed: 0.0,
            phase: 0.0,
            sub_phase: 0.0,
            engine_lp: 0.0,
            wind_lp: 0.0,
            squeal: BandPass::default(),
            squeal2: BandPass::default(),
            wobble: 0.0,
            pop: 0.0,
            thump: 0.0,
            thump_phase: 0.0,
            noise: 0x1234_5678,
        };
        v.squeal.tune(950.0, 6.0);
        v.squeal2.tune(1900.0, 8.0);
        v
    }

    fn white(&mut self) -> f32 {
        self.noise ^= self.noise << 13;
        self.noise ^= self.noise >> 17;
        self.noise ^= self.noise << 5;
        (self.noise as f32 / u32::MAX as f32) * 2.0 - 1.0
    }

    fn control(&mut self) {
        let s = &self.shared;
        self.t_rpm = Shared::get(&s.rpm).max(600.0);
        self.t_load = Shared::get(&s.load);
        self.t_slide = Shared::get(&s.slide);
        self.t_speed = Shared::get(&s.speed);
        self.muted = s.muted.load(Ordering::Relaxed) != 0;
        let hit = f32::from_bits(s.impact.swap(0, Ordering::Relaxed));
        if hit > 0.0 {
            self.thump = self.thump.max((hit / 18.0).min(1.0));
        }
        // Squeal pitch drifts a little, like real tires.
        self.wobble += 0.07;
        let f = 880.0 + 160.0 * self.wobble.sin() + self.slide * 220.0;
        self.squeal.tune(f, 6.0);
        self.squeal2.tune(f * 2.03, 9.0);
    }
}

impl Iterator for CarVoice {
    type Item = f32;

    fn next(&mut self) -> Option<f32> {
        if self.counter % CONTROL_EVERY == 0 {
            self.control();
        }
        self.counter = self.counter.wrapping_add(1);
        let k = 1.0 / 900.0;
        self.rpm += (self.t_rpm - self.rpm) * k * 3.0;
        self.load += (self.t_load - self.load) * k * 2.0;
        self.slide += (self.t_slide - self.slide) * k * 2.0;
        self.speed += (self.t_speed - self.speed) * k;
        if self.muted {
            return Some(0.0);
        }
        let sr = SAMPLE_RATE as f32;

        // Engine: three firings per crank turn (inline six), each a sharp
        // pulse that decays; a half-order rumble for character.
        let fire = self.rpm / 60.0 * 3.0;
        let last = self.phase;
        self.phase = (self.phase + fire / sr).fract();
        self.sub_phase = (self.sub_phase + fire * 0.5 / sr).fract();
        let fired = self.phase < last;
        let pulse = (-self.phase * (6.0 + 6.0 * self.load)).exp() - 0.25;
        let tone = (self.phase * std::f32::consts::TAU).sin() * 0.5
            + (self.phase * std::f32::consts::TAU * 2.0).sin() * 0.25
            + (self.sub_phase * std::f32::consts::TAU).sin() * 0.3;
        let raw = pulse * 0.65 + tone * 0.35 + self.white() * 0.08 * (0.3 + self.load) * pulse.max(0.0);
        // Brighter under load and at high revs.
        let cutoff = 250.0 + self.rpm * 0.35 + self.load * 2200.0;
        let a = (std::f32::consts::TAU * cutoff / sr).min(0.99);
        self.engine_lp += (raw - self.engine_lp) * a;
        let engine_level = 0.18 + 0.32 * self.load + 0.1 * (self.rpm / 7800.0);
        let mut out = self.engine_lp * engine_level;

        // Overrun crackle: lifting at high revs pops in the exhaust.
        if fired && self.load < 0.08 && self.rpm > 4300.0 && self.white() > 0.86 {
            self.pop = 1.0;
        }
        if self.pop > 0.001 {
            out += self.white() * self.pop * 0.35;
            self.pop *= 0.995;
        }

        // Tires.
        let n = self.white();
        let squeal = (self.squeal.run(n) + self.squeal2.run(n) * 0.4) * self.slide * self.slide * 0.9;
        out += squeal * (self.speed / 8.0).min(1.0);

        // Wind.
        let wn = self.white();
        self.wind_lp += (wn - self.wind_lp) * 0.04;
        out += self.wind_lp * (self.speed / 55.0).powi(2) * 0.6;

        // Impact thump.
        if self.thump > 0.001 {
            self.thump_phase += 55.0 / sr;
            out += ((self.thump_phase * std::f32::consts::TAU).sin() * 0.8 + self.white() * 0.5) * self.thump;
            self.thump *= 0.9993;
        }

        Some((out * 1.4).tanh() * 0.8)
    }
}

impl Source for CarVoice {
    fn current_frame_len(&self) -> Option<usize> {
        None
    }
    fn channels(&self) -> u16 {
        1
    }
    fn sample_rate(&self) -> u32 {
        SAMPLE_RATE
    }
    fn total_duration(&self) -> Option<Duration> {
        None
    }
}

pub struct CarAudioPlugin;

impl Plugin for CarAudioPlugin {
    fn build(&self, app: &mut App) {
        app.add_audio_source::<CarSound>().add_systems(Startup, start_audio);
    }
}

fn start_audio(mut commands: Commands, mut sounds: ResMut<Assets<CarSound>>) {
    let shared = Arc::new(Shared::default());
    let handle = sounds.add(CarSound { shared: shared.clone() });
    commands.spawn((AudioPlayer(handle), PlaybackSettings { volume: Volume::Linear(0.7), ..default() }));
    commands.insert_resource(CarAudio(shared));
}

/// Whether sound is muted (for the pause menu label).
pub fn is_muted(audio: &CarAudio) -> bool {
    audio.0.muted.load(Ordering::Relaxed) != 0
}

/// Feed the synth from the simulation. Runs before damage consumes impacts.
pub fn feed_audio(car: Res<PlayerCar>, contacts: Res<Contacts>, mut actions: ResMut<crate::Actions>, audio: Option<Res<CarAudio>>) {
    let Some(audio) = audio else { return };
    let s = &car.state;
    let a = &audio.0;
    Shared::put(&a.rpm, s.rpm);
    Shared::put(&a.load, s.engine_load);
    Shared::put(&a.slide, s.rear_slide.max(s.front_slide * 0.8));
    Shared::put(&a.speed, s.speed());
    let hit = contacts.impacts.iter().map(|i| i.speed).fold(0.0f32, f32::max);
    if hit > 0.0 {
        a.impact.store(hit.to_bits(), Ordering::Relaxed);
    }
    if actions.take(crate::Action::Mute) {
        a.muted.fetch_xor(1, Ordering::Relaxed);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rms(voice: &mut CarVoice, n: usize) -> f32 {
        let mut sum = 0.0;
        for _ in 0..n {
            let s = voice.next().unwrap();
            assert!(s.is_finite() && s.abs() <= 1.0, "bad sample {s}");
            sum += s * s;
        }
        (sum / n as f32).sqrt()
    }

    #[test]
    fn engine_gets_louder_under_load_and_tires_add_squeal() {
        let shared = Arc::new(Shared::default());
        let mut v = CarVoice::new(shared.clone());
        Shared::put(&shared.rpm, 900.0);
        let idle = rms(&mut v, 44_100);
        Shared::put(&shared.rpm, 6500.0);
        Shared::put(&shared.load, 1.0);
        let pull = rms(&mut v, 44_100);
        Shared::put(&shared.slide, 1.0);
        Shared::put(&shared.speed, 20.0);
        let slide = rms(&mut v, 44_100);
        assert!(idle > 0.005, "silent at idle");
        assert!(pull > idle * 1.5, "load did not raise the level ({idle} -> {pull})");
        assert!(slide > pull, "tire squeal added nothing ({pull} -> {slide})");
    }

    #[test]
    fn mute_silences() {
        let shared = Arc::new(Shared::default());
        let mut v = CarVoice::new(shared.clone());
        shared.muted.store(1, Ordering::Relaxed);
        assert_eq!(rms(&mut v, 4096), 0.0);
    }
}
