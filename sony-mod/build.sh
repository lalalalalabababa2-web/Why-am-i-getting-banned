#!/usr/bin/env bash
# Builds Sound Connect 13.4.0 with the MAX NC button.
#
# usage: build.sh <Sound Connect .apks/.zip> <work folder> <output .apk>
# needs: java 17+, python3, zip, unzip, and in the environment
#   SMALI, BAKSMALI  their fat jars, 3.0.9  APKEDITOR    APKEditor 1.4.5 jar
#   BUILD_TOOLS  Android build-tools 35    ANDROID_JAR  a platform's android.jar
#   DEX2JAR    dex-tools 2.4 folder
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
input="$(realpath "$1")"; mkdir -p "$2"; work="$(realpath "$2")"; out="$(realpath "$3")"
dex=classes5.dex   # holds every class the mod hooks
cd "$work"; rm -rf splits stock smali5 classes new; mkdir splits stock classes new

sha=$(unzip -p "$input" base.apk | sha256sum | cut -d' ' -f1)
[ "$sha" = "$(cat "$here/base.sha256")" ] || { echo "not the Sound Connect 13.4.0 this mod was made for" >&2; exit 1; }

unzip -q "$input" -d splits
java -jar "$APKEDITOR" m -i splits -o merged.apk -f > merge.log 2>&1   # one APK installs without a split installer
unzip -q merged.apk 'classes*.dex' -d stock
next="classes$(( $(ls stock/classes*.dex | wc -l) + 1 )).dex"
minsdk=$("$BUILD_TOOLS/aapt2" dump badging splits/base.apk | sed -n "s/^minSdkVersion:'\([0-9]*\)'.*/\1/p")

# the mod itself, compiled against Sony's classes
bash "$DEX2JAR/d2j-dex2jar.sh" -f -o sony5.jar "stock/$dex" > /dev/null 2>&1
javac -nowarn --release 17 -cp "$ANDROID_JAR:sony5.jar" -d classes "$here"/src/nyx/*.java
"$BUILD_TOOLS/d8" --min-api "$minsdk" --lib "$ANDROID_JAR" --classpath sony5.jar --output new classes/nyx/*.class
mv new/classes.dex "new/$next"

# the hooks; every other dex stays byte for byte Sony's
java -jar "$BAKSMALI" d -a "$minsdk" "stock/$dex" -o smali5
python3 "$here/patch.py" smali5
java -jar "$SMALI" a -a "$minsdk" smali5 -o "new/$dex"

cp merged.apk unsigned.apk
zip -q -d unsigned.apk 'META-INF/*.SF' 'META-INF/*.RSA' 'META-INF/MANIFEST.MF' > /dev/null || true
(cd new && zip -q ../unsigned.apk "$dex" "$next")
"$BUILD_TOOLS/zipalign" -f -P 16 4 unsigned.apk aligned.apk
"$BUILD_TOOLS/apksigner" sign --ks "$here/../ci/offline-ai.jks" --ks-key-alias offline-ai \
  --ks-pass pass:offline-ai --key-pass pass:offline-ai --out "$out" aligned.apk
"$BUILD_TOOLS/apksigner" verify "$out"
ls -la "$out"
