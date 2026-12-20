# FF Tracker (Android)

Boxes every enemy's head over Free Fire while you play, each with their own number and color, and
can record the match with the boxes drawn in. Everything runs on the phone: the model is in the
APK and the app has no internet permission.

| | |
|---|---|
| Model | YOLO11n from `../tracker`, ONNX, 640×288 input, 8-bit, in `app/src/main/assets/ff_head.onnx` |
| Inference | ONNX Runtime 1.32.0: CPU (4 threads), or NNAPI if you tick the AI chip option |
| Platform | Android 11+ (API 30), arm64-v8a |
| Language | Kotlin, no AndroidX |
| Toolchain | Gradle 9.7.1 (the repository's wrapper), AGP 9.4.0, compileSdk 36 |

## Use

1. Install the APK and open **FF Tracker**.
2. **Allow drawing over other apps** (opens Settings; switch it on, come back).
3. Optional:
   - **Record a video** with the boxes.
   - **Also box bodies** in green.
   - **Zoom in for far-away enemies** (on by default): every third frame looks at the middle of
     the screen, around the crosshair, at twice the detail.
   - **Run the AI on the phone's AI chip**: try it and compare the AI number in the status line.
     If the chip can't run the model, the app quietly uses the CPU.
   - How sure it must be before it draws a box (30% by default).
4. **Start tracker** and pick **Entire screen** when Android asks what to share, then open
   Free Fire.
5. Stop from the app or the notification. A recording is saved to **Movies/FF Tracker**.

On screen:

- **Solid red box with a dot**: a head the model found, with the enemy's number on a chip in
  that enemy's own color.
- **Dashed red circle**: the model found a standing enemy's body but not its head (far away or
  facing away), so this marks where the head should be, in the top of the body.
- **Green box**: an enemy's body, only with **Also box bodies** ticked.
- The status line: **screen** is how often the boxes are redrawn (your screen's refresh rate,
  60 or 120), **AI** is how many frames a second the model looks at, and **enemies** is how
  many are on screen.

Your own character is left out: the model was trained with it as background, and the app also
drops anything the size of your character at your character's spot. Teammates still get boxed:
to the model they are players like any other.

## How it works

- `TrackerService` mirrors the screen into a 1280-px-wide capture (MediaProjection), and each
  frame goes through `Detector`: letterboxed to 640×288, run through the model, decoded and
  filtered with per-class NMS. Every third frame, with zoom on, the model looks only at the
  middle half of the screen instead, at twice the detail; boxes cut off by the zoom's edge are
  left to the full view. Frames that arrive while one is being processed are dropped, so it
  runs as fast as the model does.
- `SelfFilter` drops boxes the size of your character at your character's spot.
- `Tracker` follows every enemy at once. Each track remembers how fast it moves and is looked
  for where it should be next; all track-detection pairs are ranked and the best taken first, so
  two enemies passing close don't swap numbers; a small or fast box that no longer overlaps is
  still matched if it is close and the same size. A lost enemy keeps moving and keeps its number
  for 10 frames (behind a car, a tree, a wall). A head takes the number of the body it sits on,
  so one enemy has one number. A new box only shows once it has been seen twice.
- `OverlayView` is a full-screen window that can't be touched and is 80% opaque (Android 12+
  only lets taps pass through another app's overlay at 80% or less). It redraws on every screen
  refresh: between model results each box keeps moving the way its enemy was moving, including
  over the time the model took, so boxes glide with enemies instead of jumping.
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
