#!/bin/sh
# Packs web/ into blackwater.apk with just the SDK command-line pieces, no Gradle. Run ../build.sh first.
#   BT=<build-tools dir> PLATFORM=<platforms/android-35 dir> blackwater/android/build.sh out.apk
set -eu
here=$(cd "$(dirname "$0")" && pwd); root=$(cd "$here/../.." && pwd); out=${1:-$root/blackwater.apk}
w=$(mktemp -d); trap 'rm -rf "$w"' EXIT; mkdir -p "$w/assets/www" "$w/cls"
for f in index.html main.js world.js audio.js worklet.js pkg assets; do cp -r "$here/../web/$f" "$w/assets/www/"; done
"$BT/aapt2" compile --dir "$here/res" -o "$w/res.zip"
"$BT/aapt2" link -I "$PLATFORM/android.jar" --manifest "$here/AndroidManifest.xml" -A "$w/assets" -0 webp -0 mp3 -o "$w/a.apk" "$w/res.zip"
javac -nowarn -source 8 -target 8 -bootclasspath "$PLATFORM/android.jar:$BT/core-lambda-stubs.jar" -d "$w/cls" "$here"/src/app/blackwater/*.java 2>&1 | grep -v "warning\|^Picked" || true
"$BT/d8" --release --min-api 26 --lib "$PLATFORM/android.jar" --output "$w" $(find "$w/cls" -name '*.class')
(cd "$w" && python3 -c "import zipfile;z=zipfile.ZipFile('a.apk','a',zipfile.ZIP_DEFLATED);z.write('classes.dex')")
"$BT/zipalign" -p -f 4 "$w/a.apk" "$w/b.apk"
"$BT/apksigner" sign --ks "${KEYSTORE:-$root/ci/offline-ai.jks}" --ks-pass "pass:${KEYSTORE_PASSWORD:-offline-ai}" --ks-key-alias "${KEY_ALIAS:-offline-ai}" --out "$out" "$w/b.apk"
"$BT/apksigner" verify "$out" && ls -la "$out"
