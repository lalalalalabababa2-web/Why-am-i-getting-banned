#!/usr/bin/env bash
# Builds the arm64 injector binary + sample payload with the Android NDK.
# Needs ANDROID_NDK_HOME (or ANDROID_NDK_ROOT) pointing at an NDK (r25+).
set -euo pipefail
cd "$(dirname "$0")"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
[ -n "$NDK" ] || { echo "set ANDROID_NDK_HOME to your NDK path"; exit 1; }

API=24
case "$(uname -s)" in
  Darwin) HOST=darwin-x86_64 ;;   # NDK ships only this prebuilt for macOS
  Linux)  HOST=linux-x86_64  ;;
  *) echo "unsupported host: $(uname -s)"; exit 1 ;;
esac

BIN="$NDK/toolchains/llvm/prebuilt/$HOST/bin"
CC="$BIN/aarch64-linux-android${API}-clang"
[ -x "$CC" ] || { echo "clang not found at $CC"; exit 1; }

echo "[*] building injector (arm64, API $API)"
"$CC" -O2 -Wall -Wextra -std=c11 injector.c -o injector -ldl

echo "[*] building libpayload.so"
"$CC" -O2 -Wall -shared -fPIC payload.c -o libpayload.so -llog

echo "[+] done: ./injector  ./libpayload.so"
