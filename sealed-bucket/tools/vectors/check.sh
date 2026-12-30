#!/bin/bash
# The interop matrix as a repository check (spec/FORMAT.md section 12): Kotlin (the package's classes, built here), Swift (the
# iPhone core's sources), JS (the viewer reads, js/test/helpers/seal.mjs seals) and Rust (when rust/ is in the tree) each seal the same 7
# objects with fresh salts and open every other's; then every signer signs vectors/sigv4. Prints the matrix; exits 1 on any red cell,
# 2 when the machine is too busy. Offline. Writes only under tmp/vectors-check.*, removed on exit. Never prints a key.
#
#   tools/vectors/check.sh
#
# Rust column: rust/ must build a host binary `gcb` speaking the protocol in tools/vectors/matrix.mjs, by default with
# `cargo build --offline --release --features fixed-salt --bin gcb` (VECTORS_RUST_CARGO_ARGS replaces the part after --release;
# VECTORS_RUST_DIR points at another crate).
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root"
SECONDS=0

load=$(uptime | awk '{print $(NF-2)}' | tr -d ,)
if [ "${load%.*}" -ge 8 ]; then echo "check.sh: the load is $load, try later"; exit 2; fi
executors=$(ps -A -o command= | grep -c "Gradle Test Executo[r]" || true)
if [ "$executors" -gt 1 ]; then echo "check.sh: $executors Gradle test runs are going, try later"; exit 2; fi

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
mkdir -p tmp
work=$(mktemp -d "$root/tmp/vectors-check.XXXXXX")
trap 'rm -rf "$work"' EXIT

echo "kotlin: building the package's classes and the Rust library the core calls through JNA"
if ! (cd kotlin && nice -n 15 ./gradlew --offline -q --max-workers=2 :core:compileKotlin :transport-jdk:compileKotlin :rust-bridge:hostLib) > "$work/gradle.log" 2>&1; then
  grep -v "FSEvents" "$work/gradle.log" | tail -20
  echo "kotlin: the build failed"
  exit 1
fi
m2="$HOME/.gradle/caches/modules-2/files-2.1"
kv=$(sed -n 's/.*"org.jetbrains.kotlin:kotlin-gradle-plugin:\([^"]*\)".*/\1/p' kotlin/build.gradle.kts)
jv=$(sed -n 's/^ *testImplementation("org.json:json:\([^"]*\)").*/\1/p' kotlin/core/build.gradle.kts)
stdlib=$(find "$m2/org.jetbrains.kotlin/kotlin-stdlib/$kv" -name "kotlin-stdlib-$kv.jar" -print -quit 2>/dev/null)
orgjson=$(find "$m2/org.json/json/$jv" -name "json-$jv.jar" -print -quit 2>/dev/null)
[ -n "$stdlib" ] && [ -n "$orgjson" ] || { echo "kotlin: kotlin-stdlib $kv or org.json $jv is not in the Gradle cache"; exit 1; }
classes=""
for d in $(find kotlin -maxdepth 5 -type d -path '*/build/classes/kotlin/main'); do classes="${classes:+$classes:}$d"; done
# The core seals and opens through libgcb_ffi (UniFFI over JNA): JNA's jar, and the host build of the library on JNA's path.
jnav=$(sed -n 's/^jnaVersion=//p' kotlin/gradle.properties)
jna=$(find "$m2/net.java.dev.jna/jna/$jnav" -name "jna-$jnav.jar" -print -quit 2>/dev/null)
[ -n "$jna" ] || { echo "kotlin: JNA $jnav is not in the Gradle cache"; exit 1; }
rustlib="$root/kotlin/rust-bridge/build"
cp="$classes:$stdlib:$orgjson:$jna"
# Quoted: the folder may have a space, and JAVA_TOOL_OPTIONS splits on spaces.
jna_opts="-Djna.library.path='$rustlib/host'"
mkdir -p "$work/java"
nice -n 15 "$JAVA_HOME/bin/javac" -nowarn -cp "$cp" -d "$work/java" tools/vectors/KotlinDriver.java

echo "swift: compiling the iPhone core"
if ! nice -n 15 swiftc -O -module-name GalleryCore -module-cache-path "$work/swift-cache" -o "$work/swift-driver" \
  swift/Sources/GalleryCore/*.swift tools/vectors/swift/main.swift > "$work/swiftc.log" 2>&1; then
  grep "error:" "$work/swiftc.log" | head -20
  echo "swift: the driver does not compile"
  exit 1
fi

rust_dir="${VECTORS_RUST_DIR:-$root/rust}"
rust_host=""
if [ -d "$rust_dir" ]; then
  echo "rust: building the host binary in $rust_dir"
  export PATH="$HOME/.cargo/bin:$PATH"
  read -r -a cargo_args <<< "${VECTORS_RUST_CARGO_ARGS:---features fixed-salt --bin gcb}"
  if ! (cd "$rust_dir" && CARGO_TARGET_DIR="$work/rust-target" ${CARGO_WRAP:-} nice -n 15 cargo build --offline --release -j 2 -q "${cargo_args[@]}") > "$work/cargo.log" 2>&1; then
    grep -E "^error" "$work/cargo.log" | head -10
    echo "rust: rust/ is here but its host binary gcb does not build (see the header of this script)"
    exit 1
  fi
  rust_host="$work/rust-target/release/gcb"
fi

status=0
VECTORS_WORK="$work" JAVA="$JAVA_HOME/bin/java" KOTLIN_CP="$work/java:$cp" JAVA_TOOL_OPTIONS="$jna_opts" SWIFT_DRIVER="$work/swift-driver" RUST_HOST="$rust_host" \
  nice -n 15 node tools/vectors/matrix.mjs || status=$?
echo "check.sh: ${SECONDS} s"
exit "$status"
