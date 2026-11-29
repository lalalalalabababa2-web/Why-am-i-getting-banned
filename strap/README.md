# Nightstrap

A Roblox flag manager and launcher for Android, in the spirit of the PC bootstrappers. It manages
`ClientAppSettings.json` (the Fast Flags file) and joins games, servers and private servers. It
never modifies the Roblox app itself.

**Download:** [Nightstrap.apk](https://github.com/lalalalalabababa2-web/why-am-i-getting-banned/releases/download/nightstrap-latest/Nightstrap.apk)
(the newest build; the link stays the same).

| | |
|---|---|
| Platform | Android 9+ (API 28), any ABI (no native code) |
| Language | Kotlin, plain Android views |
| Access | [Shizuku](https://shizuku.rikka.app/) (no root) or root (`su`); an adb command when neither is available |
| Toolchain | Gradle 9.7.1 (the repository's wrapper), AGP 9.4.0, Kotlin 2.4.20, compileSdk 37.2 |

## Setup on the phone

1. Install Roblox from the Play Store and open it once.
2. Install **Shizuku** from the Play Store. In Developer options, turn on Wireless debugging. In
   Shizuku, tap *Pairing* and pair it once, then *Start*. After a reboot, Shizuku has to be started
   again.
3. Open Nightstrap → **Setup** → *Allow Nightstrap*. The pill at the top turns green.
4. **Flags** → choose a preset or flip settings → *Apply + restart Roblox*.
5. Check it worked: **Setup** → *Roblox log* shows Roblox's own settings lines.

Rooted phones can skip Shizuku: **Setup** → *Check for root*.

## How it works

- Roblox's Android app has the path `/data/local/tmp/ClientAppSettings.json` in its code.
  `/data/local/tmp` belongs to the adb shell user, which is the user Shizuku runs commands as, so
  Nightstrap can write there without root. The file is world-readable (`chmod 644`) so Roblox can
  open it, and it is written next to its final name and then renamed, so Roblox never reads a
  half-written file.
- With root, the file also goes into Roblox's private folder,
  `/data/data/com.roblox.client/files/exe/ClientSettings/ClientAppSettings.json`, which is the
  location the Roblox DevForum documents for rooted Android. It is owned by Roblox's own user and
  has its SELinux label restored. Roblox clears that folder when it updates, and the flags tab
  says when to apply again.
- Roblox reads the file when it starts. *Apply + restart Roblox* runs `am force-stop` and then
  opens Roblox again.
- Since 29 September 2025 Roblox has only honoured
  [18 allowlisted flags](https://devforum.roblox.com/t/allowlist-for-local-client-configuration-via-fast-flags/3966569).
  The curated controls cover the ones that matter on a phone: graphics API (Vulkan/OpenGL),
  MSAA, texture quality, a forced graphics level from 1 to 21, frozen voxel lighting, gray sky,
  grass and mesh level of detail. Any other flag can be added or imported as JSON. Nightstrap
  writes it but labels it *ignored*, because Roblox skips it.
- The FPS-unlock flag (`DFIntTaskSchedulerTargetFps`) is not on the allowlist. Use Roblox's own
  Settings → Maximum Frame Rate instead.
- Launch tab: accepts a place ID, any roblox.com game link, share or private-server links (handed
  to Roblox as they are), and an optional server (job) ID through
  `roblox://experiences/start?placeId=…&gameInstanceId=…`. Game names and icons come from
  Roblox's public web APIs, and saved games are kept on the phone.

Not included: custom fonts, sounds and cursors. On Android those live inside the Roblox APK, and
changing them means repacking and re-signing the app. That breaks Play Store updates, and Roblox
treats a modified client as tampering.

## Build

```
./gradlew -p strap :app:testDebugUnitTest   # Robolectric: parsing, the flag file, every tab drawn to strap/app/build/screens
./gradlew -p strap :app:assembleRelease     # strap/app/build/outputs/apk/release/app-release.apk
```

CI (`.github/workflows/nightstrap.yml`) runs both on every push that touches `strap/`, then
publishes the APK to the `nightstrap-latest` release. The APK is signed with the repository's
public key (see `ci/README.md`).
