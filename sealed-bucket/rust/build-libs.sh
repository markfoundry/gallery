#!/bin/bash
# The native libraries of the Rust format core, built from source: nothing binary is in git. Gradle's :rust-bridge runs
# this (its Exec tasks declare core/src, ffi/src, both Cargo.toml and Cargo.lock as inputs); it can be run by hand.
#
#   rust/build-libs.sh android [--out DIR]   DIR/arm64-v8a/libgcb_ffi.so (default DIR rust/target/libs/android)
#   rust/build-libs.sh host [--out DIR]      DIR/libgcb_ffi.dylib, macOS arm64, for the JVM tests (default rust/target/libs/host;
#                                            load this copy: cargo's own in target/release still has its build path inside)
#
# Android: arm64-v8a only, API 30 (the app's minSdk), NDK 28.2.13676358 exactly (16 KB LOAD alignment by default). The copy
# is refused when a LOAD segment is not 16 KB aligned or the library imports a socket call.
# Both: the release profile (opt-level 3, LTO, stripped) with panic = "unwind", so a Rust panic reaches Kotlin as UniFFI's
# InternalException for that one call instead of ending the app, and the JVM tests load a library built as the phone's is.
# Offline and locked: a crate missing from ~/.cargo or a Cargo.lock that does not match fails instead of fetching. One cargo
# job (-j 2, nice), after the one-minute load falls under 8; CARGO_WRAP, when set, is a command put before cargo (a slot lock).
# Prints each library's size and SHA-256. The build machine's home folder (a person's name) is remapped out of the panic
# locations, and a library that still holds it is refused.
set -euo pipefail
export PATH="$HOME/.cargo/bin:$PATH" CARGO_PROFILE_RELEASE_PANIC=unwind CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$HOME=/home"
NDK_VERSION=28.2.13676358
fail() { echo "build-libs.sh: $*" >&2; exit 1; }

what=${1:-}
[ $# -eq 1 ] || { [ $# -eq 3 ] && [ "$2" = "--out" ]; } || fail "usage: rust/build-libs.sh android|host [--out DIR]"
# --out is read from where the script was called; the default is under rust/target.
OUT=$(if [ $# -eq 3 ]; then mkdir -p "$3" && cd "$3" && pwd; else cd "$(dirname "$0")" && echo "$PWD/target/libs/$what"; fi)
cd "$(dirname "$0")"

until [ "$(uptime | awk '{print int($(NF-2))}')" -lt 8 ]; do sleep 15; done
# shellcheck disable=SC2086 # CARGO_WRAP is a command and its arguments
cargo() { ${CARGO_WRAP:-} nice -n 15 "$HOME/.cargo/bin/cargo" "$@"; }
report() { echo "$1: $(wc -c < "$2" | tr -d ' ') bytes, sha256 $(shasum -a 256 "$2" | cut -d' ' -f1)"; }
nameless() { ! LC_ALL=C grep -a -q -F "$HOME/" "$1" || fail "$1 holds the build machine's home folder"; }

case "$what" in
  android)
    if [ -z "${ANDROID_NDK_HOME:-}" ]; then
      sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
      # The package's own Gradle build (kotlin/), then the build that holds the package as a folder (the app's root).
      for props in ../kotlin/local.properties ../../local.properties; do
        [ -n "$sdk" ] || [ ! -f "$props" ] || sdk=$(sed -n 's/^sdk\.dir=//p' "$props" | head -1)
      done
      export ANDROID_NDK_HOME=${sdk:-$HOME/Library/Android/sdk}/ndk/$NDK_VERSION
    fi
    grep -qx "Pkg.Revision = $NDK_VERSION" "$ANDROID_NDK_HOME/source.properties" 2>/dev/null || fail "no NDK $NDK_VERSION at $ANDROID_NDK_HOME"
    cargo ndk -t arm64-v8a --platform 30 build --release --offline --locked -q -j 2 -p gcb-ffi --features uniffi
    SO=target/aarch64-linux-android/release/libgcb_ffi.so
    BIN=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/darwin-x86_64/bin
    aligns=$("$BIN/llvm-readelf" -lW "$SO" | awk '$1=="LOAD"{print $NF}' | sort -u | tr '\n' ' ')
    [ "$aligns" = "0x4000 " ] || fail "LOAD alignment is ${aligns}not 0x4000 only"
    net=$("$BIN/llvm-nm" -D --undefined-only "$SO" | awk '{print $NF}' | sed 's/@.*//' \
      | grep -E -x 'socket|connect|getaddrinfo|gethostbyname|send|sendto|recv|recvfrom|bind|listen|accept' | tr '\n' ' ' || true)
    [ -z "$net" ] || fail "the library imports socket calls: $net"
    nameless "$SO"
    mkdir -p "$OUT/arm64-v8a"
    cp "$SO" "$OUT/arm64-v8a/libgcb_ffi.so"
    report "android arm64-v8a (LOAD align 0x4000, no socket imports)" "$OUT/arm64-v8a/libgcb_ffi.so"
    ;;
  host)
    [ "$(uname -s) $(uname -m)" = "Darwin arm64" ] || fail "the host library is built on an arm64 Mac"
    cargo build --release --offline --locked -q -j 2 -p gcb-ffi --features uniffi
    mkdir -p "$OUT"
    cp target/release/libgcb_ffi.dylib "$OUT/libgcb_ffi.dylib"
    # The linker names the dylib by its absolute build path; the copy gets a plain name (and its ad hoc signature again).
    install_name_tool -id @rpath/libgcb_ffi.dylib "$OUT/libgcb_ffi.dylib" 2> /dev/null
    codesign -f -s - "$OUT/libgcb_ffi.dylib" 2> /dev/null
    nameless "$OUT/libgcb_ffi.dylib"
    [ "$(lipo -archs "$OUT/libgcb_ffi.dylib")" = "arm64" ] || fail "the host library is not arm64"
    report "host macOS arm64" "$OUT/libgcb_ffi.dylib"
    ;;
  *) fail "usage: rust/build-libs.sh android|host [--out DIR]" ;;
esac
