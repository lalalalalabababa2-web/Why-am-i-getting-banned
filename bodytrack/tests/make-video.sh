#!/usr/bin/env bash
# Makes the fake-camera video the tests use: the demo person panning left and
# right (1280×720, 30 fps MJPEG, 12 s). usage: tests/make-video.sh [out.mjpeg]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:-$here/../.cache/pan30.mjpeg}
mkdir -p "$(dirname "$out")"
# Chrome's fake camera refuses paths with "..": pass it a clean absolute one.
out=$(cd "$(dirname "$out")" && pwd)/$(basename "$out")
ffmpeg -loglevel error -y -loop 1 -framerate 30 -i "$here/../web/public/demo-body.webp" -t 12 \
  -vf "scale=1280:720,pad=1800:720:260:0:color=0x3a3631,crop=1280:720:x='260+250*sin(2*PI*t/3)':y=0,format=yuv420p" \
  -c:v mjpeg -q:v 3 -f mjpeg "$out"
echo "$out"
