#!/usr/bin/env bash
# Builds Bodytrack Studio 2.1 from the Handtrack Studio 1.2 APK: keeps its
# Android shell (a WebView), swaps in the web app from web/, renames the app
# and signs it with bodytrack.jks (made on first run, kept out of git).
#
# usage: bodytrack/build-apk.sh path/to/Handtrack-Studio-1.2.apk [out.apk]
# needs: node 20+, python3, java (for apksigner), curl, unzip
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 1 ] || { sed -n '2,7p' "$0"; exit 2; }
src_apk=$(cd "$(dirname "$1")" && pwd)/$(basename "$1")
out=${2:-$here/out/BodytrackStudio-2.1.apk}
mkdir -p "$(dirname "$out")"
out=$(cd "$(dirname "$out")" && pwd)/$(basename "$out")
cache=$here/.cache
mkdir -p "$cache"

# "HASH  FILE" on stdin; quiet, status only (GNU coreutils or macOS shasum).
sha_ok() {
  if command -v sha256sum >/dev/null; then sha256sum -c --status; else shasum -a 256 -c -s; fi
}

if ! echo "973351fa2cad5321143500c35b60a42b778b4f624b741b8a34bb9012f97616bc  $src_apk" | sha_ok; then
  echo "warning: $src_apk is not the Handtrack Studio 1.2 APK this was made for; trying anyway" >&2
fi

# Android build tools (zipalign, apksigner): $ANDROID_BUILD_TOOLS, the SDK, or a download.
bt=${ANDROID_BUILD_TOOLS:-}
if [ -z "$bt" ] && [ -n "${ANDROID_HOME:-}" ]; then
  for d in "$ANDROID_HOME"/build-tools/*/; do [ -x "$d/apksigner" ] && bt=$d; done
fi
find_bt() {
  local f
  f=$(find "$cache" -maxdepth 2 -name apksigner -type f 2>/dev/null | head -n 1)
  [ -n "$f" ] && dirname "$f"
}
if [ -z "$bt" ]; then
  bt=$(find_bt || true)
  if [ -z "$bt" ]; then
    case "$(uname -s)" in Darwin) os=macosx ;; *) os=linux ;; esac
    echo "Downloading Android build-tools 36.1 ($os)…"
    curl -fsSL -o "$cache/build-tools.zip" "https://dl.google.com/android/repository/build-tools_r36.1_$os.zip"
    unzip -q -o "$cache/build-tools.zip" -d "$cache"
    rm "$cache/build-tools.zip"
    bt=$(find_bt)
  fi
fi

# Pose models, pinned by hash.
models=$here/web/public/models
mkdir -p "$models"
fetch_model() {
  local name=$1 sha=$2 file=$models/pose_landmarker_$1.task
  [ -f "$file" ] && echo "$sha  $file" | sha_ok && return
  echo "Downloading pose_landmarker_$name…"
  curl -fsSL -o "$file.part" \
    "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_$name/float16/1/pose_landmarker_$name.task"
  echo "$sha  $file.part" | sha_ok || { echo "pose_landmarker_$name download does not match its pinned hash" >&2; exit 1; }
  mv "$file.part" "$file"
}
fetch_model lite 59929e1d1ee95287735ddd833b19cf4ac46d29bc7afddbbf6753c459690d574a
fetch_model full 5134a3aad27a58b93da0088d431f366da362b44e3ccfbe3462b3827a839011b1
fetch_model heavy 64437af838a65d18e5ba7a0d39b465540069bc8aae8308de3e318aad31fcbc7b
# Crowd model: RTMO-t (OpenMMLab, Apache-2.0), ONNX export by Xenova.
rtmo=$models/rtmo-t.onnx
rtmo_sha=cb54dd042bf997df86d938721c94238940f2bff98ba8d2ccc834430de5c65c13
if ! { [ -f "$rtmo" ] && echo "$rtmo_sha  $rtmo" | sha_ok; }; then
  echo "Downloading rtmo-t…"
  curl -fsSL -o "$rtmo.part" "https://huggingface.co/Xenova/RTMO-t/resolve/main/onnx/model.onnx"
  echo "$rtmo_sha  $rtmo.part" | sha_ok || { echo "rtmo-t download does not match its pinned hash" >&2; exit 1; }
  mv "$rtmo.part" "$rtmo"
fi

# Web app.
(cd "$here/web" && npm ci --no-audit --no-fund --loglevel=error && npx vite build --logLevel warn)

# Signing key. Kept out of git; made on first run. Builds signed with the same
# key install over each other; a new key means uninstalling the app first.
keystore=$here/bodytrack.jks
if [ ! -f "$keystore" ]; then
  echo "Creating signing key $keystore…"
  keytool -genkeypair -keystore "$keystore" -storetype PKCS12 -alias bodytrack -keyalg RSA \
    -keysize 2048 -validity 36500 -dname "CN=Bodytrack Studio" \
    -storepass bodytrack -keypass bodytrack >/dev/null
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unzip -p "$src_apk" AndroidManifest.xml > "$work/manifest.in"
python3 -I "$here/tools/patch_manifest.py" "$work/manifest.in" "$work/AndroidManifest.xml" \
  --replace "Handtrack Studio=Bodytrack Studio" --replace "1.2=2.1" --version-code 5
python3 -I "$here/tools/repack.py" "$src_apk" "$here/web/dist" "$work/AndroidManifest.xml" "$work/unsigned.apk"
"$bt/zipalign" -f -p 4 "$work/unsigned.apk" "$work/aligned.apk"
"$bt/apksigner" sign --ks "$keystore" --ks-key-alias bodytrack \
  --ks-pass pass:bodytrack --key-pass pass:bodytrack --out "$out" "$work/aligned.apk"
"$bt/apksigner" verify "$out"
"$bt/zipalign" -c -p 4 "$out"
"$bt/aapt" dump badging "$out" | grep -E "^package|application-label:"
echo "Built $out ($(du -h "$out" | cut -f1))"
