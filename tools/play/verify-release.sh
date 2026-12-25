#!/usr/bin/env bash
# Builds the release bundle and APK, then checks them the way Play will see them. One screen of PASS / FAIL at the end.
#
#   tools/play/verify-release.sh [--no-build] [--keep]
#
#   --no-build   check the .aab and .apk that are already in app/build/outputs (after a build you ran yourself)
#   --keep       keep tmp/verify/ (the manifest dump, the bundletool .apks) for reading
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
for arg in "$@"; do
  case "$arg" in
    --no-build) build=0 ;;
    --keep) keep=1 ;;
    -h|--help) sed -n '2,13p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) echo "unknown option: $arg" >&2; exit 2 ;;
  esac
done

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -n "$sdk" ] || sdk="$(sed -n 's/^sdk\.dir=//p' "$root/local.properties" 2>/dev/null | head -1)"
[ -n "$sdk" ] || sdk="$HOME/Library/Android/sdk"
tools_dir="$(find "$sdk/build-tools" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -1)"
aapt2="$tools_dir/aapt2"
apksigner="$tools_dir/apksigner"
keytool="$JAVA_HOME/bin/keytool"
bundletool() { "$here/bundletool.sh" "$@" 2>&1 | grep -v -e '^WARNING' -e '^INFO'; return "${PIPESTATUS[0]}"; }

aab="$root/app/build/outputs/bundle/release/app-release.aab"
apk="$root/app/build/outputs/apk/release/app-release.apk"
mapping="$root/app/build/outputs/mapping/release/mapping.txt"
symbols="$root/app/build/outputs/native-debug-symbols/release/native-debug-symbols.zip"
prop() { sed -n "s/^$1=//p" "$root/gradle.properties" | head -1; }

names=(); verdicts=(); notes=()
record() { names+=("$1"); verdicts+=("$2"); notes+=("$3"); }
pass() { record "$1" PASS "$2"; }
fail() { record "$1" FAIL "$2"; }

mkdir -p "$work"
local_bundle=0
if [ ! -f "$root/keystore.properties" ]; then local_bundle=1; fi

# ---------------------------------------------------------------- build
if [ "$build" -eq 1 ]; then
  echo "Building (this takes a few minutes) ..."
  flags=(); [ "$local_bundle" -eq 1 ] && flags+=("-Pplay.localBundle=true")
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
      pass "SIZE" "aab $(( $(stat -f %z "$aab") / 1048576 )) MB, download for an arm64 phone $(( dl / 1048576 )) MB; installed splits: $parts"
    else
      fail "SIZE" "download size '${dl:-unknown}' bytes (limit ${size_limit_mb} MB)"
    fi
  else
    fail "SPLITS" "bundletool build-apks failed, see tmp/verify/build-apks.log"
  fi

  # ------------------------------------------------------------ mapping and symbols, no debug code
  if [ -s "$mapping" ] && unzip -Z1 "$aab" | grep -q 'com.android.tools.build.obfuscation/proguard.map'; then
    pass "MAPPING" "mapping.txt $(( $(stat -f %z "$mapping") / 1048576 )) MB, also inside the aab (Play reads it from there)"
  else
    fail "MAPPING" "mapping.txt missing or not in the aab: R8 did not run"
  fi
  if [ -s "$symbols" ]; then pass "NATIVE SYMBOLS" "native-debug-symbols.zip made"; else record "NATIVE SYMBOLS" WARN "no native-debug-symbols.zip"; fi
  if [ -s "$mapping" ] && grep -q -E 'Harness|DebugFaceModels|VaultDebugActivity|TestOnlyNetworkHook' "$mapping"; then
    fail "NO DEBUG CODE" "a debug-only class is in the release mapping"
  else
    pass "NO DEBUG CODE" "no harness or debug model class in the release"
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
  if [ -x "$apksigner" ]; then
    apk_sha="$("$apksigner" verify --print-certs "$apk" 2>/dev/null | sed -n 's/.*certificate SHA-256 digest: //p' | head -1)"
    [ -z "$apk_sha" ] || notes+=("apk signer SHA-256 $apk_sha") && true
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
[ "$keep" -eq 1 ] || rm -f "$work/app.apks"
exit $(( failed > 0 ))
