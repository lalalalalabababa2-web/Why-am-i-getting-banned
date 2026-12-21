# Blackwater

First-person wet-road rally stage for Android phones. It runs in a WebView (or any mobile browser with WebGL 2).

- `index.html`, `js/`, `lib/three.min.js` (r160), `assets/`: the game. No build step, plain scripts. Serve this folder with any static server, for example `python3 -m http.server` in Termux, and open it in Chrome.
- `android/`: a one-activity WebView app with the game inside the APK and no internet permission. `BT=<build-tools> PLATFORM=<android-35> android/build.sh out.apk`
- `tools/`: how the assets were made, and `node tools/sim.js`, which drives the stage headlessly and prints times, hits, 0-100 and braking distance.

## How it works

- `track.js` builds the road, the ground height function, the plants and the pace notes from one seed. The mesh, the tyres and the puddle shader all read the same data.
- `physics.js` is a rigid body on four sprung wheels at 480 Hz with combined-slip tyres, a turbo engine, six gears and 4WD.
- `render.js`: mirrored pass for road reflections, 4x MSAA world, motion blur from depth, a water layer on the windscreen that the wiper blade really clears, then the cockpit. Render scale drops by itself when a phone cannot hold the frame rate.
- `audio.js` synthesises everything except the co-driver at load.

## Asset sources

Plants, ground textures and sky are CC0 scans from [Poly Haven](https://polyhaven.com), path-traced to sprites in Blender (`tools/bake.py`). The cockpit is modelled and light-baked in code (`tools/cockpit.py`). The co-driver voice is [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) (Apache 2.0) through an intercom filter (`tools/vo.py`). three.js is MIT.
