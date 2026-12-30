#!/bin/bash
# The Kotlin bindings, generated from the built library and compared with the checked-in file (as PACKAGE_API.md is). Also
# fails when the generator is not stable between two runs, when uniffi.toml's package was not applied, or when the shipped
# library could seal with a given salt (gcb-core's fixed-salt feature). Offline and locked; one cargo job (-j 2, nice).
#
#   rust/checks/bindings.sh            fails on a stale checked-in file and prints the difference
#   rust/checks/bindings.sh --write    writes the checked-in file
set -euo pipefail
export PATH="$HOME/.cargo/bin:$PATH" CARGO_NET_OFFLINE=true
cd "$(dirname "$0")/.."
R=$PWD; T=$R/target/checks/bindings
PKG=com/markfoundry/sealedbucket/ffi
CHECKED=$R/../kotlin/rust-bridge/src/generated/kotlin/$PKG/gcb_ffi.kt
fail() { echo "bindings: $*" >&2; exit 1; }
case "$(uname)" in Darwin) LIB=target/debug/libgcb_ffi.dylib ;; *) LIB=target/debug/libgcb_ffi.so ;; esac

until [ "$(uptime | awk '{print int($(NF-2))}')" -lt 8 ]; do sleep 15; done
nice -n 15 cargo build --offline --locked -q -j 2 -p gcb-ffi --features uniffi
nice -n 15 cargo build --offline --locked -q -j 2 -p gcb-bindgen

if nice -n 15 cargo tree --offline --locked -q -p gcb-ffi --features uniffi -e normal,build,features -i gcb-core | grep -q 'fixed-salt'; then
  fail "the library is built with gcb-core's fixed-salt feature: it could seal with a given salt"
fi

gen() { rm -rf "$1"; target/debug/uniffi-bindgen generate --library "$LIB" --language kotlin --no-format --out-dir "$1" > /dev/null; }
gen "$T/a"
gen "$T/b"
NEW=$T/a/$PKG/gcb_ffi.kt
[ -f "$NEW" ] || fail "no bindings under $PKG: rust/ffi/uniffi.toml was not applied"
grep -qx 'package com.markfoundry.sealedbucket.ffi' "$NEW" || fail "the bindings are not in com.markfoundry.sealedbucket.ffi"
diff -r -q "$T/a" "$T/b" > /dev/null || fail "two runs of the generator differ"

if [ "${1:-}" = "--write" ]; then
  mkdir -p "$(dirname "$CHECKED")"
  cp "$NEW" "$CHECKED"
  echo "bindings: written ($(wc -l < "$CHECKED" | tr -d ' ') lines, sha256 $(shasum -a 256 "$CHECKED" | cut -c1-16))"
elif cmp -s "$NEW" "$CHECKED"; then
  echo "bindings: current ($(wc -l < "$CHECKED" | tr -d ' ') lines, generator stable over two runs, no fixed-salt)"
else
  diff -u "$CHECKED" "$NEW" | head -60 || true
  fail "the checked-in file is stale: run rust/checks/bindings.sh --write"
fi
