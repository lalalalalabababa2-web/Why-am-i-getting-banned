#!/usr/bin/env bash
# Build the Android APK: compile the game for arm64 phones, then package it.
#
# Needs: Rust with the aarch64-linux-android target, cargo-ndk, the Android SDK
# (platform 35, build-tools 35) and NDK, and JDK 17-21.
#   rustup target add aarch64-linux-android
#   cargo install cargo-ndk
#   export ANDROID_HOME=~/Library/Android/sdk          # or wherever your SDK lives
#   export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/<version>
set -euo pipefail
cd "$(dirname "$0")"

: "${ANDROID_HOME:?set ANDROID_HOME to your Android SDK}"
: "${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to an installed NDK}"

(cd .. && cargo ndk -t arm64-v8a -P 28 -o android/app/src/main/jniLibs --link-libcxx-shared build --profile android --lib)
./gradlew --no-daemon assembleRelease

apk=app/build/outputs/apk/release/app-release.apk
echo
echo "APK: $PWD/$apk"
echo "Install on a phone with USB debugging on:  adb install -r $apk"
