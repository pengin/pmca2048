#!/bin/sh
# Build ma1co/PMCADemo inside the Docker toolchain and print the resulting APK.
set -eu

ROOT=$(cd "$(dirname "$0")" && pwd)   # repository root
DEMO="$ROOT/external/PMCADemo"
IMAGE=pmca-build

# Pinned so that the result does not depend on when the script is run.
DEMO_COMMIT=12f34e49d48a1d9496ea3c2792911867ea4c985b   # 2017-03-03

if [ ! -d "$DEMO" ]; then
  # Fetch into a temporary directory first: an interrupted download must not
  # be mistaken for a finished one next time.
  rm -rf "$DEMO.tmp"
  git init -q "$DEMO.tmp"
  git -C "$DEMO.tmp" fetch -q --depth 1 https://github.com/ma1co/PMCADemo.git "$DEMO_COMMIT"
  git -C "$DEMO.tmp" checkout -q --detach FETCH_HEAD
  mv "$DEMO.tmp" "$DEMO"
elif [ "$(git -C "$DEMO" rev-parse HEAD)" != "$DEMO_COMMIT" ]; then
  echo "Note: $DEMO is not at the tested commit $DEMO_COMMIT; building it as it is." >&2
fi

# jcenter.bintray.com is gone. AGP 2.2.3 is still served by this mirror.
# The replacement is idempotent and only touches the project's build.gradle.
sed -i.bak 's|jcenter()|maven { url "https://maven.aliyun.com/repository/public" }|g' \
  "$DEMO/build.gradle" && rm -f "$DEMO/build.gradle.bak"

# Pin OpenMemories-Framework to the same version as gbcam/app/build.gradle.
# Keep the 7-digit form: JitPack has no working build for the longer hashes.
sed -i.bak '/OpenMemories-Framework/s|:-SNAPSHOT|:f8df350|' \
  "$DEMO/app/build.gradle" && rm -f "$DEMO/app/build.gradle.bak"

if ! docker image inspect "$IMAGE" >/dev/null 2>&1; then
  echo "Docker image $IMAGE not found. Build it first:" >&2
  echo "  docker build -t $IMAGE $ROOT" >&2
  exit 1
fi
"$ROOT/gradle-build.sh" "$DEMO"

find "$DEMO/app/build/outputs/apk" -name '*.apk' -print
