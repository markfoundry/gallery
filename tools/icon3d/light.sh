#!/bin/sh
# Writes the LIGHT launcher icon's colour layers (the icon the LauncherLight alias shows, docs/ICON.md "Light and dark").
#   tools/icon3d/light.sh                    Bloom sunrise, tile Day, glyph Daybreak (the sibling of the dark Ink / Afterglow)
#   tools/icon3d/light.sh <tile> <glyph>     another pair of icon 6 from the picker
# Writes ic_launcher_light_background.webp and ic_launcher_light_foreground.webp (432 px, lossless) to drawable-nodpi. The themed layer and the
# adaptive XML (mipmap-anydpi/ic_launcher_light.xml) are not touched; the dark icon comes from tools/icon3d/apply.sh.
# Needs macOS with swiftc and cwebp. Nothing is downloaded. Scratch files go to tmp/r5/light (untracked).
set -eu
root="$(cd "$(dirname "$0")/../.." && pwd)"
work="$root/tmp/r5"
res="$root/app/src/main/res/drawable-nodpi"
mkdir -p "$work/light"
if [ ! -x "$work/round5" ] || [ "$root/tools/icon3d/round5.swift" -nt "$work/round5" ]; then
  swiftc -O "$root/tools/icon3d/round5.swift" -o "$work/round5"
fi
what="$("$work/round5" pair 6 "${1:-Day}" "${2:-Daybreak}" "$work/light")" || { echo "$what" >&2; exit 1; }
cwebp -quiet -lossless -z 9 "$work/light/bg.png" -o "$res/ic_launcher_light_background.webp"
cwebp -quiet -lossless -z 9 "$work/light/fg.png" -o "$res/ic_launcher_light_foreground.webp"
echo "wrote the light layers: $what"
