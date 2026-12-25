#!/bin/sh
# Build GBCam in the pmca-build Docker image: native lib (gnuboy core) with
# NDK r10e, then the APK with Gradle 2.14.1 / AGP 2.2.3 / SDK 10.
set -eu

GBCAM=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$GBCAM/.." && pwd)   # repository root (Dockerfile, default keystore)
# Native sources live outside src/main/jni so AGP 2.2 does not try its own
# (unsupported here) NDK integration; we build with ndk-build ourselves.
JNILIBS="$GBCAM/app/src/main/jniLibs"

# --- optional bundled ROM asset ---
# Set GBCAM_ROM=/path/to/game.gbc to embed a ROM in the APK assets. It is
# listed as "[同梱ROM]" in the app (SD-card file access from native/Java is
# unreliable on this camera). The ROM file itself is never committed (*.gbc ignored).
ASSETS="$GBCAM/app/src/main/assets"
mkdir -p "$ASSETS"
if [ -n "${GBCAM_ROM:-}" ]; then
  echo "== bundling ROM asset from GBCAM_ROM =="
  cp "$GBCAM_ROM" "$ASSETS/game.gbc"
else
  rm -f "$ASSETS/game.gbc"
fi

# --- pmca-build Docker image (SDK, Gradle and NDK r10e live in it) ---
if ! docker image inspect pmca-build >/dev/null 2>&1; then
  echo "Docker image pmca-build not found. Build it first:" >&2
  echo "  docker build -t pmca-build $ROOT" >&2
  exit 1
fi
# --- native library (ndk-build inside pmca-build) ---
echo "== ndk-build (pmca-build) =="
mkdir -p "$JNILIBS"
docker run --rm --platform linux/amd64 -w /workspace/native -v "$GBCAM:/workspace" pmca-build \
  sh -c '"$ANDROID_NDK/ndk-build" -j4 \
    NDK_PROJECT_PATH=/workspace/native \
    APP_BUILD_SCRIPT=/workspace/native/Android.mk \
    NDK_APPLICATION_MK=/workspace/native/Application.mk \
    NDK_LIBS_OUT=/workspace/app/src/main/jniLibs \
    NDK_OUT=/workspace/native/obj'
find "$JNILIBS" -name '*.so' -print
echo "== gradle assembleDebug (pmca-build) =="
# Keep the debug keystore on the host: AGP creates debug.keystore here on the
# first build and reuses it, so every build is signed with the same key
# (a different key makes a same-package reinstall fail with error 100).
KEYSTORE_DIR="${PMCA_KEYSTORE_DIR:-$ROOT/.android}"   # shared with build-demo.sh; git-ignored
mkdir -p "$KEYSTORE_DIR"
docker run --rm --platform linux/amd64 -w /workspace -v "$GBCAM:/workspace" \
  -v "$KEYSTORE_DIR:/root/.android" pmca-build gradle assembleDebug

APK=$(find "$GBCAM/app/build/outputs/apk" -name '*.apk' -print | head -1)
echo "APK: $APK"
echo "== APK contents (native libs) =="
unzip -l "$APK" | grep -E '\.so$' || true
