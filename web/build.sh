#!/bin/bash
# The viewer as plain files for a static host (Pages, Netlify, any server of plain files): exactly the files the share service's
# deploy.sh uploads (viewer_files in sealed-bucket/service/common.sh), lib/ (a link to the package's js/lib) as real files, and the
# committed viewer-config.json, a placeholder to fill in with your bucket (deploy.sh writes its own). No dev/, notes, tests or links.
# No npm and no step but the copy.
#
#   web/build.sh [out]     out defaults to web/dist (ignored by git)
#
# A build holds an empty .viewer-build, and an existing out is replaced only when it holds one (or is empty): any other folder is
# left as it is. Refused: web/viewer and any folder inside it or inside lib's target, and inside this repository any folder that git
# does not ignore or tracks a file in.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
repo="$(cd "$here/.." && pwd -P)"
viewer="$here/viewer"
out="${1:-$here/dist}"
marker=.viewer-build
fail() { echo "build.sh: $*" >&2; exit 1; }

common="$repo/sealed-bucket/service/common.sh"
[ -f "$common" ] || fail "no $common: the package is not there (git submodule update --init)"
. "$common"
files="$(viewer_files "$viewer")"
lib="$(cd "$viewer/lib" && pwd -P)"

[ ! -L "$out" ] || fail "$out is a link: name the folder itself"
[ ! -e "$out" ] || [ -d "$out" ] || fail "$out is not a folder"
parent="$(cd "$(dirname "$out")" 2> /dev/null && pwd -P)" || fail "there is no folder $(dirname "$out")"
dest="$parent/$(basename "$out")"
case "$dest/" in
  "$viewer/"* | "$lib/"*) fail "$out is the viewer or inside it, or inside lib's target ($lib): build somewhere else" ;;
esac
if [ "$dest" = "$repo" ]; then fail "$out is the repository"; fi
in_git=0
if git -C "$repo" rev-parse --is-inside-work-tree > /dev/null 2>&1; then in_git=1; fi
case "$in_git $dest/" in
  "1 $repo/"*)
    rel="${dest#"$repo"/}"
    # Ignored by the patterns alone (--no-index), and nothing tracked in it: each rule on its own. A path inside a submodule is
    # refused too (check-ignore stops there with 128).
    git -C "$repo" check-ignore -q --no-index -- "$rel/" 2> /dev/null || fail "$out is a folder git does not ignore: build into web/dist, or outside the repository"
    [ -z "$(git -C "$repo" ls-files --recurse-submodules -- ":(literal)$rel")" ] || fail "git tracks files in $out: not removing it"
    ;;
esac
if [ -d "$dest" ] && [ -n "$(ls -A "$dest")" ] && { [ ! -f "$dest/$marker" ] || [ -L "$dest/$marker" ]; }; then
  fail "$out is not an earlier build of the viewer (no $marker): not removing it"
fi

rm -rf "$dest"
mkdir -p "$dest"
: > "$dest/$marker"
while IFS= read -r file; do
  mkdir -p "$dest/$(dirname "$file")"
  cp "$viewer/$file" "$dest/$file"
done <<< "$files"
if [ -f "$viewer/viewer-config.json" ]; then cp "$viewer/viewer-config.json" "$dest/viewer-config.json"; fi
echo "build.sh: the viewer is in $dest"
