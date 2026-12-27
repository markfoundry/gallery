#!/bin/sh
# Rebuilds the round-5 layer sets docs/brand/round5/<1|2|4|6>/ (each icon in its round-5 colours)
# and the brand kit of the final icon.
#   tools/icon3d/round5.sh [name]        name is the app name on the lockups, default "Photos"
# Needs the macOS SDK (swiftc), cwebp and python3. Scratch files go to tmp/r5 (untracked). The last step puts the mark and the favicon inline in
# site/index.html (tools/icon3d/site_inline.py): the page loads nothing.
# The app's own icon layers are written by tools/icon3d/apply.sh, the picker by tools/icon3d/round5-picker.py.
set -eu
root="$(cd "$(dirname "$0")/../.." && pwd)"
work="$root/tmp/r5"
mkdir -p "$work"
swiftc -O "$root/tools/icon3d/round5.swift" -o "$work/round5"
"$work/round5" "$work"
for pair in 1:leafbloom 2:aperture 4:peakhill 6:bloomsunrise; do
  n="${pair%%:*}"; key="${pair#*:}"
  dst="$root/docs/brand/round5/$n"
  mkdir -p "$dst"
  cwebp -quiet -lossless -z 9 "$work/$key-bg.png" -o "$dst/background.webp"
  cwebp -quiet -lossless -z 9 "$work/$key-fg.png" -o "$dst/foreground.webp"
  cp "$work/$key-mono.xml" "$dst/monochrome.xml"
  cp "$work/$key-512.png" "$dst/icon-512.png"
  cp "$work/$key-masks.png" "$dst/masks.png"
  echo "$key" > "$dst/concept.txt"
done
"$work/round5" kit "$root/docs/brand" "$root/site" "${1:-Photos}"
python3 "$root/tools/icon3d/site_inline.py"
echo "built docs/brand/round5/{1,2,4,6} and the brand kit in docs/brand and site"
