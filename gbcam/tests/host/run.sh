#!/bin/sh
# Test the native core on a Linux PC: builds libgbcam.so for the host with the
# same sources as Android.mk and drives it from Java through the real JNI API.
#   ./run.sh /path/to/2048.gb          (needs gcc and JDK 8 or later)
#   SANITIZE=1 ./run.sh ...            (also with AddressSanitizer)
set -eu

ROM=$1
HERE=$(cd "$(dirname "$0")" && pwd)
GBCAM=$(cd "$HERE/../.." && pwd)
NATIVE="$GBCAM/native"
JDK=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
mkdir "$OUT/classes" "$OUT/saves"

CFLAGS="-std=gnu99 -fcommon -fPIC -shared -g -O1 -w -DIS_LITTLE_ENDIAN"
PRELOAD=
if [ -n "${SANITIZE:-}" ]; then
  CFLAGS="$CFLAGS -fsanitize=address"
  PRELOAD=$(gcc -print-file-name=libasan.so)
fi

# Take the source list from Android.mk so the two builds cannot drift apart.
SRCS=$(sed -n '/^LOCAL_SRC_FILES/,/^LOCAL_LDLIBS/p' "$NATIVE/Android.mk" | grep -oE '[a-z0-9_/]+\.c')
(cd "$NATIVE" && gcc $CFLAGS -I"$HERE/include" -I"$JDK/include" -I"$JDK/include/linux" -I. \
  -o "$OUT/libgbcam.so" $SRCS -lpthread)
javac -encoding UTF-8 -d "$OUT/classes" \
  "$GBCAM/app/src/main/java/com/pengin/gbcam/Native.java" \
  "$GBCAM/app/src/main/java/com/pengin/gbcam/SaveFiles.java" "$HERE/CoreTest.java"

# The JVM uses SIGSEGV itself, and never frees everything at exit.
LC_ALL=C.UTF-8 LD_PRELOAD=$PRELOAD ASAN_OPTIONS=handle_segv=0:detect_leaks=0 \
  java -Djava.library.path="$OUT" -cp "$OUT/classes" com.pengin.gbcam.CoreTest "$ROM" "$OUT/saves"
