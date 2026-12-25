#!/bin/sh
# Build ma1co/PMCADemo inside the Docker toolchain and print the resulting APK.
set -eu

ROOT=$(cd "$(dirname "$0")" && pwd)   # repository root
DEMO="$ROOT/external/PMCADemo"
IMAGE=pmca-build

if [ ! -d "$DEMO" ]; then
  git clone --depth 1 https://github.com/ma1co/PMCADemo.git "$DEMO"
fi

# jcenter.bintray.com is gone. AGP 2.2.3 is still served by this mirror.
# The replacement is idempotent and only touches the project's build.gradle.
sed -i.bak 's|jcenter()|maven { url "https://maven.aliyun.com/repository/public" }|g' \
  "$DEMO/build.gradle" && rm -f "$DEMO/build.gradle.bak"

# safe.directory: PMCADemo's build.gradle runs `git rev-list` for versionCode;
# in a Linux VM the mounted files are owned by the host user, which modern
# git refuses by default ("dubious ownership" -> empty version string).
# AGP creates debug.keystore in this host dir on the first build and reuses it
# (shared with gbcam/build-gbcam.sh; git-ignored).
KEYSTORE_DIR="${PMCA_KEYSTORE_DIR:-$ROOT/.android}"
mkdir -p "$KEYSTORE_DIR"
if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
  echo "Docker image $IMAGE not found. Build it first:" >&2
  echo "  docker build -t $IMAGE $ROOT" >&2
  exit 1
fi
docker run --rm --platform linux/amd64 \
  -e GIT_CONFIG_COUNT=1 -e GIT_CONFIG_KEY_0=safe.directory -e GIT_CONFIG_VALUE_0='*' \
  -w /workspace -v "$DEMO:/workspace" \
  -v "$KEYSTORE_DIR:/root/.android" "$IMAGE" gradle assembleDebug

find "$DEMO/app/build/outputs/apk" -name '*.apk' -print
