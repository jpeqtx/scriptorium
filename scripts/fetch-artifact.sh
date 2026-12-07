#!/bin/bash
# usage: fetch-artifact.sh group:artifact:version
set -u
GAV="$1"
G="${GAV%%:*}"; REST="${GAV#*:}"; A="${REST%%:*}"; V="${REST#*:}"
GP="${G//.//}"
BASE="$HOME/m2-local/$GP/$A/$V"
mkdir -p "$BASE"
REPOS="https://dl.google.com/dl/android/maven2 https://repo.maven.apache.org/maven2 https://plugins.gradle.org/m2"
fetch() { # file-name
  local f="$1"
  if [ -s "$BASE/$f" ]; then return 0; fi
  for r in $REPOS; do
    if curl -sfL -o "$BASE/$f" "$r/$GP/$A/$V/$f"; then return 0; fi
    rm -f "$BASE/$f"
  done
  return 1
}
fetch "$A-$V.pom" || { echo "MISS pom $GAV"; exit 1; }
fetch "$A-$V.module" || true
fetch "$A-$V.jar" || fetch "$A-$V.aar" || true
echo "ok $GAV"
