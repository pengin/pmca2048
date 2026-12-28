#!/bin/sh
# Run `gradle assembleDebug` for a project directory in the pmca-build image.
# Used by build-demo.sh and gbcam/build-gbcam.sh.
#
# Android Gradle Plugin 2.2.3 is only available from a third-party mirror,
# which sometimes answers with a server error. Downloads are therefore kept in
# the Docker volume "pmca-gradle", and a failed download is tried again.
# (To start over: docker volume rm pmca-gradle)
set -eu

PROJECT=$(cd "$1" && pwd)
ROOT=$(cd "$(dirname "$0")" && pwd)
TRIES=4

# Keep the debug keystore on the host: AGP creates debug.keystore here on the
# first build and reuses it, so every build is signed with the same key
# (a different key makes a same-package reinstall fail with error 100).
KEYSTORE_DIR="${PMCA_KEYSTORE_DIR:-$ROOT/.android}"   # git-ignored
mkdir -p "$KEYSTORE_DIR"
KEYSTORE_DIR=$(cd "$KEYSTORE_DIR" && pwd)   # docker -v needs an absolute path

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

# safe.directory: PMCADemo's build.gradle runs `git rev-list` for versionCode;
# in a Linux VM the mounted files are owned by the host user, which modern
# git refuses by default ("dubious ownership" -> empty version string).
try=1
while :; do
  { docker run --rm --platform linux/amd64 \
      -e GIT_CONFIG_COUNT=1 -e GIT_CONFIG_KEY_0=safe.directory -e GIT_CONFIG_VALUE_0='*' \
      -w /workspace -v "$PROJECT:/workspace" \
      -v "$KEYSTORE_DIR:/root/.android" -v pmca-gradle:/root/.gradle \
      pmca-build gradle assembleDebug 2>&1 && echo 0 > "$TMP/rc" || echo $? > "$TMP/rc"
  } | tee "$TMP/log"
  rc=$(cat "$TMP/rc")
  [ "$rc" -eq 0 ] && exit 0
  # Only downloads are worth another try; a compile error is not.
  grep -qE 'Could not (GET|HEAD|download)' "$TMP/log" || exit "$rc"
  [ "$try" -lt "$TRIES" ] || exit "$rc"
  echo "== download failed; trying again in $((try * 10)) s ($try/$((TRIES - 1))) ==" >&2
  sleep $((try * 10))
  try=$((try + 1))
done
