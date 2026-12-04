#!/usr/bin/env bash
# Chromium's fake camera reads an MJPEG as limited-range video: black is
# Y=16, and anything darker clips. Rendered scenes are full range, so a dark
# scene would play as pitch black. This writes a copy squeezed into the
# limited range, which the fake camera then shows as rendered.
# usage: tests/fake-camera-range.sh in.mjpeg out.mjpeg
set -euo pipefail
ffmpeg -v error -y -i "$1" \
  -vf "lutyuv=y=16+val*219/255:u=128+(val-128)*224/255:v=128+(val-128)*224/255" \
  -pix_fmt yuvj420p -q:v 3 "$2"
