#!/usr/bin/env bash
# usage: ui.sh <work folder build.sh used>   (after build.sh; also needs ROBOLECTRIC_CP, the
# classpath of robolectric 4.14.1, junit 4.13.2 and androidx.test monitor 1.7.2, and ANDROID_JAR)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; cd "$1"; rm -rf u; mkdir u
cp="classes:sony5.jar:$ROBOLECTRIC_CP"
# Sony's own classes stay behind the stand-ins of the same name in u/
javac -nowarn -cp "$ANDROID_JAR:$cp" -d u $(find "$here/ui" -name '*.java') 2>&1 | grep -v -i "warning\|unsafe\|\^" || true
java -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote -cp "u:$cp:$ANDROID_JAR" org.junit.runner.JUnitCore ButtonTest
