#!/usr/bin/env bash
# Runs bundletool without installing anything: `tools/play/bundletool.sh build-apks --bundle=... ...`
# Looks for (1) BUNDLETOOL_JAR (a bundletool-all jar), (2) a `bundletool` command on PATH (brew install bundletool), (3) the copy the
# Android Gradle plugin already downloaded into ~/.gradle (the plain jar plus the libraries beside it, newest version of each).
# Nothing is downloaded; when none of the three exists it says so and exits 3.
set -euo pipefail

java_bin="${JAVA_HOME:+$JAVA_HOME/bin/java}"
[ -x "${java_bin:-}" ] || java_bin="/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java"
[ -x "$java_bin" ] || java_bin="$(command -v java || true)"
[ -n "$java_bin" ] || { echo "bundletool.sh: no java found (set JAVA_HOME)" >&2; exit 3; }

if [ -n "${BUNDLETOOL_JAR:-}" ]; then
  exec "$java_bin" -jar "$BUNDLETOOL_JAR" "$@"
fi
if command -v bundletool >/dev/null 2>&1; then
  exec bundletool "$@"
fi

cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
newest() { # group artifact [name-filter]: the highest version's jar, without sources or javadoc
  find "$cache/$1/$2" -name '*.jar' 2>/dev/null | grep -v -e '-sources' -e '-javadoc' | grep -e "${3:-.}" | sort -V | tail -1
}
bundletool_jar="$(newest com.android.tools.build bundletool)"
[ -n "$bundletool_jar" ] || { echo "bundletool.sh: bundletool not found. Set BUNDLETOOL_JAR, or put bundletool on PATH." >&2; exit 3; }
cp_list="$bundletool_jar"
for dep in "com.google.protobuf protobuf-java" "com.google.protobuf protobuf-java-util" "com.google.guava guava jre" \
           "com.google.guava failureaccess" "com.google.dagger dagger" "javax.inject javax.inject" "org.bitbucket.b_c jose4j" \
           "com.google.code.gson gson" "org.slf4j slf4j-api" "com.android.tools.build aapt2-proto" "com.android.tools.build apksig" \
           "org.bouncycastle bcprov-jdk18on" "org.apache.commons commons-compress"; do
  # shellcheck disable=SC2086
  jar="$(newest $dep)"
  [ -z "$jar" ] || cp_list="$cp_list:$jar"
done
exec "$java_bin" -cp "$cp_list" com.android.tools.build.bundletool.BundleToolMain "$@"
