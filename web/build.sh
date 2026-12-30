#!/bin/bash
# The viewer as plain files for a static host (Pages, Netlify, any server of plain files): exactly the files the share service's
# deploy.sh uploads (viewer_files in sealed-bucket/service/common.sh), lib/ (a link to the package's js/lib) as real files, and the
# committed viewer-config.json, a placeholder to fill in with your bucket (deploy.sh writes its own). No dev/, notes, tests or links.
# No npm and no step but the copy.
#
#   web/build.sh [out]     out defaults to web/dist (ignored by git)
#
# A build holds an empty .viewer-build. An existing out is replaced only when it is empty, or when it holds that marker, nothing a
# build does not write at its top (a copy of a build into a site with its own files keeps the marker) and no .git anywhere. Refused:
# web/viewer and any folder inside it or inside lib's target; a folder that is or holds the repository, the viewer or lib's target;
# and in any git checkout (this one or another) its root, and any folder git does not ignore or tracks a file in.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
# pwd -P keeps a leading // (POSIX leaves it to the system), which would get past every string check below.
case $here in //*) here="${here#/}" ;; esac
repo="$(cd "$here/.." && pwd -P)"
viewer="$here/viewer"
out="${1:-$here/dist}"
# A relative out starts with ./, so cd never reads it as an option, - as OLDPWD, or looks it up in CDPATH.
case $out in /*) ;; *) out="./$out" ;; esac
marker=.viewer-build
fail() { echo "build.sh: $*" >&2; exit 1; }

common="$repo/sealed-bucket/service/common.sh"
[ -f "$common" ] || fail "no $common: the package is not there (git submodule update --init)"
. "$common"
files="$(viewer_files "$viewer")"
lib="$(cd "$viewer/lib" && pwd -P)"
# What a build writes at its top, one name per line between newlines: the first part of each listed file, the config placeholder
# when the viewer has one, and the marker. An existing build may hold these names and no others.
nl='
'
tops="$nl$marker$nl$(printf '%s\n' "$files" | sed 's|/.*||' | LC_ALL=C sort -u)$nl"
if [ -f "$viewer/viewer-config.json" ]; then tops="${tops}viewer-config.json$nl"; fi

# Two guards, each with a case of its own (web/test/build.test.mjs): the slash is cut, so the checks of out see its real name
# (test -e is false for "file/", and -L follows "link/"; a lone / stays); and the link check runs again on dest, the path the
# build works on, which the shell resolves (cd) where the kernel would not (sym/../link).
while [ "${#out}" -gt 1 ] && [ "${out%/}" != "$out" ]; do out="${out%/}"; done
[ ! -L "$out" ] || fail "$out is a link: name the folder itself"
[ ! -e "$out" ] || [ -d "$out" ] || fail "$out is not a folder"
parent="$(cd -- "$(dirname -- "$out")" 2> /dev/null && pwd -P)" || fail "there is no folder $(dirname -- "$out")"
case $parent in //*) parent="${parent#/}" ;; esac
# The last part names the folder: . or .. would name another one (and is never resolved here, so link/. stays a link's name).
name="$(basename -- "$out")"
case $name in . | .. | /) fail "$out ends in . or .. or is /: name the folder itself" ;; esac
dest="${parent%/}/$name"
[ ! -L "$dest" ] || fail "$out is a link: name the folder itself"
[ ! -e "$dest" ] || [ -d "$dest" ] || fail "$out is not a folder"
case "$dest/" in
  "$viewer/"* | "$lib/"*) fail "$out is the viewer or inside it, or inside lib's target ($lib): build somewhere else" ;;
esac
holds() { case "$1/" in "$dest/"*) fail "$out is or holds $2 ($1): build somewhere else" ;; esac; }
holds "$repo" "the repository"
holds "$viewer" "the viewer"
holds "$lib" "lib's target"
# Inside any git checkout: never its root, only a folder its patterns ignore (--no-index) and nothing tracked in it, each rule on its
# own. A path inside a submodule is refused too (check-ignore stops there with 128).
# The checkout is looked up from out itself when it exists, so a folder that is a checkout of its own is found as one.
base="$parent"
if [ -d "$dest" ]; then base="$dest"; fi
if top="$(git -C "$base" rev-parse --show-toplevel 2> /dev/null)" && top="$(cd "$top" && pwd -P)"; then
  [ "$dest" != "$top" ] || fail "$out is the root of the git checkout $top"
  rel="${dest#"$top"/}"
  git -C "$top" check-ignore -q --no-index -- "$rel/" 2> /dev/null || fail "$out is a folder git does not ignore (in $top): build into web/dist, or into a folder git ignores"
  [ -z "$(git -C "$top" ls-files --recurse-submodules -- ":(literal)$rel")" ] || fail "git tracks files in $out: not removing it"
fi
# An existing folder: read once (one that cannot be read is not taken for an empty one), then the checks of its top, and only then
# the search below it for a .git, so a stray marker in a big folder never sets off a walk of it.
entries=""
if [ -d "$dest" ]; then entries="$(ls -A "$dest")" || fail "could not read $out: not removing it"; fi
if [ -n "$entries" ]; then
  { [ -f "$dest/$marker" ] && [ ! -L "$dest/$marker" ]; } || fail "$out is not an earlier build of the viewer (no $marker): not removing it"
  extra=""
  while IFS= read -r entry; do
    case "$tops" in *"$nl$entry$nl"*) ;; *) extra="$extra $entry" ;; esac
  done <<< "$entries"
  [ -z "$extra" ] || fail "$out holds what a build does not write:$extra (not removing it)"
  gits="$(find "$dest" -name .git -print -prune)" || fail "could not read all of $out: not removing it"
  [ -z "$gits" ] || fail "$out holds a git repository (.git): not removing it"
fi

rm -rf "$dest"
mkdir -p "$dest"
: > "$dest/$marker"
while IFS= read -r file; do
  mkdir -p "$dest/$(dirname -- "$file")"
  cp "$viewer/$file" "$dest/$file"
done <<< "$files"
if [ -f "$viewer/viewer-config.json" ]; then cp "$viewer/viewer-config.json" "$dest/viewer-config.json"; fi
echo "build.sh: the viewer is in $dest"
