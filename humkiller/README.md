# HumKiller

An app for Mac and Android that cancels steady hum (fridge, AC, fan whine, mains buzz) in
headphones that don't have ANC, such as the Skullcandy Hesh Evo and Crusher Evo, over Bluetooth or
the aux cable. It plays phase-inverted tones at the hum's frequency and its overtones, and keeps
them lined up with the hum. Both apps run the same C++ DSP core.

| | Mac | Android |
|---|---|---|
| Platform | macOS 13+, Apple Silicon or Intel (built for an M3 MacBook Air) | Android 11+, 64-bit ARM (built for a Galaxy S24 FE) |
| UI | Swift 5 / SwiftUI | Kotlin, plain Android views, no libraries |
| Audio | [miniaudio](https://miniaud.io) 0.11.22 on CoreAudio | AAudio, low latency; the mic uses the unprocessed preset |
| Build | Xcode Command Line Tools (`./build.sh`) | Android SDK, NDK 29, CMake 3.31 (`./gradlew -p humkiller/android :app:assembleRelease`) |

## What it can and can't do

It works on **steady tones**: hum, drone, whine, anything you could hum along to. Tones repeat,
so they can be predicted, and the few milliseconds of delay through macOS only shift a phase
that the app corrects for.

It **can't** do broadband ANC (voices, traffic, keyboards). For that, the anti-noise has to reach
your ear within about 50 µs of the noise, which is why real ANC runs on a chip inside the earcup.
A Mac adds 3–5 ms over a wired connection and 150–300 ms over Bluetooth.

### Bluetooth

A steady delay is no problem for a steady tone: it's a phase shift, and the tuning absorbs it. What
matters is the delay *changing*, and over Bluetooth it's long enough that small changes count.

- **The hum's frequency wanders.** A tone made now is heard 250 ms later, by when the hum has moved
  on f × 250 ms cycles, so when f wanders the alignment wanders with it. The phone (AAudio
  timestamps) and the Mac (CoreAudio) both know the Bluetooth delay, because video players need it
  for lip sync. HumKiller plays the tones that far ahead, which takes f out of the alignment. If
  the delay changes and the phone knows (a codec switch), the tones follow and the tuning holds.
- **Auto ANC** measures the delay itself during calibration: it switches a probe tone on and times
  when the in-cup mic hears it, to a few ms. Every later step waits that long before it listens.
  Over Bluetooth the measuring takes a few seconds longer.
- **What it can't see:** a headset that changes its own delay without telling the phone (it
  re-syncs its buffer, you hear a click or a short dropout). In Lock, nudge the phase again. Auto ANC
  notices, re-reads the path from the next couple of steps and is back within about a second,
  without re-measuring.

On the cable it's still a few dB deeper (see Test bench), and the tuning never slides.

## Headphone setup (Hesh Evo / Crusher Evo)

1. **Bluetooth**: just connect them. The app picks them and shows the delay it's making up for.
   **Or the aux cable**: into the Mac's headphone jack, or on the phone into a USB-C to 3.5 mm
   adapter (the S24 FE has no jack). The cable is a few dB deeper and never slides out of tune.
2. Crusher Evo: put the **Sensory Bass slider all the way down**. The haptic driver adds its own
   low end, and the cancelling ends up fighting it.
3. Set the volume where you'd normally listen, before tuning.

## Build and run

```sh
cd humkiller
./build.sh run
```

This builds `build/HumKiller.app` and opens it. The first build compiles miniaudio (~20 s).
macOS asks for microphone access the first time. Without it, only Manual mode works.

## Android

The **HumKiller** workflow (`.github/workflows/humkiller.yml`) builds the APK on every push that
touches `humkiller/`. Download it from the run's **HumKiller-android** artifact, open it on the
phone and allow the install. It's signed with the repository's fixed key (`ci/README.md`), so
each new build installs over the last one.

- **Output**: the **USB-C** adapter if it's plugged in, else your **Bluetooth** headphones (both
  picked for you). Under the device pickers it shows the delay the tones are sent ahead by, e.g.
  "Bluetooth delay 231 ms + mic 12 ms". The app reopens the audio when you plug or unplug
  something, and when Bluetooth reconfigures, with the screen off too. If the headphones go away
  mid-cancel (unplugged, out of range, switched off), it stops rather than move the tones to the
  phone speaker.
- **Lock**: uses the phone's mic. Lay the phone still on the desk near you.
- **Auto ANC**: plug a TRRS headset splitter into the USB-C adapter, with the headphones on one
  side and a lav mic tucked in an earcup on the other. Pick the **USB-C** mic. The adapter's
  converter runs the headphones and the mic on one clock. With **Bluetooth** headphones, plug just
  the lav mic into the phone (a USB-C one, or 3.5 mm on the adapter) and tuck it in the earcup.
- Don't pick the headphones' own **Bluetooth mic**: using it puts them in call mode (mono, with the
  headset's noise suppression, which removes the hum).
- **Screen off**: once you press Start it keeps cancelling with the screen off or another app
  open. There's a notification with a Stop button. When it isn't running, the app lets go of the
  mic as soon as you leave it.
- The mic is opened **unprocessed**. The usual voice mic runs noise suppression, which removes
  exactly the steady hum the app needs to hear. Phones without an unprocessed mic fall back to
  the voice-recognition mic, and the app says so.

## Modes

**Lock** (default, no extra hardware). The Mac's mic listens to the room, and a phase-locked loop
keeps the tones locked to the hum as the mains frequency wanders. It works the same over Bluetooth.
1. Pick *External Headphones* and the MacBook mic, then press **Find hum**. It listens for about
   a second, sets the frequency and turns on the overtones it heard.
2. Press **Start**. Raise tone 1's level until it changes how the hum sounds.
3. Sweep **Phase** until the hum dips, then fine-tune level and phase in turn with the steppers.
   Do the same for each overtone.
4. The tuning holds while you and the laptop stay put. If you move the laptop or turn your head
   a lot, nudge the phase again.

**Auto ANC** (needs a mic inside one earcup). Fully automatic adaptive cancelling.
- Mic: a cheap 3.5 mm lavalier through a TRRS headset splitter in the jack (the splitter takes the
  headphones too), or a USB-C lav mic. Tuck it inside the earcup pad, near your ear canal.
- Find the hum in Lock mode first, switch to Auto ANC, then press **Start**. You'll hear short
  tones while it measures the delay and the path from the headphones to the mic. After that it
  adapts on its own and shows how many dB each tone is reduced at your ear.
- It keeps re-measuring that path, so it copes with volume changes, the cups shifting and a USB
  mic running on its own clock. If something changes a lot it re-measures automatically, and
  **Re-measure** forces it.

**Manual** (no mic). Free-running tones at the frequency you type in. Mains hum drifts by a few
hundredths of a hertz, so a perfect tuning slides out of line within seconds. Manual exists so you
can hear the tones without the mic.

## How it works

- **Output**: four harmonics of the fundamental, each with a complex weight (level and phase),
  smoothed per sample so changes never click. The output is capped at −20 dBFS per tone.
- **Latency lead**: each weight is turned by 2π·k·f·(output + input delay), with the delay the
  platform reports. A change (f moving, the delay moving) glides through the same smoothing.
  Android reads it from AAudio timestamps against each callback's frame position; a 3-second
  median only moves when the delay has changed by more than 2.5 ms for a second. The Mac adds up
  CoreAudio's device and stream latency, safety offset and buffer.
- **Input**: for each harmonic, a lock-in detector over a whole number of cycles (≥ 80 ms). Two
  more detectors, three DFT bins either side, measure the noise floor next to each tone.
- **Lock**: a type-2 PLL on the lowest enabled harmonic. Its target phase is kept across
  dropouts, so the alignment you tuned comes back when the hum does.
- **Auto ANC**: per-harmonic narrowband LMS in the phasor domain, `W ← W − μ·E/Ŝ`.
  - **Loop delay** first: the probe is switched on and the mic read in ~20 ms blocks of whole
    cycles. Each block's response projected onto the final one goes 0 → 1, and a block the probe
    arrives partway through says how far in. The hum alone is read before and after (probe off)
    and interpolated, so a hum turning slowly (slightly off frequency) can't pass for the probe.
    Every later step waits 1.15 × that + 50 ms (at least 120 ms).
  - Steps are 2–3× longer over Bluetooth, so the per-step gains (LMS, path tracking, PLL) scale
    with the step length and the loops respond as fast in seconds as they do wired.
  - Ŝ (headphone → mic) is first measured with ± probe tones, which step up automatically until
    the mic hears them.
  - After that, Ŝ is tracked from every change in what's played. A ±5 % wobble guarantees there's
    always a change to learn from, at the cost of a −26 dB floor.
  - A watchdog acts if the residual gets louder than the uncancelled hum for three steps. If the
    path only turned (a delay change), Ŝ is re-read from the last two steps as ΔE/ΔW, whatever the
    hum is doing, and cancelling picks up again at once. Otherwise it re-measures. The PLL holds
    still meanwhile, so the hum doesn't turn under the re-read.
- **Hum finder**: a 65,536-point Hann-windowed FFT and a harmonic-sum search over 30–1200 Hz,
  refined with parabolic interpolation on the strongest harmonic.

## Test bench

`sim/sim.cpp` runs the real DSP core against a simulated room, headphones and mics: mismatched
callback sizes, 12 ms output and 5 ms input latency, broadband noise, and mains hum wandering
±0.01 Hz. Bluetooth is the same headphones 250 ms later, with the headset's own clock off by
20–40 ppm, its delay wobbling or its buffer re-syncing.

```sh
./build.sh sim
```

Results over 12 noise patterns each (the bench itself runs one, with pass marks below the worst
of these). Auto ANC is the mean over 60/120/180 Hz for the last 10 s; Lock is the worst 1-second
reading of 60 s, tuned once at the start.

| Scenario | Median | Range |
|---|---|---|
| Auto ANC, wired, same clock | −22.9 dB | −17.5 to −32.3 |
| Auto ANC, wired, 50 ppm clock drift, volume halved, cups shifted | −22.4 dB | −18.7 to −28.7 |
| Auto ANC, **Bluetooth**, delay not reported (it measures 268 ms) | −20.0 dB | −17.6 to −23.6 |
| Auto ANC, **Bluetooth**, headset 20 ppm off and its delay wobbling ±0.4 ms | −15.0 dB | −12.0 to −18.1 |
| Auto ANC, **Bluetooth**, headset 40 ppm off, buffer re-sync (3 ms jump) | −20.9 dB | −17.3 to −24.3, back within a second |
| Lock, wired | −24.0 dB | −20.0 to −28.5 |
| Lock, **Bluetooth**, mains wandering ±0.03 Hz | −19.3 dB | −16.5 to −26.2 |
| Lock, Bluetooth, same, without the latency lead (1.0.2) | −11.1 dB | −9.0 to −13.6 |
| Lock, **Bluetooth**, delay steps 250 → 290 ms (codec change, reported) | −23.2 dB | −20.8 to −30.8 |

Also checked: Manual with the same tuning gets louder (+6 dB) within 10 s, which is why Lock exists;
the hum finder finds 60 Hz mains, 120 Hz transformer hum and a 237 Hz fan whine, and reports nothing
in pure noise; with the mic outside the cup, Auto ANC fails with "the mic can't hear the
headphones" and goes silent.

The delay wobble is the hard case: a single in-cup mic has to tell "the path turned" from "the hum
turned", and a headset that keeps retiming itself blurs the two. Lock's spread is the PLL following
the mains, the same on the wire and over Bluetooth; faster wander (±0.05 Hz every 30 s) costs both
about 5 dB.

## Files

```
android/              Android app (Kotlin UI, AAudio + latency monitor + JNI in app/src/main/cpp)
app/HumKiller.swift   SwiftUI app
app/Info.plist        bundle info, mic usage text
core/hk_core.h        C API shared by everything
core/hk_core.cpp      DSP: tones, lock-in, PLL, ANC, hum finder
core/hk_audio.cpp     miniaudio devices, CoreAudio transport/clock lookups
core/ma_config.h      miniaudio options
core/miniaudio/       miniaudio 0.11.22 (public domain / MIT-0)
sim/sim.cpp           offline test bench
build.sh              build script
```
