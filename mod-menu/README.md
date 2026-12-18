# nyx menu shell

**Dear ImGui 1.93.1 · GLFW 3.4 · OpenGL 3.2 core · C++17 · CMake 3.24+**
Runs natively on Apple silicon Macs. It also builds on Linux and Windows.

This is a mod-menu UI with nothing attached yet. It has four tabs of switches, sliders, key binds
and colors, saved configs, an overlay (watermark, keybind list, aim FOV circle, crosshair), toasts
and a live ESP preview. Game code plugs into `src/features.cpp` once there's a target.

## Build and run (macOS)

```sh
xcode-select --install   # clang and git, once
brew install cmake       # once
cd mod-menu
cmake -B build
cmake --build build -j
./build/menu
```

The first `cmake -B build` downloads Dear ImGui and GLFW at pinned versions, so it needs internet
once. After that the build is offline.

`./build/menu --selftest` checks a build. It opens the window, clicks through every tab, saves
and reloads a config, prints `config round trip: ok` and exits 0.

Linux needs `sudo apt install cmake g++ libx11-dev libxrandr-dev libxinerama-dev libxcursor-dev libxi-dev libgl-dev`.

## Controls

| | |
|---|---|
| Right Shift | Show or hide the menu (rebind it in Settings) |
| Click a key box | Press any key or mouse button to bind it; Esc clears it |
| Right click a key box | Hold, Toggle or Always |
| Panic key | Turns every feature off and hides the menu (unbound by default) |
| Drag empty space | Moves the menu |
| Double click a config | Loads it |

Configs are plain text in `~/Library/Application Support/nyx-menu/` (Linux: `~/.config/nyx-menu/`).
The one named `default` loads at start.

## Files

| File | What's in it |
|---|---|
| `src/config.h/.cpp` | `Settings` (every value the menu edits), `Bind`, config save and load |
| `src/widgets.h/.cpp` | Theme and the custom widgets: switch, slider, key box, color dot, group box, toasts |
| `src/menu.h/.cpp` | Window, sidebar, the four tabs, overlay and ESP preview |
| `src/features.h/.cpp` | Where game code goes: one branch per feature, already gated by its switch and key |
| `src/main.cpp` | GLFW and OpenGL window, frame loop, `--selftest` |

## Adding a setting

1. Add the field to `Settings` in `config.h`.
2. Add one line to `Visit()` in `config.cpp`. Save and load pick it up from there.
3. Draw a widget for it in the right tab in `menu.cpp`.
4. If it's a feature with an on switch, add it to `Features()` in `config.cpp`. The panic key, the
   keybind list and the toggle toasts all use that list.

## How it works

- Immediate mode: every frame the menu is drawn straight from `Settings`. The only widget state
  kept anywhere is the small animation values ImGui stores per widget.
- Binds read ImGui's key state, so here they only fire while this window has focus. Drawn inside a
  game, they read the game's input instead.
- The FOV circle's radius is `tan(aimFov / 2) / tan(cameraFov / 2) × half the screen width`, so
  it matches the real aim cone at the game's FOV (set it under Visuals → World).

## Attaching it to a game

`menu.Frame()` runs between `ImGui::NewFrame()` and `ImGui::Render()`. Attaching means running
that same call inside the game's frame: through the engine's mod loader (BepInEx, Fabric and so
on), a hook on the game's present call, or a transparent overlay window on top of the game. Which
of those fits depends on the game and on running natively on macOS. Unload closes the window for
now; once attached, it's where unhooking goes.
