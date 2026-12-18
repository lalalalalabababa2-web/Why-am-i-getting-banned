#!/usr/bin/env bash
# No-root, no-UI injection: bake libpayload.so into a target APK so the app
# loads it itself at startup. Runs entirely on-device in Termux.
#
#   pkg install apktool apksigner openjdk-17 zipalign
#   ./patch_apk.sh target.apk libpayload.so [libname]
#
# Output: patched.apk  (uninstall the original, then install this).
set -euo pipefail
cd "$(dirname "$0")"

APK="${1:-}"
SO="${2:-}"
NAME="${3:-payload}"                       # System.loadLibrary("$NAME") -> lib$NAME.so
[ -f "$APK" ] && [ -f "$SO" ] || { echo "usage: $0 <target.apk> <libpayload.so> [libname]"; exit 2; }

for t in apktool apksigner keytool python3; do
  command -v "$t" >/dev/null || { echo "[-] missing '$t' (pkg install apktool apksigner openjdk-17)"; exit 1; }
done

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "[*] unpacking $APK"
apktool d -f -o "$WORK/app" "$APK" >/dev/null

echo "[*] dropping lib$NAME.so into the APK (arm64-v8a + armeabi-v7a slots)"
for abi in arm64-v8a armeabi-v7a; do
  mkdir -p "$WORK/app/lib/$abi"
  cp "$SO" "$WORK/app/lib/$abi/lib$NAME.so"      # replace the v7a copy if you have a 32-bit build
done

echo "[*] splicing the loader into the app's startup"
python3 inject_loadlib.py "$WORK/app" "$NAME"

echo "[*] rebuilding"
apktool b "$WORK/app" -o "$WORK/unsigned.apk" >/dev/null

# Debug keystore (reused across runs so the patched app can update itself in place).
KS="debug.keystore"
if [ ! -f "$KS" ]; then
  echo "[*] creating $KS"
  keytool -genkeypair -v -keystore "$KS" -storepass android -keypass android \
    -alias inject -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=inject" >/dev/null 2>&1
fi

echo "[*] signing"
command -v zipalign >/dev/null && zipalign -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk" && A="$WORK/aligned.apk" || A="$WORK/unsigned.apk"
apksigner sign --ks "$KS" --ks-pass pass:android --out patched.apk "$A"

echo "[+] done: patched.apk"
echo "    uninstall the original first (signature differs), then install patched.apk"
echo "    confirm:  adb logcat -s inject   |   cat /data/local/tmp/injected.txt"
