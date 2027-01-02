#!/bin/bash
# The rebuild drill's helper (docs/REBUILD_DRILL.md). Emulator only: every adb call names emulator-5556 and is refused unless its
# AVD is stax_test, so a phone that is plugged in is never touched. The bucket is the package's fake S3 server on this computer.
#
#   tools/drill/drill.sh bucket            start the fake bucket (foreground; needs the package's transport-jdk built, as assembleDebug leaves it)
#   tools/drill/drill.sh ask <command>     mark | stats | ls | rm <key> | quit, answered by the running bucket
#   tools/drill/drill.sh probe <name> [am extras...]   start the drill harness with one probe (arm adds the bucket's port itself)
#   tools/drill/drill.sh setup [code]      the app's setup against the bucket: a new repository, or the one there with its code
#   tools/drill/drill.sh adb <args...>     adb for the emulator, after the AVD check
#
# State (the port, the commands, the answers) is in tmp/drill/control under the repository.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
control="$root/tmp/drill/control"
serial=emulator-5556
pkg=com.markfoundry.gallery
bucket=drill-bucket
region=us-west-004
# Not secrets: the fake server's own, made up here, and it holds nothing but the drill's synthetic photos.
key_id=DRILLKEYID0001
key_secret=drill-bucket-not-a-secret

emu() {
  local avd
  avd=$(adb -s "$serial" shell getprop ro.boot.qemu.avd_name | tr -d '\r')
  [ "$avd" = "stax_test" ] || { echo "drill.sh: $serial is not the AVD stax_test (got '$avd'), nothing done" >&2; exit 1; }
  adb -s "$serial" "$@"
}

case "${1:-}" in
  bucket)
    java_home="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
    stdlib=$(find "$HOME/.gradle/caches/modules-2" -name 'kotlin-stdlib-2*.jar' | sort | tail -1)
    [ -n "$stdlib" ] || { echo "drill.sh: no kotlin-stdlib jar in the Gradle cache" >&2; exit 1; }
    pk="$root/sealed-bucket/kotlin"
    cp="$pk/transport-jdk/build/classes/kotlin/testFixtures:$pk/transport-jdk/build/classes/kotlin/main:$pk/core/build/classes/kotlin/testFixtures:$pk/core/build/classes/kotlin/main:$stdlib"
    [ -d "$pk/transport-jdk/build/classes/kotlin/testFixtures" ] || { echo "drill.sh: build first (./gradlew :app:assembleDebug)" >&2; exit 1; }
    mkdir -p "$control"
    exec "$java_home/bin/java" -Xmx1g -cp "$cp" "$root/tools/drill/DrillBucket.java" "$bucket" "$region" "$key_id" "$key_secret" "$control"
    ;;
  ask)
    shift
    rm -f "$control/out"
    echo "$*" > "$control/cmd.tmp" && mv "$control/cmd.tmp" "$control/cmd"
    for _ in $(seq 1 100); do [ -f "$control/out" ] && { cat "$control/out"; exit 0; }; sleep 0.1; done
    echo "drill.sh: the bucket did not answer" >&2; exit 1
    ;;
  probe)
    name="${2:?probe name}"; shift 2
    extras=("$@")
    [ "$name" = "arm" ] && [ ${#extras[@]} -eq 0 ] && extras=(--ei port "$(cat "$control/port")")
    emu shell am start -W -n "$pkg/.DrillHarnessActivity" --es probe "$name" ${extras[@]+"${extras[@]}"} > /dev/null
    ;;
  setup)
    extras=(--es bucket "$bucket" --es region "$region" --es keyId "$key_id" --es secret "$key_secret")
    [ -n "${2:-}" ] && extras+=(--es code "$2")
    emu shell am start -W -n "$pkg/.DrillHarnessActivity" --es probe setup "${extras[@]}" > /dev/null
    ;;
  adb)
    shift
    emu "$@"
    ;;
  *)
    sed -n '2,12p' "$0"; exit 2
    ;;
esac
