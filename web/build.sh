#!/bin/bash
# The viewer as plain files for a static host (the share service's bucket, Pages, Netlify): web/viewer copied with its links
# followed, so lib/ (a link to the package's js/lib) arrives as real files. No npm and no step but the copy.
#
#   web/build.sh [out]     out defaults to web/dist (ignored by git); an existing out must be an earlier build
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="${1:-$here/dist}"
fail() { echo "build.sh: $*" >&2; exit 1; }
[ -f "$here/viewer/lib/stream.js" ] || fail "no viewer/lib/stream.js: the package's js/lib is not there (git submodule update --init)"
[ ! -e "$out" ] || [ -f "$out/index.html" ] || fail "$out is not an earlier build of the viewer: not removing it"
rm -rf "$out"
cp -RL "$here/viewer" "$out"
[ -f "$out/lib/stream.js" ] && [ ! -L "$out/lib" ] && [ ! -L "$out/lib/stream.js" ] || fail "lib/ was not copied as plain files"
echo "build.sh: the viewer is in $out"
