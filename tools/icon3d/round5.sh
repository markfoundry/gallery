#!/bin/sh
# Renders the six round-5 icons and builds docs/brand/round5/<1-6>/ and the pick sheet.
#   tools/icon3d/round5.sh
# Needs the macOS SDK (swiftc) and cwebp. Scratch files go to tmp/r5 (untracked).
set -eu
root="$(cd "$(dirname "$0")/../.." && pwd)"
work="$root/tmp/r5"
mkdir -p "$work"
swiftc -O "$root/tools/icon3d/round5.swift" -o "$work/round5"
"$work/round5" "$work"
n=0
for key in leafbloom aperture threelobes peakhill splitsunrise bloomsunrise; do
  n=$((n + 1))
  dst="$root/docs/brand/round5/$n"
  mkdir -p "$dst"
  cwebp -quiet -lossless -z 9 "$work/$key-bg.png" -o "$dst/background.webp"
  cwebp -quiet -lossless -z 9 "$work/$key-fg.png" -o "$dst/foreground.webp"
  cp "$work/$key-mono.xml" "$dst/monochrome.xml"
  cp "$work/$key-512.png" "$dst/icon-512.png"
  cp "$work/$key-masks.png" "$dst/masks.png"
  echo "$key" > "$dst/concept.txt"
done
cp "$work/pick-sheet.png" "$root/docs/brand/round5-pick-sheet.png"
echo "built docs/brand/round5/1..$n and docs/brand/round5-pick-sheet.png"
