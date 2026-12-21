# Blackwater

Wet-road rally stage with soft-body style crash damage and chase, cockpit, bonnet and trackside cameras, for Android phones. It runs in a WebView (or any mobile browser with WebGL 2).

- `index.html`, `js/`, `lib/three.min.js` (r160), `assets/`: the game. No build step, plain scripts. Serve this folder with any static server, for example `python3 -m http.server` in Termux, and open it in Chrome.
- `android/`: a one-activity WebView app with the game inside the APK and no internet permission. `BT=<build-tools> PLATFORM=<android-35> android/build.sh out.apk`
- `tools/`: how the assets were made, and `node tools/sim.js`, which drives the stage headlessly and prints times, hits, 0-100 and braking distance. `node tools/crash.js` drives into trees of known size, rolls the car and prints what gives.

## How it works

- `track.js` builds the road, the ground height function, the plants and the pace notes from one seed. The mesh, the tyres and the puddle shader all read the same data.
- `physics.js` is a rigid body on four sprung wheels at 480 Hz with combined-slip tyres, a turbo engine, six gears and 4WD.
- `crash.js` is the damage. The body is a lattice of 392 nodes and about 3,000 beams that yield, stay bent and drag their neighbours along. Contacts run at 480 Hz with a crush force per node, so a crash slows the car by folding it. Tree trunks have the bending strength of green wood: thin ones snap, become rigid bodies and fall, thick ones stop the car. Panels and wheels tear off when their mounts move too far, and crush at the front costs engine power.
- `outside.js` draws the car (the lattice is a small 3D texture sampled in the vertex shader, so dents cost nothing on the CPU side of the mesh), 3D trees that replace the nearest sprites, debris, particles and the outside cameras.
- `render.js`: mirrored pass for road reflections, 4x MSAA world, motion blur from depth, a water layer on the windscreen that the wiper blade really clears, then the cockpit. Render scale drops by itself when a phone cannot hold the frame rate.
- `audio.js` synthesises everything except the co-driver at load.

## Asset sources

The car body is based on "Generic Group B Hatchback" by Daniel Zhabotinsky, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), taken from [Objaverse](https://huggingface.co/datasets/allenai/objaverse) (id `d78bdfc34e024ac7926853f9ae863190`). Changed: split into panels, subdivided, recoloured, engine bay added (`tools/car.py`). Keep this credit and the one in the menu if you share the game. `tools/tree3.py` turns the Poly Haven firs into the 3D trees.

Plants, ground textures and sky are CC0 scans from [Poly Haven](https://polyhaven.com), path-traced to sprites in Blender (`tools/bake.py`). The cockpit is modelled and light-baked in code (`tools/cockpit.py`). The co-driver voice is [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) (Apache 2.0) through an intercom filter (`tools/vo.py`). three.js is MIT.
