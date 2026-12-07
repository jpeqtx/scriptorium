#!/bin/bash
# usage: fetch-path.sh relative/path/under/m2-local
set -u
REL="$1"
DEST="$HOME/m2-local/$REL"
mkdir -p "$(dirname "$DEST")"
for r in https://dl.google.com/dl/android/maven2 https://repo.maven.apache.org/maven2 https://plugins.gradle.org/m2; do
  if curl -sfL -o "$DEST" "$r/$REL"; then echo "ok $REL"; exit 0; fi
  rm -f "$DEST"
done
echo "MISS $REL"; exit 1
