#!/usr/bin/env bash
# Makes the multi-person fake-camera video: three copies of the demo person in
# different shirt colours (only the shirt is tinted: MediaPipe finds people by
# their face, and a tinted face is not one it knows). A and B walk across each other every 2 s (B passes behind
# A and is hidden for a moment), C stands at the right. 1280×720, 30 fps
# MJPEG, 12 s. usage: tests/make-crowd-video.sh [out.mjpeg]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:-$here/../.cache/crowd30.mjpeg}
mkdir -p "$(dirname "$out")"
# Chrome's fake camera refuses paths with "..": pass it a clean absolute one.
out=$(cd "$(dirname "$out")" && pwd)/$(basename "$out")
ffmpeg -loglevel error -y \
  -f lavfi -i "color=c=0x3a3631:s=1280x720:r=30:d=12" \
  -loop 1 -framerate 30 -i "$here/../web/public/demo-body.webp" \
  -filter_complex "\
[1]crop=540:941:560:0,scale=368:640,split=3[a][b0][c0];\
[b0]split[b1][b2];[b2]crop=110:112:125:150,hue=h=150:s=1.2[bp];[b1][bp]overlay=125:150[b];\
[c0]split[c1][c2];[c2]crop=110:112:125:150,hue=h=260[cp];[c1][cp]overlay=125:150,scale=300:522[c];\
[0][b]overlay=x='300-230*sin(2*PI*t/4)':y=70:shortest=1[ab];\
[ab][a]overlay=x='300+230*sin(2*PI*t/4)':y=60:shortest=1[abc];\
[abc][c]overlay=x=930:y=170:shortest=1,format=yuv420p" \
  -t 12 -c:v mjpeg -q:v 3 -f mjpeg "$out"
echo "$out"
