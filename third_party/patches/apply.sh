#!/bin/sh
# Applies Offline AI's changes to the llama.cpp and stable-diffusion.cpp submodules. Safe to run
# any number of times, and from two builds at once (the Android build configures each ABI separately).
#
#   0001-q1q2-neon.patch + q1q2-neon.inc: faster ARM dot products for Q1_0 and Q2_0 (Bonsai)
#   0002-rpc-survives-lost-phone.patch: a phone that leaves the Wi-Fi fails a step, not the app
#   0003-fa-decode-grouped.patch + fa-decode.inc: attention while writing reads each K/V row once
#     for all the query heads that share it (grouped-query attention), in blocks of 16 positions,
#     for the 16-bit and the 8-bit conversation memory
#   0004-mtmd-cpu-repack.patch + mtmd-repack.inc: the picture and sound encoders' matmul weights
#     in the CPU's repacked layout (F16/BF16 made Q8_0 for it), as the chat model's already are
#   0005-fa-prefill-int8.patch + fa-prefill.inc + fa-prefill-size.h: attention over a picture's
#     patches with 8-bit scores (ARM int8 dot products) and 16-bit V sums, for mtmd's attention ops
#   0006-arm-f16-gemm-and-neon-on-sve.patch + f16-gemm.inc: F16 weights against many columns as a
#     blocked product on ARM, and NEON for ggml's small GEMM in SVE builds (it was scalar there)
#   sd/0001-ggml-without-diag-mask-inf.patch: stable-diffusion.cpp on a ggml without that op
#   sd/0002-picture-speed-and-memory.patch: the diffusion model's weights in the CPU's own matmul
#     layout (llama.cpp's repacking, about 3x faster), the text encoder's pages let go once the
#     prompt is read, and FLUX.2 klein's prompt left unpadded (512 tokens in the reference)
#   bitnet/0001-mad-const.patch: bitnet.cpp's x86 kernel compiles with clang (emulator builds)
#   bitnet-llama/0001-i2s-arm-layout.patch: the published BitNet files are packed for x86; on ARM
#     their weights are reordered as they load (they wrote nonsense there before)
#   bitnet: its llama.cpp fork (a submodule of the submodule) fetched if missing, and the empty
#     bitnet-lut-kernels.h its build lists (made by its Python setup, unused by the I2_S kernels)
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
SRC="$HERE/../llama.cpp"
SD="$HERE/../stable-diffusion.cpp"
BN="$HERE/../bitnet"
copy() {
  if ! cmp -s "$1" "$2"; then
    cp "$1" "$2.tmp.$$"
    mv -f "$2.tmp.$$" "$2"
  fi
}
copy "$HERE/q1q2-neon.inc" "$SRC/ggml/src/ggml-cpu/arch/arm/q1q2-neon.inc"
copy "$HERE/fa-decode.inc" "$SRC/ggml/src/ggml-cpu/fa-decode.inc"
copy "$HERE/mtmd-repack.inc" "$SRC/tools/mtmd/mtmd-repack.inc"
copy "$HERE/fa-prefill.inc" "$SRC/ggml/src/ggml-cpu/fa-prefill.inc"
copy "$HERE/fa-prefill-size.h" "$SRC/ggml/src/ggml-cpu/fa-prefill-size.h"
copy "$HERE/f16-gemm.inc" "$SRC/ggml/src/ggml-cpu/f16-gemm.inc"
for p in "$HERE"/*.patch; do
  if (cd "$SRC" && git apply --reverse --check "$p" 2>/dev/null); then
    continue  # already in
  fi
  if ! (cd "$SRC" && git apply "$p" 2>/dev/null); then
    # another build may have applied it a moment ago
    sleep 1
    (cd "$SRC" && git apply --reverse --check "$p") || { echo "could not apply $p" >&2; exit 1; }
  fi
done
for p in "$HERE"/sd/*.patch; do
  [ -f "$p" ] || continue
  if (cd "$SD" && git apply --reverse --check "$p" 2>/dev/null); then
    continue
  fi
  if ! (cd "$SD" && git apply "$p" 2>/dev/null); then
    sleep 1
    (cd "$SD" && git apply --reverse --check "$p") || { echo "could not apply $p" >&2; exit 1; }
  fi
done
if [ -d "$BN/src" ]; then
  if [ ! -f "$BN/3rdparty/llama.cpp/CMakeLists.txt" ]; then
    # one fetch at a time; a second build waits for it
    until mkdir "$BN/.fetching" 2>/dev/null; do sleep 2; done
    trap 'rmdir "$BN/.fetching" 2>/dev/null' EXIT
    [ -f "$BN/3rdparty/llama.cpp/CMakeLists.txt" ] || git -C "$BN" submodule update --init --depth 1 3rdparty/llama.cpp
    rmdir "$BN/.fetching"
    trap - EXIT
  fi
  [ -f "$BN/include/bitnet-lut-kernels.h" ] || : > "$BN/include/bitnet-lut-kernels.h"
  for p in "$HERE"/bitnet/*.patch "$HERE"/bitnet-llama/*.patch; do
    [ -f "$p" ] || continue
    case "$p" in */bitnet-llama/*) D="$BN/3rdparty/llama.cpp" ;; *) D="$BN" ;; esac
    if (cd "$D" && git apply --reverse --check "$p" 2>/dev/null); then
      continue
    fi
    if ! (cd "$D" && git apply "$p" 2>/dev/null); then
      sleep 1
      (cd "$D" && git apply --reverse --check "$p") || { echo "could not apply $p" >&2; exit 1; }
    fi
  done
fi
