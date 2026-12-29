# The Last Bowl

A 44 s vertical cartoon (1080x1920, 24 fps) made entirely in code. 99 players run from the storm. One is making soup.
Original characters (Pim, Tonk, Gale), story, models, score and sound effects.

- `last-bowl.mp4` – the finished video
- `last-bowl.html` – the same film rendered live in the browser, one offline file; tap to play

Stack: JavaScript, three.js 0.170, Python 3 for audio. Voices: Kokoro TTS (Apache-2.0).

## Edit
- `src/captions.json` – lines and timings (drives captions, lip sync and voices)
- `src/shots-soup.js` – `SHOTS`: one function per shot, camera + poses
- `src/main.js` – renderer, arm IK, film pass (focus blur, contact shadows, grain)
- `src/models.js` – characters and island
- `src/audio.py` – score, effects, mix

## Build
    npm install
    pip install numpy scipy soundfile kokoro-onnx
    python3 src/voices.py <dir with kokoro-v1.0.onnx and voices-v1.0.bin>
    npm run audio && npm run build && npm run render   # render needs Playwright + ffmpeg
    node src/render.mjs 5 12.8                         # just stills at those seconds
