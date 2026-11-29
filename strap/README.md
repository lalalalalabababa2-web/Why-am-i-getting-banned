# Nightstrap

A Roblox flag manager, launcher and performance overlay for Android, in the spirit of the PC
bootstrappers. It manages `ClientAppSettings.json` (the Fast Flags file), joins games, servers
and private servers, and shows FPS, frame times, CPU, RAM and temperatures over the game. It
never modifies the Roblox app itself.

**Download:** [Nightstrap.apk](https://github.com/lalalalalabababa2-web/why-am-i-getting-banned/releases/download/nightstrap-latest/Nightstrap.apk)
(the newest build; the link stays the same).

| | |
|---|---|
| Platform | Android 9+ (API 28), any ABI (no native code) |
| Language | Kotlin, plain Android views |
| Access | **built in**: Nightstrap pairs with Android's own Wireless debugging (Android 11+) and runs ADB itself, no Shizuku and no root. [Shizuku](https://shizuku.rikka.app/) or root work too; an adb command when there's none |
| Toolchain | Gradle 9.7.1 (the repository's wrapper), AGP 9.4.0, Kotlin 2.4.20, compileSdk 37.2 |

## What's in it

- **Play Roblox**: a second icon (and *Play…* on the Launch tab) that opens a startup screen,
  like a PC bootstrapper: pick flags (keep, a profile or a preset), render resolution, overlay,
  RAM clean and Do Not Disturb, and where to go (home, last game, a saved game); press Play and
  each step ticks off before Roblox opens. *Skip this screen* starts with the last choices after a
  2-second countdown.

- **Flags**
  - presets from *Lowest possible* to *Highest possible* (every allowlisted flag at its limit)
  - **flag library**: the 18 flags Roblox uses plus the well-known performance and graphics flags
    still present in current Roblox (checked against the app's own flag names), each with a
    performance value and/or a quality value, marked *confirmed* (on Roblox's allowlist) or
    *extra* (written too; Roblox currently reads only allowlisted flags from this file); categories, search,
    and one-tap *Max FPS* / *Max looks* sets. Network flags are left out on purpose: no flag
    lowers ping, and the ones that changed anything were desync tricks Roblox blocked.
  - **Android Game Mode** (Android 13+): render Roblox at 30–90% resolution, cap its frame
    rate, or choose a performance or battery mode, through `cmd game`
  - undo, and what changed since you last applied
  - controls for graphics API, MSAA, texture quality, graphics level 1–21, frozen lighting, gray
    sky, grass and mesh level of detail
  - **profiles** you can save, switch and share
  - a searchable raw list with an explanation of each allowlisted flag, JSON import and copy
- **Keep flags applied:** when you open the app, join from it, or the overlay sees Roblox update,
  the last applied file is put back if it went missing or Roblox cleared it.
- **Launch**
  - **search games by name** (Roblox's own search), with likes, visits, server size and last update
  - join by place ID, game link, private-server or share link, or server (job) ID
  - **server browser**: fullest, emptiest or **lowest ping** (up to 100 servers sorted by their
    players' average ping), plus *Best ping* to join that server in one tap
  - saved games with **home-screen shortcuts** and app-icon shortcuts
  - recent games and servers, with *Rejoin server* and the server's city, including games
    joined inside Roblox (from its log)
  - optional restart of Roblox before each join
- **Roblox** (the app itself)
  - update, per-app language and notification pages; open catalog items, bundles and
    communities inside Roblox (no access needed)
  - graphics driver (default, updatable game driver, prerelease, system) and ANGLE for OpenGL;
    Data Saver exemption
  - status, screen time per day from Android's usage records (Nightstrap grants itself usage
    access through Shizuku), storage split into app, data and cache
  - Roblox's permissions (microphone, camera, notifications, nearby devices…) on and off
  - unrestricted battery, running in the background, standby bucket
  - compile Roblox's app code for speed, or reset it; clear its cache or all of its data
  - **in-game settings**: Roblox's own GlobalBasicSettings file (graphics quality, frame rate
    cap, volume, camera sensitivity, every value in it) edited directly, Roblox closed first,
    a copy of the old file kept. Roblox keeps it in its private folder on most phones, so this
    one needs root
  - Roblox's own log lines, live, to read or copy; **crashes**: Android's records of Roblox's
    crashes, freezes and kills with the reason, and *Rejoin last*
- **The phone** (Roblox tab, read in one shell call; no root unless marked)
  - display: render resolution 50–100% (size and density together, layout kept), zoom,
    refresh rate pinned to any rate the screen has, Android's refresh-rate counter
  - colour: vibrance (saturation, like digital vibrance on PC) and colour correction
  - rendering: system animations off, Force 4x MSAA, hardware overlays off
  - power and heat: battery saver, fixed performance mode (Android 12+, some phones), hide heat
    from apps (Android's reported thermal status; the kernel still throttles), the cached-apps
    freezer that drops Roblox's connection when you switch apps
  - process and memory: free RAM with what it gained; with root: every Roblox thread to top
    priority, drop kernel caches, CPU governor
  - network: Private DNS, background Wi-Fi/Bluetooth scanning (a cause of ping spikes),
    low-latency Wi-Fi (root on most phones)
  - notifications and screen: pop-up banners, screen timeout, brightness, auto-rotate
  - device details, temperatures (sensors and kernel zones), Roblox's data use per week
- **Overlay**
  - a floating panel: FPS, 1% low, a frame-time graph, CPU, Roblox CPU and RAM, free RAM, CPU, GPU
    and battery temperature, battery, clock, session time
  - drag it, fold it, snap it to a corner, set size and opacity
  - click-through mode, hidden automatically when Roblox isn't in front
  - a Quick Settings tile and a notification with Stop and Restart Roblox
  - **server location**: Roblox logs the server it joins; Nightstrap reads that line and looks
    the IP up (ipinfo.io), like the PC bootstrappers
  - **while playing**: clear background apps, Do Not Disturb, no pop-up banners, the top
    refresh rate held, background scans off, animations off, battery saver off, screen kept on,
    a lower resolution, priority boost (root); each undone when Roblox leaves, and saved before
    it's made so a killed Nightstrap puts the phone back next time it starts. Heat warnings, a
    summary after each session, and **rejoin after a crash** (Roblox gone while on screen: the
    same server reopens). Works with the panel hidden too
  - **automatic benchmark**: 2–4 setups (stock, your flags, profiles, presets) applied in turn,
    Roblox relaunched into a saved game, FPS measured after loading; winner applied in one tap
  - **session history**, a 7-day play-time chart, average FPS per graphics API
- **Setup**
  - Shizuku and root status
  - a **checkup** that tests access, the file, its permissions and SELinux label, Game Mode
    support and the server log, and offers fixes
  - reading the file back and Roblox's log lines
  - **backup and restore** of everything
  - dark, black (AMOLED), light or system theme

## Setup on the phone

1. Install Roblox from the Play Store and open it once.
2. Developer options on (Settings → About phone → tap *Build number* 7 times), then Developer
   options → **Wireless debugging** on (needs Wi-Fi).
3. Nightstrap → **Setup** → *Built-in access* → **Pair**. In Wireless debugging, tap *Pair device
   with pairing code* and type the 6-digit code into Nightstrap's notification. That's it: no
   Shizuku, no root. After a reboot or a new Wi-Fi, switch Wireless debugging on again and
   Nightstrap reconnects by itself.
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
- The overlay's FPS comes from `dumpsys SurfaceFlinger --latency`: the present times of the last
  127 frames of Roblox's busiest layer, sampled once a second by a single long-running Shizuku
  shell loop. Every 3 s it lists Roblox's layers and keeps the one with real frames. On Android 15
  `--list` prints `RequestedLayerState{<name> parentId=… z=…}` while `--latency` wants the bare
  `<name>`, so the name is cut out first. If no layer has a frame history, SurfaceFlinger's
  TimeStats (per-layer frame counts, switched on only then) takes over. The old `service call
  SurfaceFlinger 1013` counter is unused on Android 15 and isn't used. The same loop reads
  `/proc` (CPU, Roblox's RSS, its UDP sockets) and the thermal HAL. Without Shizuku or root, the
  panel still shows battery, RAM, thermal status and the clock. The loop stops by itself when
  Nightstrap's process is gone. *Run diagnostics* on the Overlay tab prints all of it.
- The server: Roblox's "Joining game" and "Connecting to UDMUX server" log lines when they reach
  logcat, and otherwise the public address of Roblox's connected UDP socket in `/proc/net/udp`,
  located through ipinfo.io.
- Launch tab: accepts a place ID, any roblox.com game link, share or private-server links (handed
  to Roblox as they are), and an optional server (job) ID through
  `roblox://experiences/start?placeId=…&gameInstanceId=…`. Game names and icons come from
  Roblox's public web APIs, and saved games are kept on the phone.

Not included: custom fonts, sounds and cursors. On Android those live inside the Roblox APK, and
changing them means repacking and re-signing the app. That breaks Play Store updates, and Roblox
treats a modified client as tampering.

## Build

```
./gradlew -p strap :app:testDebugUnitTest   # Robolectric: parsing, FPS maths, backup, every tab and the overlay panel drawn to strap/app/build/screens
```

`src/test/resources/loop-*.txt` are the real stats loop's output, run under `mksh` (Android's
shell) against mock `dumpsys`, `pidof` and `logcat` that print Android 15's formats; the tests
replay them through the parser. `strap/app/build/scripts/` gets the generated shell scripts.

```
./gradlew -p strap :app:assembleRelease     # strap/app/build/outputs/apk/release/app-release.apk
```

Built-in access uses [libadb-android](https://github.com/MuntashirAkon/libadb-android)
(GPL-3.0-or-later or Apache-2.0) and its SPAKE2 pairing library (LGPL-3.0), with BouncyCastle.

CI (`.github/workflows/nightstrap.yml`) runs both on every push that touches `strap/`, then
publishes the APK to the `nightstrap-latest` release. The APK is signed with the repository's
public key (see `ci/README.md`).
