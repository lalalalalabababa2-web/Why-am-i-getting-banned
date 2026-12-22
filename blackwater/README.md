# Blackwater 3

Rally and crash game for Android phones, written in Rust. The game compiles to WebAssembly and runs in a WebView with WebGL 2; the page around it (`web/`) only does menus, touch input and file loading.

Five places (forest, desert, alpine, autumn, crash park), four cars, eight kinds of weather plus one that keeps changing, four times of day, timed stages with a co-driver, free driving, five cameras and slow motion.

## Build

Rust 1.97 with the `wasm32-unknown-unknown` target, `wasm-bindgen-cli` 0.2.130, and optionally `wasm-opt`.

```sh
./build.sh                                  # web/pkg/
python3 -m http.server -d web               # then open http://localhost:8000 in Chrome
BT=<build-tools> PLATFORM=<platforms/android-35> android/build.sh out.apk
cargo test --release -- --nocapture         # physics on the desktop: walls, trees, rollover, stages, puddles
```

## How it works

- `ground.rs`: one height field for everything. Four nested grids follow the car (0.18 m cells up close). The renderer draws the same triangles the tyres and the body collide with, so nothing floats or sinks. Ruts, skid marks and puddle beds are written into it.
- `sim.rs`: the car is a net of masses and beams stepped 2,000 times a second. Suspension arms, springs, steering rods, hinges and latches are beams too. Beams bend for good, then break. The collision hull is shrink-wrapped onto the visible body and moves with every dent.
- Heat: brakes, tyres, coolant and exhaust have temperatures. Hot brakes fade, a split radiator boils over, unburnt fuel goes off in a hot tailpipe, a badly crushed engine bay can catch fire.
- `tools/rig.py` gives the car models their moving parts: steering wheel, wipers, instrument panel, mirrors, exhaust tips. It has already been run on the files in `web/assets`.
- `rods.rs`: trees and posts are bending rods. Thin ones whip, break and come down on the car, thick ones stop it.
- `water.rs`: puddles are a shallow-water simulation that rain fills and wheels push around.
- `fx.rs`: glass, paint, stones, mud, leaves, snow and sparks bounce, slide and settle on the bodywork.
- `gfx.rs`, `frame.rs`, `shaders/`: linear HDR with 4x multisampling, three shadow cascades, a cloud layer marched into a sky picture, live reflections, screen-space reflections on water, ambient occlusion, light shafts, headlamps, exposure and motion blur. Quality is fixed: it never lowers itself. The pause menu has a manual 720p switch.
- `synth/`: a second small WebAssembly module on the audio thread makes every sound except the co-driver.

## Credits

Cars by Daniel Zhabotinsky, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), from [Objaverse](https://huggingface.co/datasets/allenai/objaverse): "Generic Group B Hatchback", "'88 80s midsize sedan", "Derby coupe '78", "'07 coupe". Changed: split into panels, subdivided, simplified, engine bays added (`tools/car.py`), and the coupe wears the hatchback's wheels (`tools/wheelswap.py`). Keep this credit and the one in the menu if you share the game.

Plants, rocks and ground are CC0 scans from [Poly Haven](https://polyhaven.com) (`tools/plant.py`, `tools/crowns.py`, `tools/pack.py`). The co-driver voice is [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) (Apache 2.0).
