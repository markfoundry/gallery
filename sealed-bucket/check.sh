#!/bin/bash
# Every check of the package, each exit code read: a name guard, the API page, the node suites (the JS core, the share service,
# b2-check), then the Kotlin suites (kotlin/), the Swift core, the Rust workspace and the interop vectors. Prints one line per step
# and exits 1 when any step fails. Offline; it needs a JDK 17 or newer, python3, node, swift and cargo, and nothing installed for
# the package. Waits while the machine is busy (1-minute load 8 or more) before each heavy step.
#
#   ./check.sh            everything
#   ./check.sh --quick    the name guard, the API page and the node suites only
set -uo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
cd "$root" || exit 2
quick=0
case "${1:-}" in
  "") ;;
  --quick) quick=1 ;;
  *) echo "check.sh: unknown argument $1 (try --quick)"; exit 2 ;;
esac
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
mkdir -p tmp
log="$(mktemp -d "$root/tmp/check.XXXXXX")"
failed=0
step() { if [ "$2" -eq 0 ]; then echo "check.sh: $1: PASS"; else echo "check.sh: $1: FAIL (rc $2, log in tmp/$(basename "$log"))"; failed=1; fi; }
wait_quiet() { until [ "$(uptime | awk '{print int($(NF-2))}')" -lt 8 ]; do echo "check.sh: busy, waiting"; sleep 60; done; }

# The publisher is markfoundry: no person's name in any text file (built from parts, so this file does not match itself). LICENSE
# is the one exception: its Required Notice line is part of the licence text.
person="priy""anshu|gar""g|priy""ans-hu"
git grep -I -n -i -w -E "$person" -- ':!LICENSE' > "$log/names.txt" 2>&1
rc=$?
# git grep: 1 is no match, 0 a match, more an error.
if [ $rc -eq 1 ]; then step "no person's name" 0; else step "no person's name" 1; fi

python3 -I -B tools/package-api/package_api.py --check > "$log/api-check.txt" 2>&1
step "PACKAGE_API.md current" $?
python3 -I -B tools/package-api/test_package_api.py > "$log/api-tests.txt" 2>&1
step "package_api tests" $?

for suite in js/test service/test tools/b2-check/test; do
  node --test --test-reporter=tap "$suite/*.test.mjs" > "$log/node-${suite//\//-}.txt" 2>&1
  step "node $suite" $?
done

if [ $quick -eq 0 ]; then
  wait_quiet
  (cd kotlin && nice -n 15 ./gradlew --offline -q --max-workers=2 --continue :core:test :transport-jdk:test :rust-bridge:test :oracle:test) > "$log/kotlin.txt" 2>&1
  step "kotlin suites" $?
  wait_quiet
  nice -n 15 swift test > "$log/swift.txt" 2>&1
  step "swift test" $?
  wait_quiet
  (cd rust && PATH="$HOME/.cargo/bin:$PATH" nice -n 15 cargo test --workspace --offline -j 2) > "$log/cargo.txt" 2>&1
  step "cargo test" $?
  wait_quiet
  tools/vectors/check.sh > "$log/vectors.txt" 2>&1
  step "vectors" $?
fi

if [ $failed -eq 0 ]; then rm -rf "$log"; echo "check.sh: PASS"; exit 0; fi
echo "check.sh: FAIL"
exit 1
