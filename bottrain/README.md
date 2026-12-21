# Bot Train (Android)

Boxes every enemy's head during bot play, each with their own number and color, and
can record the match with the boxes drawn in. Everything runs on the phone: the model is in the
APK and the app has no internet permission.

| | |
|---|---|
| Models | Two, picked on the main screen, both from `../tracker` in full 32-bit precision (not compressed), each as `<name>_gpu.tflite` (576×256) for the GPU and `<name>.onnx` (512×224) for the CPU and AI chip, in `app/src/main/assets/`. **Fast**: `bot_head`, YOLO11n, v3 (`../tracker/weights/bot_head_v3.pt`). **Accurate**: `bot_head_s`, YOLO11s, about 3× the work per frame. On the 1,260-frame check set at 480 px, Fast v3 scores mAP50 0.455 (precision 0.546, found 50%) and Accurate 0.478 (precision 0.495, found 52%): Accurate finds a few more enemies, Fast draws fewer boxes on things that aren't enemies |
| Inference | GPU: LiteRT 1.4.2 GPU delegate, full precision (the default). CPU: ONNX Runtime 1.32.0, 4 threads. AI chip: NNAPI through ONNX Runtime |
| Platform | Android 11+ (API 30), arm64-v8a |
| Language | Kotlin, no AndroidX |
| Toolchain | Gradle 9.7.1 (the repository's wrapper), AGP 9.4.0, compileSdk 36 |

## Use

1. Install the APK and open **Bot Train**.
2. **Allow drawing over other apps** (opens Settings; switch it on, come back).
3. Optional:
   - **Record a video** with the boxes.
   - **Also box bodies** in green.
   - **Zoom in for far-away enemies** (on by default): every third frame looks at the middle of
     the screen, around the crosshair, at twice the detail.
   - **Run the AI on**: **GPU** (default), **AI chip** or **CPU**. Compare the AI number in the
     status line. If the GPU or the chip can't run the model, the app uses the CPU and says so in
     brackets, e.g. `(CPU (AI chip failed))`, with the GPU's error at the end of the line. On a
     Galaxy S24 FE the GPU gave 15 AI frames a second, the CPU 5, and the AI chip failed. While
     the AI starts, the status line counts the seconds and names the step; the GPU's first start
     after an install builds its programs and can take up to a minute. If the GPU ever takes the
     whole app down while starting, the app picks the CPU next time and says so.
   - **AI model**: **Fast** (default) or **Accurate** (finds a few more enemies, with
     about 3× the work per frame, so fewer AI frames a second; the follower keeps boxes on
     enemies in between). The status line names the one running.
   - How sure it must be before it draws a box (30% by default).
4. **Start tracker** and pick **Entire screen** when Android asks what to share, then open
   the game for bot play.
5. Stop from the app or the notification. A recording is saved to **Movies/Bot Train**.

On screen:

- **Solid red box with a dot**: a head the model found, with the enemy's number on a chip in
  that enemy's own color.
- **Dashed red circle**: the model found a standing enemy's body but not its head (far away or
  facing away), so this marks where the head should be, in the top of the body.
- **Green box**: an enemy's body, only with **Also box bodies** ticked.
- The status line: **screen** is how often the boxes are redrawn (your screen's refresh rate,
  60 or 120), **AI** is how many frames a second the model looks at and what runs it (e.g.
  `GPU OpenCL`), then where each frame's time goes: **prep** (copying the frame and making the
  model's input, done while the model works on the previous frame), **model**, **post** (boxes,
  tracking, recording), **cam** (measuring the camera turn, on every frame) and **follow**
  (following each enemy between AI frames, on every frame), and **enemies** is how many are on
  screen. If **model** is most of the time between AI frames, the GPU itself
  is the limit.

Your own character is left out: the model was trained with it as background, and the app also
drops a box only if it is your character's size (about half the screen tall standing, a third
crouched) centered on your character's line, so an enemy standing right next to you still gets
boxed. Teammates still get boxed: to the model they are players like any other.

## How it works

- `TrackerService` mirrors the screen into a 1280-px-wide capture (MediaProjection). Two threads
  share the work. The capture thread takes every frame, measures the camera turn on it, and,
  shortly before the model wants its next frame, letterboxes the newest one to the model's size
  (576×256 on the GPU, 512×224 otherwise) into one of three slots. The model thread, which owns
  the GPU, takes the newest prepared frame, runs the model, decodes it and filters it with
  per-class NMS, so the CPU's part never holds up the GPU. Older frames are dropped, never
  queued. Every third model frame, with zoom on, looks only at one half of the screen's middle
  band (left and right in turn, both over the crosshair, where the horizon is) at twice the
  detail, and keeps only small (far-away) enemies not cut off by its edge.
- `CameraMotion` measures, on every frame the screen sends (up to 120 a second), how far the
  picture slid: turning the camera
  slides the whole world across the screen. It sums the brightness of each pixel column and row
  of three patches above your character and finds the shift that lines them up with the last
  frame's, taking the middle of the three answers. It learns which spots never change while the
  picture moves (your HUD buttons, wherever they are) and leaves them out. On a recording from a
  Galaxy S24 FE, standing bots slid 10.4 px per frame on average while turning; the measured
  slide missed by 2.5 px.
- `Followers` keeps a small tracker on each enemy (up to 6; a head on a body moves with the
  body's) that follows how they look on every frame the screen sends, up to 120 a second:
  a MOSSE correlation filter on a 32×64 grid around the enemy, first moved by the camera turn,
  about 0.2 ms per enemy. AI results are late, so each one corrects the follower by how far off
  it was at the frame the AI saw, and the follower learns the enemy's look afresh there. On gameplay
  footage with the AI 5 times a second, running enemies were boxed 19 px from their center
  (median) instead of 32 px with the last AI box moved by the camera turn and the enemy's speed;
  at 10 times a second, 13 px instead of 21. A follower whose match isn't clear for 3 frames in
  a row is not used until the next AI result.
- `SelfFilter` drops boxes your character's size on your character's line.
- `Tracker` follows every enemy at once. Each track is first moved where its follower saw the
  enemy go (or, without one, by the measured camera turn and the enemy's own speed), and is
  looked for there; all track-detection pairs are ranked and the best taken first, so
  two enemies passing close don't swap numbers; a small or fast box that no longer overlaps is
  still matched if it is close and the same size. A lost enemy keeps moving and keeps its number
  for 10 frames (behind a car, a tree, a wall). A head takes the number of the body it sits on,
  so one enemy has one number. A new box shows once it has been seen twice, or on the first AI
  frame if the AI is 55%+ sure or found the enemy's head and body together (40%+), so an enemy
  stepping out from behind a wall is boxed on the first frame that sees them.
- `OverlayView` is a full-screen window that can't be touched and is 80% opaque (Android 12+
  only lets taps pass through another app's overlay at 80% or less). It redraws on every screen
  refresh. Between model results each box moves as far as its enemy's follower saw them go since
  the AI's frame was captured; without a follower, by the camera turn measured since then plus
  the enemy's own running for at most one model frame. That movement is drawn at once, so boxes
  don't trail a turn or a runner; only the jump when a new AI result replaces the last one is
  blended in, over about 60 ms, and the size glides within about 90 ms (the model's box wobbles a
  little from frame to frame). Moves under half a pixel are ignored, so a box on a standing enemy
  sits still.
- `Recorder` draws each processed frame plus its boxes onto an H.264 encoder's input surface.
  Android 14+ allows only one capture per permission, so the video is made from the tracker's
  frames and runs at its frame rate.
- On rotation the capture and overlay resize to the new screen shape.

## Build

```sh
python ../tracker/export_android.py     # trained weights -> bot_head.onnx and bot_head_gpu.tflite
./gradlew -p bottrain :app:assembleRelease   # from the repository root
```

The APK is `app/build/outputs/apk/release/app-release.apk`, signed with the repository's
fixed key (`ci/offline-ai.jks`), so new builds install over old ones.
