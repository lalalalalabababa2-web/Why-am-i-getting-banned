#!/usr/bin/env bash
# usage: run.sh <work folder build.sh used>   (same environment variables as build.sh)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; cd "$1"; rm -rf t; mkdir t
# the patched dex and the new one, plus Sony's other dexes they lean on
i=0; for d in new/*.dex stock/classes2.dex stock/classes6.dex; do
  i=$((i+1)); bash "$DEX2JAR/d2j-dex2jar.sh" -f -o "t/$i.jar" "$d" > /dev/null 2>&1 & done; wait
cp="$(ls t/*.jar | tr '\n' ':')$ANDROID_JAR"
javac -nowarn -cp "$cp" -d t "$here/MaxNcTest.java"
# dex2jar leaves out stack maps, so the JVM has to skip its verifier
java -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote -XX:-BytecodeVerificationLocal -cp "t:$cp" MaxNcTest 2>&1 | grep -v "warning:"
