# Bodytrack Studio 2.0

Handtrack Studio 1.2, rebuilt as a body-only tracker. It is a WebView app: the Android shell
(`classes.dex`, manifest, icon) is kept from the 1.2 APK, and everything it shows comes from the
web app in `web/`. `build-apk.sh` swaps the new web app in, renames the app and signs it.

| | |
|---|---|
| Engine | MediaPipe Tasks Vision 1.3.0, Pose Landmarker (BlazePose), run in a Web Worker |
| Models | lite / full / heavy (`float16/1`), all bundled, picked in the app; full is the default |
| Platform | Android 8+ (API 26), any WebView with WebAssembly SIMD (Chrome 91+) |
| Language | JavaScript (Vite 7), Python and Bash for packaging |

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

## Measured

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
bodytrack/build-apk.sh path/to/Handtrack-Studio-1.2.apk   # → bodytrack/out/BodytrackStudio-2.0.apk
```

The script needs Node 20+, Python 3, Java (for apksigner), curl and unzip. It downloads the
Android build-tools into `bodytrack/.cache` unless `ANDROID_BUILD_TOOLS` or `ANDROID_HOME` points
to them. It also downloads the three pose models, pinned by SHA-256.

To work on the web app alone, run `cd web && npm ci && npx vite`. The URL parameters
`?pipeline=video`, `?delegate=cpu|gpu` and `?cpuMaxSide=N` force the fallback path, the backend
and the CPU frame size.

## Testing

`tests/run.sh` takes the web app out of the built APK and serves it with the Android shell's
rules for paths and MIME types. It then runs 15 functional checks and the benchmark in headless
Chromium against a fake camera. The checks cover the demo, live tracking, switching models while
live, smoothing settings, background stop, settings that persist, the fallback frame path and a
phone-sized screen. It needs Playwright with Chromium, ffmpeg and Python 3.

## Files

- `web/src/worker.js`: model loading, GPU→CPU fallback, the frame stream, timing
- `web/src/filter.js`: One Euro filter and latency compensation (`TUNING`, `SMOOTHING`)
- `web/src/skeleton.js`: the 33 + 22 points, connections, demo pose
- `web/src/main.js`: camera, sessions, drawing, stats, settings
- `tools/patch_manifest.py`: renames the app and sets the version in the binary manifest
- `tools/repack.py`: puts the shell and the new web app into an unsigned APK
- `tools/filter-sim.mjs`: the filter comparison above, plus `--search` for tuning
- `tests/`: fake-camera video, shell-like server, functional checks, benchmark
