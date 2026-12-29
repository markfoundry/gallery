#!/bin/bash
# The matrix's oracle column (tmp/rust-wiring-plan.md section 1.3): the old JCA format code of :cloudcore-oracle, driven by OracleDriver.java
# (KotlinDriver.java of trunk 44c47874 over the oracle's namespace, written by cloudcore-oracle/copy.py). Builds the oracle's classes and the
# driver into WORK and prints the line check.sh evaluates; matrix.mjs adds the column when ORACLE_CP is set. Offline; gradle as check.sh runs it.
#
#   eval "$(tools/vectors/oracle-column.sh "$work")"      (in check.sh, after the kotlin column is built; G1 adds the call)
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
work="${1:?usage: tools/vectors/oracle-column.sh WORK}"
cd "$root"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
if ! nice -n 15 ./gradlew --offline -q --max-workers=2 :cloudcore-oracle:compileKotlin > "$work/oracle-gradle.log" 2>&1; then
  grep -v "FSEvents" "$work/oracle-gradle.log" | tail -20 >&2
  echo "oracle: the build failed" >&2
  exit 1
fi
m2="$HOME/.gradle/caches/modules-2/files-2.1"
kv=$(sed -n 's/.*id("org.jetbrains.kotlin.android") version "\([^"]*\)".*/\1/p' build.gradle.kts)
stdlib=$(find "$m2/org.jetbrains.kotlin/kotlin-stdlib/$kv" -name "kotlin-stdlib-$kv.jar" -print -quit 2>/dev/null)
orgjson=$(find "$m2/org.json/json/20240303" -name "json-20240303.jar" -print -quit 2>/dev/null)
[ -n "$stdlib" ] && [ -n "$orgjson" ] || { echo "oracle: kotlin-stdlib $kv or org.json is not in the Gradle cache" >&2; exit 1; }
cp="cloudcore-oracle/build/classes/kotlin/main:$stdlib:$orgjson"
mkdir -p "$work/oracle-java"
nice -n 15 "$JAVA_HOME/bin/javac" -nowarn -cp "$cp" -d "$work/oracle-java" tools/vectors/OracleDriver.java >&2
echo "export ORACLE_CP='$work/oracle-java:$root/$cp'"
