#!/usr/bin/env bash
# Builds the release bundle and APK, then checks them the way Play will see them. One screen of PASS / FAIL at the end.
#
#   tools/play/verify-release.sh [--no-build] [--keep] [--allow-no-jna]
#
#   --no-build      check the .aab and .apk that are already in app/build/outputs (after a build you ran yourself)
#   --keep          keep tmp/verify/ (the manifest dump, the bundletool .apks) for reading
#   --allow-no-jna  a NOT INSTALLABLE build: the JNA line warns instead of failing (without JNA every cloud call refuses on a phone)
#
# Without keystore.properties (tools/play/make-upload-key.sh) the bundle is built with `-Pplay.localBundle=true`, signed with the
# DEBUG key, and the SIGNING line FAILS on purpose: such a bundle is for inspection, Play rejects it. Exit code 0 only when every
# line passes. No password is read or printed; the signing line prints the certificate's SHA-256 fingerprint only.
# What to do when a line fails: docs/play/BUILD-AND-RELEASE.md, "When a check fails".
set -uo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
here="$root/tools/play"
work="$root/tmp/verify"
min_target=36                  # Play's minimum targetSdk for new apps and updates (developer.android.com/google/play/requirements/target-sdk)
size_limit_mb=200              # Play's limit for the base module download of a bundle: warn above it
build=1
keep=0
allow_no_jna=0
for arg in "$@"; do
  case "$arg" in
    --no-build) build=0 ;;
    --keep) keep=1 ;;
    --allow-no-jna) allow_no_jna=1 ;;
    -h|--help) sed -n '2,14p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) echo "unknown option: $arg" >&2; exit 2 ;;
  esac
done

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -n "$sdk" ] || sdk="$(sed -n 's/^sdk\.dir=//p' "$root/local.properties" 2>/dev/null | head -1)"
[ -n "$sdk" ] || sdk="$HOME/Library/Android/sdk"
tools_dir="$(find "$sdk/build-tools" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -1)"
aapt2="$tools_dir/aapt2"
keytool="$JAVA_HOME/bin/keytool"
bundletool() { "$here/bundletool.sh" "$@" 2>&1 | grep -v -e '^WARNING' -e '^INFO'; return "${PIPESTATUS[0]}"; }

# The Rust format layer's native library, built from sealed-bucket/rust/ by Gradle (:rust-bridge) and packed by the app.
rust_script="$root/sealed-bucket/rust/build-libs.sh"
rust_built="$root/sealed-bucket/rust/target/libs/android/arm64-v8a/libgcb_ffi.so"   # where the script puts it without --out
rust_name="lib/arm64-v8a/libgcb_ffi.so"
aab="$root/app/build/outputs/bundle/release/app-release.aab"
apk="$root/app/build/outputs/apk/release/app-release.apk"
mapping="$root/app/build/outputs/mapping/release/mapping.txt"
symbols="$root/app/build/outputs/native-debug-symbols/release/native-debug-symbols.zip"
size_of() { wc -c < "$1" | tr -d ' '; }
prop() { sed -n "s/^$1=//p" "$root/gradle.properties" | head -1; }

names=(); verdicts=(); notes=()
record() { names+=("$1"); verdicts+=("$2"); notes+=("$3"); }
pass() { record "$1" PASS "$2"; }
fail() { record "$1" FAIL "$2"; }

mkdir -p "$work"
[ "$allow_no_jna" -eq 1 ] && echo "!!! --allow-no-jna: checking a NOT INSTALLABLE build (no JNA: the format layer cannot load on a phone) !!!"
local_bundle=0
if [ ! -f "$root/keystore.properties" ]; then local_bundle=1; fi

# ---------------------------------------------------------------- build
if [ "$build" -eq 1 ]; then
  echo "Building (this takes a few minutes) ..."
  flags=(); [ "$local_bundle" -eq 1 ] && flags+=("-Pplay.localBundle=true")
  [ "$allow_no_jna" -eq 1 ] && flags+=("-Pjna.missing.ok=true")
  (cd "$root" && ./gradlew --offline -q :app:bundleRelease :app:assembleRelease "${flags[@]}") > "$work/build.log" 2>&1
  rc=$?
  if [ "$rc" -ne 0 ]; then fail "BUILD" "gradle exit $rc, see tmp/verify/build.log"; else pass "BUILD" "bundleRelease and assembleRelease"; fi
fi
for f in "$aab" "$apk"; do
  [ -f "$f" ] || fail "ARTEFACT" "missing ${f#"$root"/}"
done

if [ -f "$aab" ] && [ -f "$apk" ]; then
  # ------------------------------------------------------------ versions
  badging="$("$aapt2" dump badging "$apk" 2>/dev/null)"
  vcode="$(sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" <<<"$badging" | head -1)"
  vname="$(sed -n "s/.*versionName='\([^']*\)'.*/\1/p" <<<"$badging" | head -1)"
  if [ "$vcode" = "$(prop appVersionCode)" ] && [ "$vname" = "$(prop appVersionName)" ]; then
    pass "VERSION" "versionCode $vcode, versionName $vname (gradle.properties)"
  else
    fail "VERSION" "apk says $vcode / $vname, gradle.properties says $(prop appVersionCode) / $(prop appVersionName)"
  fi

  # ------------------------------------------------------------ debuggable, targetSdk, permissions, exported components
  if grep -q "application-debuggable" <<<"$badging"; then fail "DEBUGGABLE" "the release apk is debuggable"; else pass "DEBUGGABLE" "false"; fi
  bundletool dump manifest --bundle="$aab" > "$work/manifest.xml"
  out="$(python3 "$here/check-manifest.py" "$work/manifest.xml" --min-target "$min_target" 2>&1)"; rc=$?
  tsdk="$(sed -n 's/^PASS  targetSdkVersion \([0-9]*\).*/\1/p' <<<"$out")"
  if [ "$rc" -eq 0 ]; then pass "MANIFEST" "targetSdk ${tsdk:-?}, $(grep -c '^PASS' <<<"$out") checks, permissions and exported components equal the reviewed list"
  else fail "MANIFEST" "$(grep '^FAIL\|^ERROR' <<<"$out" | head -3 | tr '\n' ';')"; fi
  "$aapt2" dump permissions "$apk" > "$work/apk-permissions.txt" 2>/dev/null
  out="$(python3 "$here/check-manifest.py" --apk-permissions "$work/apk-permissions.txt" 2>&1)"; rc=$?
  if [ "$rc" -eq 0 ]; then pass "APK PERMISSIONS" "equal the reviewed list"; else fail "APK PERMISSIONS" "$(head -2 <<<"$out" | tr '\n' ';')"; fi

  # ------------------------------------------------------------ 16 KB, arm64 only
  out="$(python3 "$here/check-16kb.py" "$apk" "$aab" 2>&1)"; rc=$?
  if [ "$rc" -eq 0 ]; then pass "16 KB PAGES" "$(grep -c '^PASS ' <<<"$out") libraries in apk and aab aligned"; else fail "16 KB PAGES" "$(grep -A1 '^FAIL' <<<"$out" | head -3 | tr '\n' ';')"; fi
  abis_aab="$(unzip -Z1 "$aab" | sed -n 's|^base/lib/\([^/]*\)/.*|\1|p' | sort -u | tr '\n' ' ')"
  abis_apk="$(unzip -Z1 "$apk" | sed -n 's|^lib/\([^/]*\)/.*|\1|p' | sort -u | tr '\n' ' ')"
  if [ "$abis_aab" = "arm64-v8a " ] && [ "$abis_apk" = "arm64-v8a " ]; then pass "ARM64 ONLY" "native code: arm64-v8a"; else fail "ARM64 ONLY" "aab: $abis_aab apk: $abis_apk"; fi

  # ------------------------------------------------------------ the Rust library: one copy, aligned, built from this source, no way to a socket
  aab_libs="$(unzip -Z1 "$aab")"   # a list in a variable: `unzip | grep -q` would fail under pipefail
  apk_libs="$(unzip -Z1 "$apk")"
  n_apk="$(grep -c -x "$rust_name" <<<"$apk_libs")"; n_aab="$(grep -c -x "base/$rust_name" <<<"$aab_libs")"
  if [ "$n_apk" -ne 1 ] || [ "$n_aab" -ne 1 ]; then
    fail "RUST LIB" "libgcb_ffi.so must be in the apk and the aab exactly once (apk $n_apk, aab $n_aab)"
  elif ! grep -q "libgcb_ffi.so" <<<"$(python3 "$here/check-16kb.py" "$apk" "$aab" 2>&1 | grep '^PASS')"; then
    fail "RUST LIB" "check-16kb.py does not list libgcb_ffi.so as aligned: the 16 KB lines above would not cover it"
  else
    ndk_bin="$(find "$sdk/ndk" -maxdepth 6 -type d -path '*prebuilt/*/bin' 2>/dev/null | sort -V | tail -1)"
    shipped_sha="$(unzip -p "$apk" "$rust_name" | shasum -a 256 | cut -d' ' -f1)"
    # What the phone can reach from this library: any socket, resolver or send/receive import would break the promise that only net/ opens a connection.
    sockets="$(unzip -p "$apk" "$rust_name" > "$work/libgcb_ffi.so" && "$ndk_bin/llvm-nm" -D --undefined-only "$work/libgcb_ffi.so" 2>/dev/null | awk '{print $NF}' | sed 's/@.*//' | grep -E -x 'socket|connect|getaddrinfo|gethostbyname|send|sendto|recv|recvfrom|bind|listen|accept' | tr '\n' ' ')"
    fresh_log="$work/rust-fresh.log"
    if [ ! -x "$ndk_bin/llvm-nm" ]; then
      fail "RUST LIB" "no NDK llvm-nm under $sdk/ndk: cannot read the library's imports"
    elif [ -n "$sockets" ]; then
      fail "RUST LIB" "libgcb_ffi.so imports $sockets"
    elif ! "$rust_script" android > "$fresh_log" 2>&1; then
      fail "RUST LIB" "a fresh build of the library failed, see tmp/verify/rust-fresh.log"
    elif [ "$(shasum -a 256 "$rust_built" | cut -d' ' -f1)" != "$shipped_sha" ]; then
      fail "RUST LIB" "the library in the apk (SHA-256 $shipped_sha) is not the one sealed-bucket/rust/ builds now ($(shasum -a 256 "$rust_built" | cut -d' ' -f1))"
    else
      pass "RUST LIB" "one libgcb_ffi.so, $(size_of "$work/libgcb_ffi.so") bytes, aligned, no socket import, equals a fresh build: SHA-256 $shipped_sha"
    fi
  fi

  # ------------------------------------------------------------ JNA, which the Rust library is called through: its native part once and aligned, its classes kept
  jna_name="lib/arm64-v8a/libjnidispatch.so"
  n_apk="$(grep -c -x "$jna_name" <<<"$apk_libs")"; n_aab="$(grep -c -x "base/$jna_name" <<<"$aab_libs")"
  if [ "$n_apk" -ne 1 ] || [ "$n_aab" -ne 1 ]; then
    jna_problem="libjnidispatch.so must be in the apk and the aab exactly once (apk $n_apk, aab $n_aab)"
  elif ! grep -q "libjnidispatch.so" <<<"$(python3 "$here/check-16kb.py" "$apk" "$aab" 2>&1 | grep '^PASS')"; then
    jna_problem="check-16kb.py does not list libjnidispatch.so as aligned"
  elif ! [ -s "$mapping" ]; then
    jna_problem="no R8 mapping to read the kept classes from"
  elif missing="$(for c in com.sun.jna.Native com.sun.jna.Structure com.markfoundry.sealedbucket.ffi.UniffiLib; do
      grep -q -F -x "$c -> $c:" "$mapping" || printf '%s ' "$c"; done)"; [ -n "$missing" ]; then
    # R8 writes "name -> name:" for a class it kept under its own name; JNA and the bindings are found by name, so a renamed one fails on a phone.
    jna_problem="not kept under their own names in the release dex: $missing"
  else
    jna_problem=""
  fi
  if [ -z "$jna_problem" ]; then
    pass "JNA" "one libjnidispatch.so, aligned, and com.sun.jna.Native in the dex"
  elif [ "$allow_no_jna" -eq 1 ]; then
    record "JNA" WARN "NOT INSTALLABLE (--allow-no-jna): $jna_problem"
  else
    fail "JNA" "$jna_problem: without JNA every cloud call refuses on a phone (--allow-no-jna for a build that is never installed)"
  fi

  # ------------------------------------------------------------ the splits a phone gets, and their sizes
  spec="$work/device-arm64.json"
  echo '{"supportedAbis":["arm64-v8a"],"supportedLocales":["en"],"deviceFeatures":[],"glExtensions":[],"screenDensity":420,"sdkVersion":36}' > "$spec"
  rm -f "$work/app.apks"
  if bundletool build-apks --bundle="$aab" --output="$work/app.apks" --device-spec="$spec" --aapt2="$aapt2" > "$work/build-apks.log" 2>&1; then
    out="$(python3 "$here/check-16kb.py" "$work/app.apks" 2>&1)"; rc=$?
    if [ "$rc" -eq 0 ]; then pass "16 KB SPLITS" "the apks bundletool makes for an arm64 phone: $(grep -c '^PASS ' <<<"$out") libraries aligned"; else fail "16 KB SPLITS" "$(grep -A1 '^FAIL' <<<"$out" | head -3 | tr '\n' ';')"; fi
    dl="$(bundletool get-size total --apks="$work/app.apks" --device-spec="$spec" | sed -n '2p' | cut -d, -f1)"
    parts="$(unzip -l "$work/app.apks" | awk '/splits\/.*\.apk/ {printf "%s %.1f MB, ", $4, $1/1048576}' | sed 's|splits/||g;s|, $||')"
    if [ -n "$dl" ] && [ "$dl" -le $((size_limit_mb * 1048576)) ]; then
      pass "SIZE" "aab $(( $(size_of "$aab") / 1048576 )) MB, download for an arm64 phone $(( dl / 1048576 )) MB; installed splits: $parts"
    else
      fail "SIZE" "download size '${dl:-unknown}' bytes (limit ${size_limit_mb} MB)"
    fi
  else
    fail "SPLITS" "bundletool build-apks failed, see tmp/verify/build-apks.log"
  fi

  # ------------------------------------------------------------ mapping and symbols, no debug code
  aab_entries="$(unzip -Z1 "$aab")"   # a list in a variable: `unzip | grep -q` would fail under pipefail (grep stops early, unzip gets SIGPIPE)
  if [ -s "$mapping" ] && grep -q 'com.android.tools.build.obfuscation/proguard.map' <<<"$aab_entries"; then
    pass "MAPPING" "mapping.txt $(( $(size_of "$mapping") / 1048576 )) MB, also inside the aab (Play reads it from there)"
  else
    fail "MAPPING" "mapping.txt missing or not in the aab: R8 did not run"
  fi
  if [ -s "$symbols" ]; then
    # libgcb_ffi.so is built strip = true (sealed-bucket/rust/Cargo.toml), so the zip has no symbols for it and a crash frame inside it has no function name.
    syms="$(unzip -Z1 "$symbols")"
    if grep -q 'libgcb_ffi.so.sym' <<<"$syms"; then rust_syms="libgcb_ffi.so has its symbols too"; else rust_syms="none for libgcb_ffi.so (cargo strips it): a crash inside it shows no function names"; fi
    pass "NATIVE SYMBOLS" "native-debug-symbols.zip made ($(grep -c '\.sym$' <<<"$syms") symbol files; $rust_syms)"
  else
    record "NATIVE SYMBOLS" WARN "no native-debug-symbols.zip"
  fi
  if [ -s "$mapping" ] && grep -q -E 'Harness|DebugFaceModels|VaultDebugActivity|TestOnlyNetworkHook|Oracle|\.oracle\.' "$mapping"; then
    fail "NO DEBUG CODE" "a debug-only class is in the release mapping (harness, debug model or the format oracle)"
  else
    pass "NO DEBUG CODE" "no harness, debug model or format oracle class in the release"
  fi

  # ------------------------------------------------------------ signing: the fingerprint only
  cert="$("$keytool" -printcert -jarfile "$aab" 2>/dev/null)"
  owner="$(sed -n 's/^Owner: //p' <<<"$cert" | head -1)"
  sha="$(sed -n 's/^[[:space:]]*SHA256: //p' <<<"$cert" | head -1)"
  if [ -z "$sha" ]; then
    fail "SIGNING" "the aab carries no readable signature"
  elif grep -q -i 'Android Debug' <<<"$owner"; then
    fail "SIGNING" "DEBUG key (CN=Android Debug), SHA-256 $sha. Play rejects it: run tools/play/make-upload-key.sh, then build again"
  else
    pass "SIGNING" "upload key, SHA-256 $sha (compare with the fingerprint make-upload-key.sh printed)"
  fi
fi

# ---------------------------------------------------------------- summary
echo
echo "================ release check ================"
failed=0
for i in "${!names[@]}"; do
  printf '%-4s  %-16s %s\n' "${verdicts[$i]}" "${names[$i]}" "${notes[$i]}"
  [ "${verdicts[$i]}" = FAIL ] && failed=$((failed + 1))
done
echo "==============================================="
if [ "$failed" -eq 0 ]; then echo "RESULT: PASS"; else echo "RESULT: FAIL ($failed)"; fi
[ "$allow_no_jna" -eq 1 ] && echo "!!! --allow-no-jna was given: do not install this build on a phone !!!"
[ "$keep" -eq 1 ] || rm -f "$work/app.apks"
exit $(( failed > 0 ))
