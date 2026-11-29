# Countersteer

**Engine:** Bevy 0.16.1 · **Language:** Rust (2024 edition, rustc 1.85 or newer) · **Platforms:** macOS (Apple Silicon and Intel), Windows, Linux

An original drift and street-racing game with a full four-wheel driving simulation, crash damage that dents the bodywork, and a procedurally built world. Every model, texture and sound is generated in code; the game ships no art or audio files and copies nothing from any other game.

![Drifting](docs/drift.jpg)

## Build and run

1. Install Rust with [rustup](https://rustup.rs) (`curl https://sh.rustup.rs -sSf | sh`).
2. From this folder:

   ```bash
   cargo run --release
   ```

   The first build compiles Bevy and takes a few minutes. Later builds take seconds.

   Linux also needs the usual Bevy system libraries: `sudo apt install pkg-config libasound2-dev libudev-dev libwayland-dev libxkbcommon-dev`.

Watch the car drive itself: `cargo run --release -- --demo` (or press **T** in game).

## Controls

| Key | Action | Gamepad |
|---|---|---|
| W / Up | Throttle | RT |
| S / Down | Brake; hold at a stop to reverse | LT |
| A D / Left Right | Steer | Left stick |
| Space | Handbrake | A / RB |
| E / Q | Shift up / down (manual box) | B / X |
| G | Automatic / manual gearbox | |
| B / X | ABS / traction control on or off | |
| F1 | Tuning panel: 1-8 pick a setting, - and = change it, 0 resets | |
| C | Camera: chase, close, hood, high, showcase orbit | |
| P | Paint | |
| R | Back onto the track (damage stays) | |
| F | Repair | |
| T | Autopilot | |
| M | Mute | |
| H | Help card | |
| Esc | Quit | |

**Drifting:** keep the throttle pinned while you pull the handbrake, so the revs stay up. Release it, countersteer into the slide and feed the throttle to hold the angle. Too little countersteer spins you; too much straightens you out.

## Scoring

Points flow while the car slides: more angle and more speed score faster. Keep sliding to raise the multiplier (up to x5), link slides within the orange grace bar, and pass the glowing posts at the apexes while sliding for a clip bonus. A wall hit or a spin loses the chain. Your best-scoring lap leaves a ghost car to chase.

## How it works

**Physics (`src/physics.rs`).** The car is a rigid body on four tires, stepped at 480 Hz. Each tire has its own load: weight moves forward under braking, rearward under power and outward in corners, and downforce adds more at speed. Grip comes from a Pacejka-style curve with combined slip, so a spinning or locked tire loses side grip, and a sliding tire keeps about 75% of its peak. Each wheel has its own spin speed, pushed by engine torque through a clutch that can slip, a six-speed gearbox and a limited-slip differential, and held back by brakes and the tire. Wheelspin, lock-ups, power oversteer and clutch kicks come out of that model rather than being scripted. The engine has its own inertia, a torque curve and a rev limiter. ABS and straight-line traction control are optional; the traction control backs off once you're sliding, so it never fights a drift. Measured on the default car: 0-100 km/h in about 6.0 s, 100-0 km/h in about 37 m.

**Damage (`src/damage.rs`, `src/body.rs`).** The body, glass and roof are lofted meshes. A wall hit dents the metal at the actual contact point, with per-vertex noise so it crumples. Hard front or rear hits tear the bumpers off as debris, break the lights, and a wrecked front end smokes. Damage changes the handling: a bent front end pulls the steering and costs power, and bent corners lose grip. Scraping a wall throws sparks.

**Look (`src/looks.rs`, `src/world.rs`, `src/camera.rs`).** A physically based sky under real-strength sunlight, a generated sky map reflected in the clear-coated paint and the glass, procedural asphalt (grain, aggregate, patch repairs, a bump map and roughness variation), grass and concrete, screen-space ambient occlusion, temporal anti-aliasing, motion blur, bloom and a light colour grade.

**Sound (`src/audio.rs`).** Synthesised in real time: a six-cylinder engine whose firing pulses follow the simulated rpm and load, overrun crackle, tire squeal that tracks the slide, wind and impact thumps.

![Showcase camera](docs/car.jpg)
![After a crash](docs/damage.jpg)

## Tests

```bash
cargo test --release
```

35 tests cover the tire curve, acceleration, braking (with and without ABS), grip cornering, power oversteer, handbrake drifts, gear changes, reverse, a minute of random inputs, the track geometry, autopilot laps in grip and drift style, scoring, dent limits, damage effects on handling, texture generation and the audio synth.

Test hooks (environment variables), used to render the screenshots above headlessly:

| Variable | Effect |
|---|---|
| `COUNTERSTEER_DEMO=1` | Start on autopilot |
| `COUNTERSTEER_SCREENSHOT=path.png` | Save a screenshot and quit |
| `COUNTERSTEER_SCREENSHOT_AT=8` | Seconds before the screenshot |
| `COUNTERSTEER_CAMERA=chase\|close\|hood\|high\|showcase` | Starting camera |
| `COUNTERSTEER_CRASHTEST=1` | Stage three wall hits a couple of seconds in |
| `COUNTERSTEER_EV=14.7` | Exposure (EV100) |
| `COUNTERSTEER_TONEMAP=aces\|agx\|tony\|blender` | Tonemapper |
