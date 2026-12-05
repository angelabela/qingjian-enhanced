#!/usr/bin/env bash
# Download and verify the Android-only runtime asset bundle published by this repository.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
TAG="android-runtime-assets-v1"
REPO="angelabela/qingjian-enhanced"
ASSET="qingjian-android-runtime-assets.tar.gz"
EXPECTED_SHA256="c9a4a23dd8b985b499a6ab1d6184e0db5d4e053d2445d8fa17f7c96fc9faa176"
CACHE="$ROOT/target/android-runtime-assets"
DEST="$ROOT/assets/android-runtime"

mkdir -p "$CACHE"
rm -f "$CACHE/$ASSET"
if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
  if ! gh release download "$TAG" --repo "$REPO" --pattern "$ASSET" --dir "$CACHE"; then
    echo "gh could not read the repository release; falling back to the public release URL." >&2
    rm -f "$CACHE/$ASSET"
  fi
fi
if [[ ! -s "$CACHE/$ASSET" ]]; then
  curl -fL --retry 3 --retry-all-errors \
    -o "$CACHE/$ASSET" \
    "https://github.com/$REPO/releases/download/$TAG/$ASSET"
fi

if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_SHA256="$(sha256sum "$CACHE/$ASSET" | cut -d' ' -f1)"
else
  ACTUAL_SHA256="$(shasum -a 256 "$CACHE/$ASSET" | cut -d' ' -f1)"
fi
[[ "$ACTUAL_SHA256" == "$EXPECTED_SHA256" ]] || {
  echo "Android runtime asset checksum mismatch: expected $EXPECTED_SHA256, got $ACTUAL_SHA256" >&2
  exit 1
}

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
tar -xzf "$CACHE/$ASSET" -C "$TMP"
test -s "$TMP/noto-emoji/catalog-ids.txt"
test -s "$TMP/noto-emoji/LICENSE.txt"
test -s "$TMP/data/handwriting/ochw_model_fp16.safetensors"
test -s "$TMP/data/handwriting/char_index.json"
N="$(find "$TMP/noto-emoji" -maxdepth 1 -type f -name '*.json' | wc -l)"
test "$N" -ge 500
rm -rf "$DEST"
mkdir -p "$DEST"
mv "$TMP/noto-emoji" "$DEST/noto-emoji"
mv "$TMP/data/handwriting" "$DEST/handwriting"
echo "Android runtime assets ready: $N Noto Emoji animations; handwriting model and index verified."
echo "Runtime assets source: $REPO Release $TAG"
