#!/bin/sh
# Applies one round-4 icon set to the app:  tools/icon3d/apply.sh <1-6>
# Copies docs/brand/round4/<n>/ into the adaptive icon layers, the themed layer and the store image.
set -eu
n="${1:?usage: tools/icon3d/apply.sh <1-6>}"
root="$(cd "$(dirname "$0")/../.." && pwd)"
src="$root/docs/brand/round4/$n"
[ -d "$src" ] || { echo "no set $n in docs/brand/round4" >&2; exit 1; }
cp "$src/background.webp" "$root/app/src/main/res/drawable-nodpi/ic_launcher_background.webp"
cp "$src/foreground.webp" "$root/app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp"
cp "$src/monochrome.xml" "$root/app/src/main/res/drawable/ic_launcher_monochrome.xml"
cp "$src/icon-512.png" "$root/docs/brand/icon-512.png"
cp "$src/masks.png" "$root/docs/brand/icon-masks.png"
echo "applied set $n ($(cat "$src/concept.txt")). Rebuild the brand kit and site files for it separately."
