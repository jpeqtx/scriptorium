#!/bin/bash
# VWE: build the Rust core, regenerate Kotlin bindings, and assemble the debug APK.
# Environment notes (this machine): JDK is Temurin at ~/jdk17; Gradle needs IPv4
# forced for its daemon connection; Maven access goes through the local m2-local
# repository because Gradle's HTTP stack cannot use the egress proxy directly.
set -euo pipefail
export JAVA_HOME=$HOME/jdk17
export ANDROID_HOME=$HOME/android-sdk
export ANDROID_NDK_HOME=$HOME/android-sdk/ndk/27.2.12479018
export GRADLE_OPTS="-Djava.net.preferIPv4Stack=true"
export PATH=$HOME/.cargo/bin:$PATH
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

cd "$ROOT/core"
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o "$ROOT/android/app/src/main/jniLibs" build --release
cargo run --bin uniffi-bindgen -- generate src/vwe.udl --language kotlin \
  --out-dir "$ROOT/android/app/src/main/java"

cd "$ROOT/android"
$HOME/gradle/gradle-8.10.2/bin/gradle assembleDebug --offline --console=plain
echo "APK: $ROOT/android/app/build/outputs/apk/debug/app-debug.apk"
