#!/usr/bin/env bash
set -euo pipefail

# Pinned mirror snapshot of Google's Animated Noto Emoji Lottie JSON files.
# The animation files themselves are CC BY 4.0; see the generated NOTICE.
REVISION="1982a36bb8fb0a3b8791fccc815d91fb72f3e390"
ARCHIVE="$RUNNER_TEMP/noto-emoji-dotlottie-${REVISION}.zip"
DEST="apps/android/app/src/main/assets/noto-emoji"
mkdir -p "$DEST"

curl --fail --location --retry 3 --retry-delay 2 \
  "https://codeload.github.com/quarrel/noto-emoji-dotlottie/zip/${REVISION}" \
  --output "$ARCHIVE"

unzip -q -j "$ARCHIVE" '*/noto-anim-lottie.json/*.json' -d "$DEST"
COUNT="$(find "$DEST" -maxdepth 1 -type f -name '*.json' | wc -l | tr -d ' ')"
if [[ "$COUNT" -lt 800 ]]; then
  echo "Expected at least 800 bundled animated emoji assets, found $COUNT" >&2
  exit 1
fi
for required in 1f600.json 1f602.json 1f44d.json 1f389.json; do
  test -s "$DEST/$required" || { echo "Missing required animated emoji asset: $required" >&2; exit 1; }
done

cat > "$DEST/NOTICE.md" <<'NOTICE'
Animated Noto Emoji
Copyright Google LLC.
Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0):
https://creativecommons.org/licenses/by/4.0/

Official project: https://googlefonts.github.io/noto-emoji-animation/
The Lottie JSON assets in this directory are redistributed from the pinned
snapshot of https://github.com/quarrel/noto-emoji-dotlottie
(commit 1982a36bb8fb0a3b8791fccc815d91fb72f3e390), which mirrors the
Google-provided Lottie JSON files. The files are used offline and converted
to animated GIF at runtime by Qingjian.
NOTICE

echo "Bundled $COUNT offline Noto Emoji Lottie animations"
du -sh "$DEST"
