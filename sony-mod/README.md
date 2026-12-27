# Sound Connect with a MAX NC button

A patch for Sony | Sound Connect 13.4.0 (`com.sony.songpal.mdr`, version code 130405129), for
headphones that use the app's newer protocol (table set 2). Sony's APK is not in this repository:
`build.sh` takes your copy and checks that it is the right one.

**What the button does.** It takes the noise-cancelling state the headphones last reported, sets it
to full noise cancelling with ambient sound off, sends it through the app's own sender, and asks
for the state back.

- Tap: full noise cancelling. The button turns green once the headphones confirm it.
- Hold: keep it there. If anything changes it (Adaptive Sound Control, the button on the
  headphones, the app's own switch), it is set back after 0.7 s. It gives up after 5 times in 20 s.
  Tap to release; disconnecting releases it too.
- Drag to move it. It is faded until headphones report a noise-cancelling state; tapping it then says
  what is missing.

**What it does not do.** It cannot make noise cancelling stronger than the headphones' own maximum:
that is set by their hardware and firmware. Three of the protocol's layouts (23 to 25) only have
a mode, always dual-mic, with no strength setting. "Sensitivity" in layout 25 belongs to automatic
ambient sound, not to noise cancelling.

| File | |
|---|---|
| `src/nyx/NcPayload.java` | the command for each of the 10 payload layouts |
| `src/nyx/MaxNc.java` | the button, hold, and the methods Sony's classes call |
| `patch.py` | adds those four calls (smali) |
| `build.sh` | merges the split APKs, patches, signs with `ci/offline-ai.jks` |
| `test/run.sh` | runs the patched sender and parser on a desktop JVM against fake headphones |
| `test/ui.sh` | runs the button on Robolectric, through the launcher-to-main-screen hand-off |

Installing needs Sony's version uninstalled first, because the signature differs.
