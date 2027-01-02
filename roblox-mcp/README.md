# Roblox bridge for Android

Lets Claude see a live Roblox game on your phone and run Luau in it. Everything runs on the phone; no computer.

```
Claude app  ->  tunnel  ->  bridge.js in Termux  <-  client.luau in your executor  ->  the game
```

You need Termux (the F-Droid or GitHub version) and an executor with `request` and `loadstring`.

## Set up once

In Termux:

```
curl -fsSL https://raw.githubusercontent.com/lalalalalabababa2-web/Why-am-i-getting-banned/claude/hopeful-hypatia-19yw9e/roblox-mcp/install.sh | bash
```

Then set Termux's battery use to Unrestricted in Android's settings, or Android may stop it.

## Each time

1. Run `roblox-mcp` in Termux and leave it open. It prints a loader line and a connector link.
2. Join a game and run the loader line in the executor. The line stays the same from day to day, so save it there.
3. In the browser, open claude.ai/customize/connectors, add a custom connector, paste the link, and pick no sign-in.
   The link changes every time the bridge starts, so remove the old connector first.
4. In the Claude app, turn the connector on in a chat and say "look at my game".

Keep Roblox visible while Claude works: split screen or a floating window. Android freezes it in the background.

With Claude Code on the phone there is no tunnel: start with `roblox-mcp --local` and use the
`claude mcp add` line it prints. With a tunnel of your own, set `PUBLIC_URL=https://...` and the link never changes.

## Real screenshots (optional)

Turn on Developer options > Wireless debugging. Tap "Pair device with pairing code", and in Termux, with that
dialog still open in split screen:

```
adb pair 127.0.0.1:PAIRING_PORT
adb connect 127.0.0.1:PORT
```

The two ports differ: the first is in the pairing dialog, the second on the Wireless debugging page. Pairing is
once; `adb connect` is needed again after a restart. If several devices show in `adb devices`, disconnect the rest.
The picture is the whole screen, including notifications.

## Tools

| Tool | What it does |
|---|---|
| `status` | Connection, game, executor |
| `look` | You, other players, nearby objects, text and buttons on screen |
| `screenshot` | A picture of the screen |
| `tree`, `find`, `inspect` | Walk the game's objects and read their properties |
| `read_script` | Decompiled LocalScripts and ModuleScripts, if the executor can |
| `console` | Output, warnings and errors |
| `run_lua` | Runs Luau and returns what it prints and returns |

Both links hold a secret, and anyone who has them can run code in your game. To change it, delete
`~/.roblox-mcp-token` and restart.
