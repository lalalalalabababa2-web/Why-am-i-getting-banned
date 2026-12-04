# Bodytrack Studio 2.2

Handtrack Studio 1.2, rebuilt as a body-only tracker for one person, a few, or a crowd of 100+. It is a WebView app: the Android shell
(`classes.dex`, manifest, icon) is kept from the 1.2 APK, and everything it shows comes from the
web app in `web/`. `build-apk.sh` swaps the new web app in, renames the app and signs it.

| | |
|---|---|
| Detailed engine (1–6 people) | MediaPipe Tasks Vision 1.3.0, Pose Landmarker (BlazePose), run in a Web Worker |
| Crowd engine (25–200 people) | RTMO-t (OpenMMLab, Apache-2.0) on ONNX Runtime Web 1.31.1, WebGPU or WebAssembly |
| Models | pose lite / full / heavy (`float16/1`) and RTMO-t, all bundled; full is the default |
| Platform | Android 8+ (API 26), any WebView with WebAssembly SIMD (Chrome 91+) |
| Language | JavaScript (Vite 7), Python and Bash for packaging |

## What's new in 2.2: camera, low light, very fast people, more information

### The camera

2.0 and 2.1 always asked the camera for 60 fps. At 60 fps a camera can't expose a frame for longer
than 1/60 s, so in an ordinary room the picture came out dark and grainy. That is most of why
the camera looked bad. The new **Camera mode** setting chooses:

- **Auto** (default). Starts at 30 fps and 1080p. It moves to 60 fps (720p) while the scene is
  bright and the model takes 20 ms a frame or less. It goes back to 30 when the scene gets dim or
  the model slows past 26 ms. If 60 fps keeps turning dark, it waits longer before trying again.
- **Fast motion.** 60 fps, always.
- **Low light.** 30 fps, exposure +1 EV where the camera allows it, and a stronger boost (below).

In every mode the app asks for continuous autofocus, auto exposure and auto white balance where
the camera lets a page choose them. Rear cameras with a flash get a **flashlight** button next to
the expand button. To change the frame rate the app closes its direct copy of the camera stream,
reconfigures the camera, then reopens it: a short pause, not a restart.

A WebView gets the camera's raw stream. It doesn't get the phone camera app's HDR, night mode or
sharpening, so the picture won't match the camera app in dim light. The flashlight and Low light
mode are the fixes for that.

### Low light

Four times a second, the worker measures the scene's brightness on a 32×18 thumbnail. When the
mean is below about 23%, the frame the models see is brightened: gain up to ×4, plus 10% contrast,
applied on the GPU while the frame is drawn. A bright lamp in the picture limits the gain. The
preview isn't changed. The **Light · model boost** stat shows the brightness and the gain.

| Dark scene, mean brightness 5.6% | Boost on | Boost off |
|---|---|---|
| Detailed engine in the app, People 6, 12 people in view: people drawn on average (two runs each) | 3.3, 3.5 | 2.2, 2.4 |
| Same: most people drawn at once | 5–6 | 3 |
| Crowd engine, 40 people (`darkcrowd`): drawn on the right person | 75% | 62% |
| Same: ghosts per frame | 5.1 | 10.9 |
| Same: lasting swaps / point error (% of height) | 12 / 5.7 | 28 / 6.5 |
| Crowd engine, 12 people (`dark`): drawn on the right person | 98.7% | 98.4% |

The detailed engine ran on the CPU path (headless Chromium), which explains the low counts out of
6 in both columns. The boost starts at about 23% brightness. A first version started at 32% and
brightened an ordinarily lit scene ×1.35. That scene gained nothing and got more false detections
(0.1 → 0.5 ghosts per frame), so the threshold went down.

### Very fast people

The biggest lever is the frame rate, as long as the model keeps up. `tools/filter-sim.mjs`
measures the drawn wrist's error against the real wrist, in px of a 1280-wide frame:

| Model time, camera | Sprint | Punches | All motion |
|---|---|---|---|
| 15 ms, 30 fps | 16.3 | 28.0 | 15.8 |
| 15 ms, 60 fps | 10.3 | 16.3 | 9.6 |
| 30 ms, 30 fps | 25.7 | 43.4 | 24.5 |
| 30 ms, 60 fps | 33.8 | 55.9 | 32.0 |

At 60 fps, a model slower than about 22 ms a frame falls behind. Each frame then waits for the one
before it, so 60 fps becomes worse than 30. That's why Auto checks the model time before switching.
On a phone GPU, Lite and Full with one person are usually under 20 ms.

Latency compensation now splits each prediction in two:

- **The whole body** (the mean of shoulders and hips) carries on at its own speed for the full
  latency, up to 2 torso lengths.
- **Each limb's motion relative to the body** is predicted at most 80 ms ahead and 0.3 torso
  lengths, because a punch or a kick stops dead.

With a 30 ms model, the sprint error drops from 33.8 px with 2.1's filter to 25.7 (−24%). Two
velocity-filter tweaks that would have saved another ~5% made the tracker less stable, so they
were left out. The three-person tracker check stays at 2.1's level: 8 ID switches, no lasting
swaps, 6 ghost frames, 7.2 px.

Crowd mode is not for a few very fast people. In the `fast` scene, six sprinters keep crossing in
the middle of the frame, and only 48% of them are drawn. Even perfect detections reach only about
50%, because the runners hide each other. For that, use People 1–6 with Fast motion.

### More information

- **Fastest person**: their speed in km/h, and their label when there are several people.
- **People seen**: everyone tracked for at least a second since the camera started.
- **Selected person** panel. Tap a person in the feed to follow them; their name tag gets an
  outline. Tap empty space, or lose them for 5 s, and it follows the first person again. It shows:
  - body speed
  - hand speed (the peak of the last 2 s, to read a punch)
  - trunk lean
  - time tracked
  - elbow, shoulder, hip and knee angles
- **Name tags** show each moving person's speed.
- **Motion trails** (a setting): fading 0.6 s trails behind hands and feet.

Speed is how far the mid-hip moved over the last 0.3 s, in the person's own body heights, so
near and far people compare. The body height is estimated from the torso: shoulder joints sit at
about 0.82 of a person's height and hip joints at 0.53. km/h assumes a 1.7 m adult.
Measuring over a window rather than frame to frame cancels tracking jitter. `tools/speed-sim.mjs`
compares the shown speed with each scene's ground truth:

- Walkers: within 0.1 km/h.
- Sprinters at 13–22 km/h: within 0.4 km/h at 30 results/s.
- The same holds with 1% jitter and at 8 results/s.

The limits:

- Angles are 2D, in the image plane. A limb pointing at the camera looks shorter, and so does the
  angle.
- Speed toward or away from the camera isn't counted.

### Faster

- **People defaults to 1.** With one person, MediaPipe skips its person detector on most frames.
  Measured (headless CPU, one person in view): 14.3 results/s with People 1 against 11.4 with
  People 3. Model time is 52 ms against 70.
- **The crowd engine's GPU has a watchdog.** The GPU self-test now runs at the batch size real
  frames use. A GPU pass that hangs (20 s for the self-test, 10 s for the first frame, 6 s after)
  switches the crowd engine to the CPU instead of freezing at 0 FPS. Headless Chromium's software
  WebGPU is such a case: it ran 2.1's one-image warm-up, then stalled on every real frame. Now
  the self-test catches it after 20 s and the crowd runs on the CPU.

### Unchanged

The 2.1 crowd scenes give the same results as before, within run-to-run noise:

| | few | half | blocking | sun | crowd100 | everything |
|---|---|---|---|---|---|---|
| Drawn on the right person | 95% | 95% | 88% | 85% | 49% | 45% |

## What's new in 2.1: many people

The **People** setting picks how many people to track, and with it the engine:

- **Detailed, 1–6 people.** MediaPipe, as in 2.0: 33 detected points plus 22 computed ones per
  person, hands and feet included. One person is the default since 2.2.
- **Crowd, 25 / 50 / 100 / 200 people.** RTMO-t, a one-stage model that finds every person in
  one pass, so its cost doesn't grow with the number of people. It detects 17 points per person
  (head, shoulders, elbows, wrists, hips, knees, ankles); the app maps them onto the same
  skeleton and computes the rest, but hands and feet are not detected in this mode. Choosing a
  crowd size switches the model to Crowd by itself, and back.

Small people need more pixels than one pass over the whole frame gives them, so the crowd engine
also scans the frame in tiles. Each frame gets the whole-frame pass plus three tiles, run as one
batch. The tiles are picked for where people are and how big they are: a 4×2 grid where they're
mid-sized, a 6×3 grid where they're small, plus two discovery tiles per round, so newcomers are
found within a few rounds. With 100+ small people, each person is refreshed about every 0.4–0.5 s
at 15 results/s. Between refreshes the skeleton keeps moving with the person's walking speed.

**Telling people apart.** Every person keeps one label (and colour) for as long as they're in
view, and gets it back after being hidden for up to 2.5 s:

- Matching is optimal (Hungarian algorithm), split into independent groups of nearby people so a
  crowd costs little.
- Each person's clothing colours (torso and upper legs, hue and saturation histograms) are
  learned as they're tracked. A pose whose clothes match someone else much better isn't given
  to this person, and a person lost for a while only takes back a pose that looks like them.
- Where two people overlap, the model sometimes returns one pose made of both. Such a pose is
  about equally far from both people's predictions. It updates no one and starts no one.
- Left and right legs and arms swapped for a frame are put back.
- How far a pose may be from its prediction grows with the time since the person's last update,
  so crowd mode's slower refreshes don't break tracks.
- People in a part of the frame that wasn't scanned this time aren't counted as missing.

**GPU and CPU.** The crowd engine runs on the GPU through WebGPU, which Android WebView has on
Android 12+ with Adreno or Mali GPUs and a current WebView. It uses ONNX Runtime's native WebGPU
backend: the older JavaScript WebGPU kernels compute this model's boxes and keypoints wrong. On
start the GPU runs a self-test on the demo photo (one person). If it finds anything else, the app
uses the CPU instead of drawing garbage. The CPU path is single-threaded WebAssembly (the shell
can't enable threads), about 250 ms per pass, so it gives roughly one crowd result per second.
That's fine for a few big people but not for a moving crowd. When the GPU has time to spare
before the next camera frame, the engine scans more tiles per frame (up to 7).

## Measured: many people

**Three people, MediaPipe** (`tools/tracker-sim.mjs`). A and B cross every 3 s for 30 s while C
stands. The fake detector produces MediaPipe's real failures: noise, one-point glitches, flipped
legs, ghost bodies, duplicates, dropouts, shuffled order, and poses mixed from two people while
they overlap. A lasting swap is a wrong label held for 0.3 s or more.

| Method | ID switches | Lasting swaps | Ghost frames | Point error |
|---|---|---|---|---|
| MediaPipe's own order | 408 | 55 | 809 | 9.5 px |
| 2.1 tracker | 8 | 0 | 6 | 7.3 px |

In the browser against a fake camera (`tests/crowd.cjs`), the two walkers kept their labels
through 10 of 10 crossings, and the standing person kept one label for all 20 s.

**Crowds, RTMO-t** (`tools/scenes.py` renders the scenes with exact ground truth; then
`tools/crowd-sim.mjs` runs the app's own tiling, decoding, clothing colours and tracker on them,
with the real model). The scenes are 6 s at 30 fps, 1280×720, from a raised camera:

- few: 5 walkers.
- half: 8 people cut off by the frame (waist-up, heads cut, half out at the sides).
- blocking: 30 people, with a bus driving through, two pillars and a barrier hiding the shins.
- sun: 30 people, with sun glare, rays and lens flare.
- crowd100: 120 people in rows that sway past each other.
- everything: 104 people, with the bus, a pillar and glare.

Results come at 15 per second, each from the whole frame plus 3 tiles:

| Scene | People in view | Drawn on the right person | Ghosts per frame | Point error (% of height) | Swaps | Restarts |
|---|---|---|---|---|---|---|
| few | 5 | 95% | 0.02 | 2.2 | 0 | 0 |
| half | 6 | 95% | 0.1 | 2.9 | 1 | 1 |
| blocking | 25 | 88% | 1.2 | 4.6 | 10 | 11 |
| sun | 29 | 86% | 0.6 | 4.9 | 7 | 7 |
| crowd100 | 110 | 49% | 1.7 | 5.0 | 30 | 8 |
| everything | 71 | 45% | 1.8 | 5.4 | 19 | 10 |

How to read the table:

- **Drawn on the right person** counts a skeleton only when it's on screen and within 15% of
  the person's height of where they really are.
- **Swaps** are lasting label swaps between two people, and **Restarts** are people dropped and
  found again under a new label, both over the whole 6 s.

Some comparisons on the dense scenes:

- **Perfect detections** (`--oracle`), with the same tiles, give 90% drawn in crowd100 and 78% in
  everything. So with 100+ small people, the detector is the limit, not the tracker.
- **7 tiles per frame** give 62% drawn in crowd100, with 6 swaps. A fast GPU gets this from the
  adaptive tiles.
- **One result per second**, as on the CPU path, gives 67% drawn for few and 24% for crowd100.

In the app itself (`tests/crowd-scene.cjs`, headless Chromium, no GPU, so the CPU path), crowd100
runs end to end at about one result per second. It holds up to 63 skeletons on screen, and the
page keeps drawing at 50–60 fps.

The scenes are synthetic: every person is a copy of the same photo with a different shirt colour.
Same body, same pose and similar clothes make telling people apart harder than in a real crowd.
Clean edges and even light make finding them easier.

## What changed from 1.2

- **Hand tracking removed.** The hand model is gone from the APK, so each frame runs one model
  instead of two.
- **55 body points.** MediaPipe detects 33. The other 22 are computed from those 33 on every
  frame: head center, head top, neck, mid-neck, pelvis, three spine points (lower, mid, chest),
  both clavicles, mid upper arm, mid forearm, palm center, mid thigh, mid shin and midfoot on each
  side. Computed points are drawn smaller. Turn them off in Settings to see only the 33.
- **Better models.** Full is the default instead of lite. Heavy is there for the most accurate
  landmarks, and lite for the highest frame rate.
- **Frames go straight to the worker.** Camera frames now reach the worker directly
  (`MediaStreamTrackProcessor`) and never pass through the page or the `<video>` element. The
  worker always takes the newest frame. When a WebView has no direct stream, the page sends frames
  instead, and it sends the next one as soon as a result comes back rather than waiting a display
  frame. If the direct frames come in unrotated (some phones in portrait), the app switches to
  the page path by itself.
- **Smaller CPU input.** On the CPU backend, frames are scaled to 960 px wide before inference.
  The GPU backend gets the full frame.
- **New filter.** A One Euro filter per point, with speed measured in torso lengths per second,
  then latency compensation: each point is pushed forward by the time since its frame was
  captured, so the skeleton stays on the body in the video instead of trailing behind it.
  Smoothing has three settings: Off, Light and Strong.
- **Camera at 60 fps** instead of 120. A 120 fps mode forces short exposures, which gives dark,
  noisy frames that track worse, and the model can't use that many frames anyway.
- **More stats.** The app now shows the time from frame to points, model time per frame, and
  which backend, model and frame path are in use. Settings are remembered between launches.

## Measured: one person (2.0)

These numbers come from headless Chromium on a 4-core x86 server. There is no GPU, so everything
runs on the CPU backend, and a phone's GPU will be faster. The camera was a fake 1280×720, 30 fps
video of the demo person panning left and right. `tests/run.sh` repeats the measurement.

| Build | Tracking rate | Model time | Frame → points |
|---|---|---|---|
| 1.2, hands + body | 9 fps | — | — |
| 1.2, body only (lite) | 15 fps | — | — |
| 2.0, lite | 24 fps | 33 ms | 59 ms |
| 2.0, full | 17 fps | 51 ms | 76 ms |
| 2.0, heavy | 5 fps | 186 ms | 211 ms |

`tools/filter-sim.mjs` compares the filters, with the same landmark noise for each. The table
shows RMS error between the drawn wrist and the real wrist, in pixels of a 1280-wide frame, for a
30 ms model time:

| Filter | Jitter at rest | Error while moving |
|---|---|---|
| none | 3.3 | 23.5 |
| 1.2 filter | 1.7 | 28.5 |
| 2.0 Light + compensation | 1.7 | 16.2 |
| 2.0 Strong + compensation | 1.4 | 18.6 |

The 1.2 filter is behind even no filter at all while moving, because its smoothing adds more lag
than its 26 ms prediction cap can recover. At a 60 ms model time, the error while moving is
52 px for 2.0 against 60 px for 1.2.

## Install

The APK is signed with a new key, not with the key Handtrack Studio 1.2 was signed with, so
uninstall Handtrack Studio before installing this build. Both builds use the same package name.

`build-apk.sh` creates the key on its first run as `bodytrack/bodytrack.jks`, which is kept out
of git. Later builds signed with the same file install over earlier ones. A build made with a new
key needs the app uninstalled first.

## Build

```sh
bodytrack/build-apk.sh path/to/Handtrack-Studio-1.2.apk   # → bodytrack/out/BodytrackStudio-2.2.apk
```

The script needs Node 20+, Python 3, Java (for apksigner), curl and unzip. It downloads the
Android build-tools into `bodytrack/.cache` unless `ANDROID_BUILD_TOOLS` or `ANDROID_HOME` points
to them. It also downloads the three pose models and RTMO-t (from `Xenova/RTMO-t` on Hugging Face),
all pinned by SHA-256.

To work on the web app alone, run `cd web && npm ci && npx vite`. The URL parameters
`?pipeline=video`, `?delegate=cpu|gpu`, `?cpuMaxSide=N` and `?light=off` force the fallback path,
the backend, the CPU frame size and no low-light boost.

## Testing

`tests/run.sh` takes the web app out of the built APK and serves it with the Android shell's
rules for paths and MIME types. It then runs 15 functional checks and the benchmark in headless
Chromium against a fake camera. The checks cover the demo, live tracking, switching models while
live, smoothing settings, background stop, settings that persist, the fallback frame path and a
phone-sized screen. It needs Playwright with Chromium, ffmpeg and Python 3.

The many-people checks:

```sh
node tools/tracker-sim.mjs                                   # three people, MediaPipe failures
python3 tools/scenes.py SCENES_DIR                           # render the six crowd scenes (a few minutes)
node tools/crowd-sim.mjs SCENES_DIR [scene…] [--oracle] [--tiles N] [--every N]
tests/make-crowd-video.sh | xargs -I{} node tests/crowd.cjs {} http://127.0.0.1:8104/ 3 20
node tests/crowd-scene.cjs SCENES_DIR/crowd100.mjpeg http://127.0.0.1:8104/ 100 20 shot.png
```

`crowd-sim.mjs` needs `npm i` in `web/` (it uses `onnxruntime-node`), and `scenes.py` needs numpy
and Pillow.

The 2.2 checks:

```sh
CAMERA_FPS=60 node tools/filter-sim.mjs 15                   # fast moves, 60 fps camera
node tools/crowd-sim.mjs SCENES_DIR dark darkcrowd fast [--no-light]
node tools/speed-sim.mjs SCENES_DIR/fast.json 30 0.01        # speed shown vs ground truth
tests/fake-camera-range.sh SCENES_DIR/dark.mjpeg dark-cam.mjpeg
node tests/info.cjs dark-cam.mjpeg "http://127.0.0.1:8104/?light=off" 6 20 shot.png
node tests/camera-modes.cjs dark-cam.mjpeg http://127.0.0.1:8104/
```

Chromium's fake camera reads an MJPEG as limited-range video, so a rendered dark scene plays as
pitch black unless it goes through `tests/fake-camera-range.sh` first.

## Files

- `web/src/worker.js`: model loading, GPU→CPU fallback, the frame stream, timing, crowd passes
- `web/src/crowd.js`: crowd engine: tiles, model input, decoding, merging duplicates
- `web/src/tracker.js`: who is who: matching, clothing colours, lost and found people
- `web/src/appearance.js`: clothing colour histograms
- `web/src/filter.js`: One Euro filter and latency compensation (`TUNING`, `SMOOTHING`)
- `web/src/skeleton.js`: the 33 + 22 points, connections, demo pose
- `web/src/main.js`: camera and camera modes, sessions, drawing, stats, the person panel, settings
- `web/src/light.js`: light level and the low-light boost (shared with the simulations)
- `web/src/insight.js`: speeds, joint angles and trails
- `tools/patch_manifest.py`: renames the app and sets the version in the binary manifest
- `tools/repack.py`: puts the shell and the new web app into an unsigned APK
- `tools/filter-sim.mjs`: the filter comparison above, plus `--search` for tuning
- `tools/tracker-sim.mjs`: three people with MediaPipe's real failures, tracker features on and off
- `tools/scenes.py`: renders the crowd scenes, with exact ground truth for every point
- `tools/crowd-sim.mjs`: the crowd engine end to end on those scenes, real model (or `--oracle`)
- `tools/tracker-replay.mjs`: replays detections recorded in the browser through the tracker
- `tools/speed-sim.mjs`: the speed readout against a scene's ground truth
- `tests/`: fake-camera videos, shell-like server, functional checks, benchmark, the
  three-person crossing check (`crowd.cjs`) and the crowd check in the app (`crowd-scene.cjs`)
