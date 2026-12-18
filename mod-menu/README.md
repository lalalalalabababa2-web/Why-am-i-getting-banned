# nyx menu shell

**Dear ImGui 1.93.1 · C++17 · CMake 3.24+ · desktop preview: GLFW 3.4 + OpenGL 3.2 core**

A touch-first mod-menu UI with nothing attached yet: four tabs of switches, sliders and colors,
config slots, a floating bubble, on-screen quick buttons, an overlay (watermark, aim FOV circle,
crosshair), toasts and a live ESP preview. The menu itself lives in `core/` and doesn't depend on a
window system. `desktop/` hosts it in a phone-sized window, with the mouse standing in for a finger.

## Build and run the preview (macOS)

```sh
xcode-select --install   # clang and git, once
brew install cmake       # once
cd mod-menu
cmake -B build
cmake --build build -j
./build/menu              # landscape, 892 x 412 (an S24 FE's screen in dp)
./build/menu --portrait   # 412 x 892
```

The first `cmake -B build` downloads Dear ImGui and GLFW at pinned versions, so it needs internet
once. After that the build is offline.

`./build/menu --selftest` checks a build. It opens the window, goes through every tab, saves and
reloads a config, prints `config round trip: ok` and exits 0.

Linux needs `sudo apt install cmake g++ libx11-dev libxrandr-dev libxinerama-dev libxcursor-dev libxi-dev libgl-dev`.

## Controls

| | |
|---|---|
| Tap the bubble | Opens the menu |
| Drag the bubble | Moves it; it snaps to the nearest side edge |
| Hold the bubble | Panic: a red ring fills, and at 0.8 s every feature turns off |
| X in the corner | Closes the menu (a host can also call `menu.Back()` from a back button) |
| Drag the window header | Moves the menu |
| Drag up or down anywhere | Scrolls, with fling. Switches and sliders ignore a drag that started as a scroll |
| Slide a slider sideways | Changes it; a tap jumps straight to that spot |
| BTN chip next to a feature | Tap to cycle BTN (no button) → TAP (on-screen toggle) → HOLD (on while touched) |

Quick buttons are the pills on the screen edge for every enabled feature whose chip says TAP or
HOLD. They show only while the menu is closed. Settings → Overlay picks the edge.

Configs are four slots in Settings → Configs (`default`, `slot 1` to `slot 3`). `default` loads at
start. They're plain text in `~/Library/Application Support/nyx-menu/` (Linux: `~/.config/nyx-menu/`).

## Layout

The window is up to 780 × 470 dp and shrinks to fit. Under 600 dp wide (portrait) it switches to an
icon rail and a single column. UI scale (Settings → Menu) applies when you let go of the slider, so
the slider doesn't move out from under your finger.

## Files

| File | What's in it |
|---|---|
| `core/config.h/.cpp` | `Settings` (every value the menu edits), `Bind`, config save and load |
| `core/widgets.h/.cpp` | Theme, touch gestures and the custom widgets: switch, slider, segmented control, button, color dot, bind chip, group box, scroll area, toasts |
| `core/menu.h/.cpp` | Window, sidebar or rail, the four tabs, bubble, quick buttons, overlay, ESP preview |
| `core/game.h/.cpp` | `game::Tick`: one empty branch per feature, already gated by its switch and button |
| `desktop/main.cpp` | GLFW and OpenGL window, frame loop, `--portrait`, `--selftest` |

## Adding a setting

1. Add the field to `Settings` in `config.h`.
2. Add one line to `Visit()` in `config.cpp`. Save and load pick it up from there.
3. Draw a widget for it in the right tab in `menu.cpp`.
4. If it's a feature with an on switch, add it to `Features()` in `config.cpp`. Panic, the quick
   buttons and the toggle toasts all use that list.

## How it works

- Immediate mode: every frame the menu is drawn straight from `Settings`. The only widget state
  kept anywhere is the small animation values stored per widget.
- Every touch starts as pending. Moving more than 8 dp makes it a scroll (mostly vertical) or a
  slide (mostly horizontal). Widgets react only to a tap or a slide, so scrolling never flips a
  switch on its way past.
- The FOV circle's radius is `tan(aimFov / 2) / tan(cameraFov / 2) × half the screen width`, so
  it matches the real aim cone at the game's FOV (set it under Visuals → World).

## Using it in your own game

The menu only needs a Dear ImGui context, so it drops into any game you're building that renders
with ImGui:

```cpp
ui::LoadFonts();                          // once, after ImGui::CreateContext()
Menu menu;
menu.Init();                              // loads the "default" config
menu.drawScene = false;                   // your game draws the background

// each frame
ui::Sync(menu.settings, density);         // before ImGui::NewFrame(); density = px per dp
ImGui::NewFrame();
menu.Frame();
game::Tick(menu.settings, ImGui::GetIO().DeltaTime);
ImGui::Render();
```

Fill in `game::Tick` with your game's side of each feature.
