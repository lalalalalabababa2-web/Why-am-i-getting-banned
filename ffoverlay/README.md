# FF Tracker (Android)

Boxes each enemy's head over Free Fire while you play, with a number that stays on each enemy, and
can record the match with the boxes drawn in. Everything runs on the phone: the model is in the
APK and the app has no internet permission.

| | |
|---|---|
| Model | YOLO11n from `../tracker`, ONNX, 416×416 input, in `app/src/main/assets/ff_head.onnx` |
| Inference | ONNX Runtime 1.32.0 (CPU, 4 threads) |
| Platform | Android 11+ (API 30), arm64-v8a |
| Language | Kotlin, no AndroidX |
| Toolchain | Gradle 9.7.1 (the repository's wrapper), AGP 9.4.0, compileSdk 36 |

## Use

1. Install the APK and open **FF Tracker**.
2. **Allow drawing over other apps** (opens Settings; switch it on, come back).
3. Optional: tick **Record a video**, **Also box bodies**, and set how sure it must be before it
   draws a box (40% by default).
4. **Start tracker** and pick **Entire screen** when Android asks what to share, then open
   Free Fire.
5. Stop from the app or the notification. A recording is saved to **Movies/FF Tracker**.

On screen:

- **Solid red box with a dot**: a head the model found, with the enemy's number.
- **Dashed red circle**: the model found a standing enemy's body but not its head (far away or
  facing away), so this marks where the head should be, in the top of the body.
- **Green box**: an enemy's body, only with **Also box bodies** ticked.

Teammates get boxed too: the model was trained on every player that isn't you.

## How it works

- `TrackerService` mirrors the screen into a 1280-px-wide capture (MediaProjection), and each
  frame goes through `Detector`: letterboxed to 416×416, run through the model, decoded and
  filtered with per-class NMS. Frames that arrive while one is being processed are dropped, so
  it runs as fast as the model does.
- `Tracker` matches each detection to last frame's boxes by overlap, so an enemy keeps their
  number. It smooths the box, keeps it through up to 4 missed frames, and only shows a new box
  once it has been seen twice, which filters one-frame false alarms.
- `OverlayView` is a full-screen window that can't be touched and is 80% opaque. Android 12+
  only lets taps pass through another app's overlay at 80% or less, so the game still gets
  every tap.
- `Recorder` draws each processed frame plus its boxes onto an H.264 encoder's input surface.
  Android 14+ allows only one capture per permission, so the video is made from the tracker's
  frames and runs at its frame rate.
- On rotation the capture and overlay resize to the new screen shape.

## Build

```sh
python ../tracker/export_android.py     # trained weights -> app/src/main/assets/ff_head.onnx
./gradlew -p ffoverlay :app:assembleRelease   # from the repository root
```

The APK is `app/build/outputs/apk/release/app-release.apk`, signed with the repository's
fixed key (`ci/offline-ai.jks`), so new builds install over old ones.
