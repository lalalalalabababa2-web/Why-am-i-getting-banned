#!/usr/bin/env bash
# Serves the web app out of a built APK the way the Android shell does, then
# runs the functional checks and the benchmark in headless Chromium against a
# fake camera. Needs Playwright with Chromium, ffmpeg, python3.
# usage: tests/run.sh [built.apk]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
apk=${1:-$here/../out/BodytrackStudio-2.2.apk}
video=$("$here/make-video.sh")
web=$(mktemp -d)
unzip -q "$apk" 'assets/web/*' -d "$web"
python3 -I "$here/shell_server.py" "$web/assets/web" 8104 &
server=$!
trap 'kill $server; rm -rf "$web"' EXIT
sleep 1
node "$here/functional.cjs" http://127.0.0.1:8104/ "$video"
for model in lite full heavy; do
  node "$here/bench.cjs" "$video" "$model" http://127.0.0.1:8104/ "{\"#model\":\"$model\"}"
done
