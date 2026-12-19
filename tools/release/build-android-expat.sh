#!/usr/bin/env bash
set -euo pipefail
NDK="${1:?Android NDK path required}"
OUT="${2:?jniLibs output path required}"
WORK="${TMPDIR:-/tmp}/qingjian-expat-arm64"
SRC="$WORK/src"
BUILD="$WORK/build"
mkdir -p "$WORK" "$OUT/arm64-v8a"
if [[ ! -f "$SRC/CMakeLists.txt" ]]; then
  rm -rf "$SRC" "$WORK/expat.tar.gz"
  mkdir -p "$SRC"
  curl --fail --location --retry 3 --output "$WORK/expat.tar.gz" https://github.com/libexpat/libexpat/releases/download/R_2_6_4/expat-2.6.4.tar.gz
  tar -xzf "$WORK/expat.tar.gz" --strip-components=1 -C "$SRC"
fi
cmake -S "$SRC" -B "$BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON \
  -DEXPAT_BUILD_TOOLS=OFF -DEXPAT_BUILD_EXAMPLES=OFF \
  -DEXPAT_BUILD_TESTS=OFF -DEXPAT_BUILD_DOCS=OFF
cmake --build "$BUILD" --config Release --parallel 2
LIB="$(find "$BUILD" -type f -name 'libexpat.so*' | head -n 1)"
test -n "$LIB"
cp "$LIB" "$OUT/arm64-v8a/libexpat.so.1"
