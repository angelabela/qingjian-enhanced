#!/usr/bin/env bash
set -euo pipefail
NDK="${1:?Android NDK path required}"
export ANDROID_NDK_ROOT="$NDK"
OUT="${2:?jniLibs output path required}"
WORK="${TMPDIR:-/tmp}/qingjian-expat-arm64"
SRC="$WORK/src"
BUILD="$WORK/build"
OPENSSL_WORK="${TMPDIR:-/tmp}/qingjian-openssl-3-arm64"
OPENSSL_SRC="$OPENSSL_WORK/src"
OPENSSL_BUILD="$OPENSSL_WORK/build"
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
cp "$LIB" "$OUT/arm64-v8a/libexpat.so"


# libsrt.so in FFmpeg 0.18.1 links against OpenSSL 3's libcrypto.so.3.
# Build the Android arm64 shared library and stage it beside Expat so runtime init
# can copy both missing transitive dependencies into FFmpeg's private usr/lib.
mkdir -p "$OPENSSL_WORK" "$OUT/arm64-v8a"
if [[ ! -f "$OPENSSL_SRC/Configure" ]]; then
  rm -rf "$OPENSSL_SRC" "$OPENSSL_WORK/openssl.tar.gz"
  mkdir -p "$OPENSSL_SRC"
  curl --fail --location --retry 3 --output "$OPENSSL_WORK/openssl.tar.gz" https://www.openssl.org/source/openssl-3.0.17.tar.gz
  tar -xzf "$OPENSSL_WORK/openssl.tar.gz" --strip-components=1 -C "$OPENSSL_SRC"
fi
mkdir -p "$OPENSSL_BUILD"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
CLANG="$TOOLCHAIN/bin/clang"
TARGET="aarch64-linux-android26"
SYSROOT="$TOOLCHAIN/sysroot"
export CC="$CLANG --target=$TARGET --sysroot=$SYSROOT"
export CXX="$TOOLCHAIN/bin/clang++ --target=$TARGET --sysroot=$SYSROOT"
export AR="$TOOLCHAIN/bin/llvm-ar"
export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
export CFLAGS="--target=$TARGET --sysroot=$SYSROOT -fPIC"
export LDFLAGS="--target=$TARGET --sysroot=$SYSROOT"
(
  cd "$OPENSSL_SRC"
  # OpenSSL's android-arm64 target expects the removed NDK GCC wrapper.
  # Use its linux-aarch64 build configuration with current NDK Clang instead.
  ./Configure linux-aarch64 --prefix="$OPENSSL_BUILD/install" no-tests shared
  make -j2 build_libs
)
OPENSSL_LIB="$(find "$OPENSSL_SRC" "$OPENSSL_BUILD" -type f \( -name 'libcrypto.so.3' -o -name 'libcrypto.so' \) | head -n 1)"
test -n "$OPENSSL_LIB"
cp "$OPENSSL_LIB" "$OUT/arm64-v8a/libcrypto.so"

# FFmpeg 0.18.1 bundles libx265.so with a DT_NEEDED entry for
# libandroid-posix-semaphore.so. Build the Termux MIT-licensed compatibility
# implementation for Android arm64 and package it for FFmpeg's private usr/lib.
SEMAPHORE_WORK="${TMPDIR:-/tmp}/qingjian-posix-semaphore-arm64"
SEMAPHORE_SRC="$SEMAPHORE_WORK/semaphore.c"
mkdir -p "$SEMAPHORE_WORK"
curl --fail --location --retry 3 --output "$SEMAPHORE_SRC" \\
  https://raw.githubusercontent.com/termux/termux-packages/0cb89e24e5d872af1d4cd84f452100a45d3696a0/packages/libandroid-posix-semaphore/semaphore.c
# Use the app-private cache directory for named semaphores; /data/local/tmp is
# not writable from an ordinary application sandbox.
sed -i 's|^#define SEM_PREFIX .*|#define SEM_PREFIX "/data/data/app.qingjian.inputmethod/cache/sem."|' "$SEMAPHORE_SRC"
"$CLANG" --target="$TARGET" --sysroot="$SYSROOT" -fPIC -O2 \\
  -Dsem_open=libandroid_sem_open \\
  -Dsem_close=libandroid_sem_close \\
  -Dsem_unlink=libandroid_sem_unlink \\
  -shared -pthread -Wl,-soname,libandroid-posix-semaphore.so \\
  -o "$OUT/arm64-v8a/libandroid-posix-semaphore.so" "$SEMAPHORE_SRC"
test -s "$OUT/arm64-v8a/libandroid-posix-semaphore.so"

