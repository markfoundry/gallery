#!/bin/sh
# Applies one icon set to the app:  tools/icon3d/apply.sh <1-6> [round]     (round defaults to round5)
# Copies docs/brand/<round>/<n>/ into the adaptive icon layers, the themed layer and the store image.
set -eu
n="${1:?usage: tools/icon3d/apply.sh <1-6> [round4|round5]}"
round="${2:-round5}"
root="$(cd "$(dirname "$0")/../.." && pwd)"
src="$root/docs/brand/$round/$n"
[ -d "$src" ] || { echo "no set $n in docs/brand/$round" >&2; exit 1; }
for f in background.webp foreground.webp monochrome.xml icon-512.png masks.png; do
  [ -f "$src/$f" ] || { echo "$round set $n is missing $f" >&2; exit 1; }
done
cp "$src/background.webp" "$root/app/src/main/res/drawable-nodpi/ic_launcher_background.webp"
cp "$src/foreground.webp" "$root/app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp"
cp "$src/monochrome.xml" "$root/app/src/main/res/drawable/ic_launcher_monochrome.xml"
cp "$src/icon-512.png" "$root/docs/brand/icon-512.png"
cp "$src/masks.png" "$root/docs/brand/icon-masks.png"
echo "applied $round set $n ($(cat "$src/concept.txt")). Rebuild the brand kit and site files for it separately."
