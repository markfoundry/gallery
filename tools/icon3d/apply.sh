#!/bin/sh
# Applies one icon set to the app.
#   tools/icon3d/apply.sh <1-6> [round]                  the set as built (round defaults to round5)
#   tools/icon3d/apply.sh <1|2|4|6> round5 <tile> <glyph>   a colour pair, e.g. apply.sh 1 round5 Amber Cream
# Copies the adaptive icon layers, the themed layer, the store image and the mask sheet.
# A colour pair is rendered on the spot (needs swiftc and cwebp; scratch files in tmp/r5/apply).
set -eu
usage="usage: tools/icon3d/apply.sh <n> [round4|round5] [<tile> <glyph>]"
n="${1:?$usage}"
round="${2:-round5}"
root="$(cd "$(dirname "$0")/../.." && pwd)"
src="$root/docs/brand/$round/$n"
[ -d "$src" ] || { echo "no set $n in docs/brand/$round" >&2; exit 1; }
[ -f "$src/monochrome.xml" ] || { echo "$round set $n is missing monochrome.xml" >&2; exit 1; }
res="$root/app/src/main/res"
if [ $# -ge 3 ]; then
  [ "$round" = round5 ] && [ $# -eq 4 ] || { echo "$usage" >&2; exit 1; }
  work="$root/tmp/r5"
  mkdir -p "$work/apply"
  if [ ! -x "$work/round5" ] || [ "$root/tools/icon3d/round5.swift" -nt "$work/round5" ]; then
    swiftc -O "$root/tools/icon3d/round5.swift" -o "$work/round5"
  fi
  what="$("$work/round5" pair "$n" "$3" "$4" "$work/apply")" || { echo "$what" >&2; exit 1; }
  cwebp -quiet -lossless -z 9 "$work/apply/bg.png" -o "$res/drawable-nodpi/ic_launcher_background.webp"
  cwebp -quiet -lossless -z 9 "$work/apply/fg.png" -o "$res/drawable-nodpi/ic_launcher_foreground.webp"
  cp "$work/apply/512.png" "$root/docs/brand/icon-512.png"
  cp "$work/apply/masks.png" "$root/docs/brand/icon-masks.png"
else
  for f in background.webp foreground.webp icon-512.png masks.png; do
    [ -f "$src/$f" ] || { echo "$round set $n is missing $f" >&2; exit 1; }
  done
  cp "$src/background.webp" "$res/drawable-nodpi/ic_launcher_background.webp"
  cp "$src/foreground.webp" "$res/drawable-nodpi/ic_launcher_foreground.webp"
  cp "$src/icon-512.png" "$root/docs/brand/icon-512.png"
  cp "$src/masks.png" "$root/docs/brand/icon-masks.png"
  what="$round set $n ($(cat "$src/concept.txt"))"
fi
cp "$src/monochrome.xml" "$res/drawable/ic_launcher_monochrome.xml"
echo "applied $what. Rebuild the brand kit and site files for it separately."
