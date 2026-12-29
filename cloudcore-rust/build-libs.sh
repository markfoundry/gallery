#!/bin/bash
# INTERIM: the native libraries of the Rust format core, built from source (nothing binary is in git). Gradle runs this from
# :cloudcore-rust; it can be run by hand too. The Rust builder's rust/build-libs.sh replaces it: when that lands, build.gradle.kts
# calls it and this file goes.
#
#   cloudcore-rust/build-libs.sh android   libgcb_ffi.so for arm64-v8a, Android 11 and up, 16 KB pages: rust/target/aarch64-linux-android/release/
#   cloudcore-rust/build-libs.sh host      libgcb_ffi.dylib for the JVM tests on this Mac: rust/target/release/
#
# Offline and locked: a crate that is not in ~/.cargo, or a Cargo.lock that does not match, fails the build instead of fetching.
# One cargo job at a time (-j 2, nice), and it waits for the machine's one-minute load to fall under 8 first.
set -euo pipefail
export PATH="$HOME/.cargo/bin:$PATH"
cd "$(dirname "$0")/../rust"

# The libraries ship in the app: keep this machine's folders (the home folder names a person) out of the panic locations inside them.
export RUSTFLAGS="${RUSTFLAGS:-} --remap-path-prefix=$HOME=/build"

until [ "$(uptime | awk '{print int($(NF-2))}')" -lt 8 ]; do sleep 15; done

case "${1:-}" in
  android)
    if [ -z "${ANDROID_NDK_HOME:-}" ]; then
      sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
      [ -n "$sdk" ] || sdk="$(sed -n 's/^sdk\.dir=//p' ../local.properties 2>/dev/null | head -1)"
      [ -n "$sdk" ] || sdk="$HOME/Library/Android/sdk"
      export ANDROID_NDK_HOME="$sdk/ndk/28.2.13676358"   # r28: 16 KB LOAD alignment by default
    fi
    [ -d "$ANDROID_NDK_HOME" ] || { echo "build-libs.sh: no NDK at $ANDROID_NDK_HOME" >&2; exit 1; }
    exec nice -n 15 cargo ndk -t arm64-v8a --platform 30 build --release --offline --locked -j 2 -p gcb-ffi --features uniffi
    ;;
  host)
    exec nice -n 15 cargo build --release --offline --locked -j 2 -p gcb-ffi --features uniffi
    ;;
  *)
    echo "usage: cloudcore-rust/build-libs.sh android|host" >&2
    exit 2
    ;;
esac
