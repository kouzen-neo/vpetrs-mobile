#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# ---------------------------------------------------------------------------
# Toolchain discovery (no machine-specific paths baked into the repository)
# ---------------------------------------------------------------------------
if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
    SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
    if [[ -d "$SDK_DIR/ndk" ]]; then
        ANDROID_NDK_HOME="$SDK_DIR/ndk/$(ls -1 "$SDK_DIR/ndk" | sort -V | tail -1)"
        export ANDROID_NDK_HOME
    fi
fi
if [[ -z "${ANDROID_NDK_HOME:-}" || ! -d "$ANDROID_NDK_HOME" ]]; then
    echo "error: Android NDK not found. Set ANDROID_NDK_HOME to your NDK directory." >&2
    exit 1
fi

# ---------------------------------------------------------------------------
# 1. Build and stage the Rust native library
# ---------------------------------------------------------------------------
echo "=== 1. Building Rust native library with cargo-ndk ==="
cargo ndk -t arm64-v8a build --release -p vpet-android

echo "=== 2. Syncing native .so to Android jniLibs ==="
mkdir -p "$ROOT/android/app/src/main/jniLibs/arm64-v8a"
cp "$ROOT/target/aarch64-linux-android/release/libvpet_mobile.so" \
   "$ROOT/android/app/src/main/jniLibs/arm64-v8a/"

# The artwork is not bundled: the app downloads it on first start. Remove the copy that
# earlier versions of this script left behind, or Gradle would still pack it.
rm -f "$ROOT/android/app/src/main/assets/0000_core.zip"

# ---------------------------------------------------------------------------
# 2. Assemble the signed release APK
# ---------------------------------------------------------------------------
echo "=== 3. Assembling Release APK with Gradle ==="
cd "$ROOT/android"
./gradlew assembleRelease

APK_OUT="$ROOT/android/app/build/outputs/apk/release/app-release.apk"
if [ -f "$APK_OUT" ]; then
    cp "$APK_OUT" "$ROOT/vpet-mobile.apk"
    echo "Build complete! APK ready at: $ROOT/vpet-mobile.apk"
fi
