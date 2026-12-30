#!/bin/bash
# Builds the gcb interop host (rust/host, with fixed-salt) that RustVsOracleTest's host subject drives, and prints its path. Offline,
# crates.io only, niced, two jobs, inside one of the machine's shared cargo slots (CARGO_LOCK, the main checkout's tmp/cargo-lock.sh).
# A planted-bug run passes a scratch copy of rust/.
#
#   kotlin/oracle/build-host.sh [rust dir, default rust/] [target dir, default tmp/oracle-target]
#   (cd kotlin && ./gradlew :oracle:test -Poracle.gcb=<printed path>)
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"   # the package root (this file is in kotlin/oracle)
rust_dir="${1:-$root/rust}"
target="${2:-$root/tmp/oracle-target}"
lock="${CARGO_LOCK:-$HOME/markLab/gallery/tmp/cargo-lock.sh}"
export PATH="$HOME/.cargo/bin:$PATH"
(cd "$rust_dir" && CARGO_TARGET_DIR="$target" zsh "$lock" nice -n 15 cargo build --offline --locked --release -j 2 -q --features fixed-salt --bin gcb) >&2
echo "$target/release/gcb"
