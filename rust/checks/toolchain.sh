#!/bin/bash
# The toolchain checks, offline once the crates and wasm-bindgen-cli 0.2.131 are installed: the Android .so (size, 16 KB LOAD
# alignment, no socket imports), the iOS static libraries (size, and what an app pays once linked and dead-stripped), the
# wasm opener (size, a vector opened in node, its speed against WebCrypto), the UniFFI bindings (Swift linked for the simulator
# and run on this Mac, Kotlin compiled and run on this Mac through JNA) and 64 MiB sealed and opened on this Mac.
# Writes only under rust/target/checks. One cargo job at a time, each waiting for the load to fall under 8.
#
#   rust/checks/toolchain.sh          (ANDROID_NDK_HOME, VECTORS: the fixture set, default vectors/repo)
set -euo pipefail
export PATH="$HOME/.cargo/bin:$PATH"
cd "$(dirname "$0")/.."
R=$PWD; T=$R/target/checks; C=$R/checks; mkdir -p "$T"
VECTORS=${VECTORS:-$R/../vectors/repo}
AS="/Applications/Android Studio.app/Contents"
gate() { until [ "$(uptime | awk '{print int($(NF-2))}')" -lt 8 ]; do sleep 15; done; }
cg() { gate; nice -n 15 cargo "$@" -q -j 2 2>&1 | grep -E '^(error|warning)' || true; }
size() { wc -c < "$1" | tr -d ' '; }
gz() { gzip -9 -c "$1" | wc -c | tr -d ' '; }

# Android: arm64-v8a only, as the app ships.
gate; nice -n 15 cargo ndk -t arm64-v8a --platform 30 build -q --release -j 2 -p gcb-ffi --features uniffi 2>&1 | grep -E '^error' || true
SO=target/aarch64-linux-android/release/libgcb_ffi.so
NDKBIN=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/darwin-x86_64/bin
aligns=$("$NDKBIN/llvm-readelf" -lW $SO | awk '$1=="LOAD"{print $NF}' | sort -u | tr '\n' ' ')
net=$("$NDKBIN/llvm-nm" -D --undefined-only $SO | awk '{print $NF}' | sed 's/@.*//' | grep -E -x 'socket|connect|getaddrinfo|gethostbyname|send|sendto|recv|recvfrom|bind|listen|accept' | tr '\n' ' ' || true)
echo "android .so: $(size $SO) bytes, gzip $(gz $SO); LOAD align $aligns; socket imports: ${net:-none}"

# iOS: the static libraries, and the size of an empty program with and without the four calls linked in.
printf 'int main(void) { return 0; }\n' > "$T/base.c"
for plat in "iphoneos arm64-apple-ios17.0 aarch64-apple-ios" "iphonesimulator arm64-apple-ios17.0-simulator aarch64-apple-ios-sim"; do
  read -r sdk triple rt <<< "$plat"
  cg build --release -p gcb-ffi --features uniffi --target "$rt"
  SDK=$(xcrun --sdk "$sdk" --show-sdk-path 2>/dev/null)
  xcrun clang -Os -target "$triple" -isysroot "$SDK" -Wl,-dead_strip "$T/base.c" -o "$T/base-$rt" 2>/dev/null
  xcrun clang -Os -target "$triple" -isysroot "$SDK" -Wl,-dead_strip "$C/probe.c" "target/$rt/release/libgcb_ffi.a" -o "$T/probe-$rt" 2>/dev/null
  xcrun strip -x "$T/base-$rt" "$T/probe-$rt" 2>/dev/null
  echo "$rt: static lib $(size target/$rt/release/libgcb_ffi.a) bytes; linked and dead-stripped $(( $(size "$T/probe-$rt") - $(size "$T/base-$rt") )) bytes"
done

# wasm: the opener only, through wasm-bindgen for node.
cg build --release -p gcb-wasm --target wasm32-unknown-unknown
WASM=target/wasm32-unknown-unknown/release/gcb_wasm.wasm
rm -rf "$T/wasm" && wasm-bindgen --target nodejs --out-dir "$T/wasm" $WASM 2>/dev/null
echo "wasm: $(size $WASM) bytes from cargo, $(size "$T/wasm/gcb_wasm_bg.wasm") after wasm-bindgen (gzip $(gz "$T/wasm/gcb_wasm_bg.wasm")), JS glue $(size "$T/wasm/gcb_wasm.js")"
gate; nice -n 15 node "$C/wasm.mjs" "$T/wasm" "$VECTORS" "$R/.."

# UniFFI: bindings generated from the library, then Swift and Kotlin drivers open the vectors through them.
cg build -p gcb-ffi --features uniffi
cg build -p gcb-bindgen
rm -rf "$T/bindings"
for l in kotlin swift; do target/debug/uniffi-bindgen generate --library target/debug/libgcb_ffi.dylib --language $l --no-format --out-dir "$T/bindings/$l" > /dev/null; done
cg build --release -p gcb-ffi --features uniffi
B=$T/bindings/swift
swiftc_check() { nice -n 15 xcrun swiftc -O -module-name GcbCheck -module-cache-path "$T/mc" -Xcc -fmodule-map-file="$B/gcb_ffiFFI.modulemap" -I "$B" "$B/gcb_ffi.swift" "$C/main.swift" "$@" 2>&1 | grep error || true; }
gate; swiftc_check -target arm64-apple-ios17.0-simulator -sdk "$(xcrun --sdk iphonesimulator --show-sdk-path 2>/dev/null)" -L target/aarch64-apple-ios-sim/release -lgcb_ffi -o "$T/check-sim"
echo "swift, linked for the simulator: $(file -b "$T/check-sim" | cut -c1-32)"
swiftc_check -L target/release -lgcb_ffi -o "$T/check-mac"
"$T/check-mac" "$VECTORS"
# JNA 5.6.0 from the Gradle cache to compile; Android Studio's own JNA 5.17 (it has the arm64 macOS library) to run.
JNA=$(find "$HOME/.gradle/caches/modules-2/files-2.1/net.java.dev.jna/jna" -name 'jna-*.jar' -print -quit)
gate; JAVA_HOME="$AS/jbr/Contents/Home" nice -n 15 "$AS/plugins/Kotlin/kotlinc/bin/kotlinc" -nowarn -cp "$JNA" -d "$T/kt" "$T/bindings/kotlin/uniffi/gcb_ffi/gcb_ffi.kt" "$C/Main.kt" 2>&1 | grep error || true
"$AS/jbr/Contents/Home/bin/java" -Djna.nosys=true -Djna.boot.library.path="$AS/lib/jna/aarch64" -Djna.library.path=target/release \
  -cp "$T/kt:$AS/plugins/Kotlin/kotlinc/lib/kotlin-stdlib.jar:$AS/lib/util-8.jar" MainKt "$VECTORS" 2>&1 | grep -v WARNING

# Speed: 64 MiB as an original, in memory, 1 MiB pieces, best of 3; the shipped profile (s) and opt-level 3 (fast).
cg build --release -p gcb-host
cg build --profile fast -p gcb-host
for p in release fast; do
  gate
  for _ in 1 2 3; do echo '{"op":"bench","mib":64}' | target/$p/gcb; done | node -e '
    const r = require("fs").readFileSync(0, "utf8").trim().split("\n").map(JSON.parse);
    const best = (k) => Math.min(...r.map((x) => x[k])), mb = (ms) => Math.round((64 * 1.048576) / (ms / 1000));
    console.log(`64 MiB, ${process.argv[1]}: seal ${best("seal_ms")} ms (${mb(best("seal_ms"))} MB/s), open ${best("open_ms")} ms (${mb(best("open_ms"))} MB/s)`);' "$p"
done
