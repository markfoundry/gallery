#!/bin/bash
# The final audit of the trunk before the split (package API stage F): every suite, both builds and the repository checks, in order,
# each step's exit code read. Prints a one-screen PASS/FAIL table; exits 1 when any step fails, 2 on bad arguments. Offline.
#
#   tools/split/final-audit.sh --base <rev> [--cheap] [--baseline <file>]
#
# --base      the commit the audit is against: no test file deleted since it (a rename is not a deletion), and no commit after it
#             whose message or added lines name a tool, a model maker or a co-author.
# --cheap     skip the Gradle runs (suites, builds), the vectors check and swift test: the quick checks only.
# --baseline  the test counts to compare with (default tools/split/audit-baseline.txt).
#
# Logs go to tmp/final-audit/ (removed when everything passes, kept for reading when something fails). Waits while the machine is
# busy (1-minute load 8 or more, or more than 2 Gradle test executors) before each heavy step.
set -uo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$root" || exit 2

base=""
cheap=0
baseline="tools/split/audit-baseline.txt"
while [ $# -gt 0 ]; do
  case "$1" in
    --base) base="${2:-}"; shift 2 ;;
    --cheap) cheap=1; shift ;;
    --baseline) baseline="${2:-}"; shift 2 ;;
    *) echo "final-audit: unknown argument $1"; exit 2 ;;
  esac
done
if [ -z "$base" ] || ! git rev-parse --verify -q "$base^{commit}" > /dev/null; then
  echo "final-audit: give --base <rev>, a commit of this repository"
  exit 2
fi
if [ ! -f "$baseline" ]; then echo "final-audit: no baseline file $baseline"; exit 2; fi

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
logs="$root/tmp/final-audit"
rm -rf "$logs"
mkdir -p "$logs"
SECONDS=0

names=()
states=()
details=()
record() { names+=("$1"); states+=("$2"); details+=("$3"); echo "final-audit: $1: $2 $3"; }

wait_quiet() {
  while :; do
    load=$(uptime | awk '{print $(NF-2)}' | tr -d ,)
    executors=$(ps -Ao args | grep -c "[G]radle Test Executor")
    if [ "${load%.*}" -lt 8 ] && [ "$executors" -le 2 ]; then return 0; fi
    echo "final-audit: busy (load $load, $executors test executors), waiting 120 s"
    sleep 120
  done
}

gradle() { nice -n 15 ./gradlew --offline -q --max-workers=2 "$@"; }

# 1. The three Kotlin suites (the package's two run in its own build, sealed-bucket/kotlin, which this one includes), every task run
# again; then the counts of the XML this run wrote, against the baseline.
if [ $cheap -eq 0 ]; then
  wait_quiet
  stamp="$logs/suites.stamp"
  touch "$stamp"
  sleep 1
  gradle --rerun-tasks --continue :sealed-bucket:core:test :sealed-bucket:transport-jdk:test :app:testDebugUnitTest > "$logs/suites.log" 2>&1
  rc=$?
  if [ $rc -eq 0 ]; then record "kotlin suites" PASS "gradle rc 0"; else record "kotlin suites" FAIL "gradle rc $rc, see suites.log"; fi
  python3 -I - "$stamp" "$baseline" > "$logs/counts.txt" 2>&1 <<'EOF'
import os, sys, xml.etree.ElementTree as ET
stamp, baseline = os.path.getmtime(sys.argv[1]), sys.argv[2]
dirs = {"app": "app/build/test-results/testDebugUnitTest", "core": "sealed-bucket/kotlin/core/build/test-results/test", "transport-jdk": "sealed-bucket/kotlin/transport-jdk/build/test-results/test"}
base = {}
for line in open(baseline, encoding="utf-8"):
    if line.strip() and not line.startswith("#"):
        m, c, t, s = line.split()
        base[m] = (int(c), int(t), int(s))
ok, total, old = True, [0, 0, 0, 0], 0
for m, d in dirs.items():
    got = [0, 0, 0, 0]  # classes, tests, skipped, failures + errors
    for f in sorted(os.listdir(d)) if os.path.isdir(d) else []:
        if not (f.startswith("TEST-") and f.endswith(".xml")):
            continue
        path = os.path.join(d, f)
        if os.path.getmtime(path) < stamp:
            old += 1
            continue
        s = ET.parse(path).getroot()
        got[0] += 1
        got[1] += int(s.get("tests", 0))
        got[2] += int(s.get("skipped", 0))
        got[3] += int(s.get("failures", 0)) + int(s.get("errors", 0))
    bc, bt, bs = base.get(m, (0, 0, 0))
    print(f"{m}: {got[0]} classes ({got[0] - bc:+d}), {got[1]} tests ({got[1] - bt:+d}), {got[2]} skipped, {got[3]} failed")
    ok = ok and got[0] > 0 and got[3] == 0
    total = [a + b for a, b in zip(total, got)]
bc, bt = sum(v[0] for v in base.values()), sum(v[1] for v in base.values())
print(f"total: {total[0]}/{total[1]} against {bc}/{bt}, {total[3]} failed" + (f"; {old} older result files not counted" if old else ""))
ok = ok and total[0] >= bc and total[1] >= bt
sys.exit(0 if ok else 1)
EOF
  rc=$?
  cat "$logs/counts.txt"
  if [ $rc -eq 0 ]; then record "test counts" PASS "$(tail -1 "$logs/counts.txt")"; else record "test counts" FAIL "$(tail -1 "$logs/counts.txt")"; fi

  # 2. Both builds of the app.
  for build in assembleDebug assembleRelease; do
    wait_quiet
    gradle ":app:$build" > "$logs/$build.log" 2>&1
    rc=$?
    if [ $rc -eq 0 ]; then record "$build" PASS "gradle rc 0"; else record "$build" FAIL "gradle rc $rc, see $build.log"; fi
  done
else
  record "kotlin suites" SKIP "--cheap"
  record "test counts" SKIP "--cheap"
  record "assembleDebug" SKIP "--cheap"
  record "assembleRelease" SKIP "--cheap"
fi

# 3. The API page is what the sources say, and the page's tool passes its own tests.
python3 -I -B sealed-bucket/tools/package-api/package_api.py --check > "$logs/api-check.log" 2>&1
rc=$?
if [ $rc -eq 0 ]; then record "package_api --check" PASS "page current"; else record "package_api --check" FAIL "rc $rc, see api-check.log"; fi
python3 -I -B sealed-bucket/tools/package-api/test_package_api.py > "$logs/api-tests.log" 2>&1
rc=$?
said=$(grep -E "^Ran [0-9]+ tests" "$logs/api-tests.log" | tail -1)
if [ $rc -eq 0 ]; then record "package_api tests" PASS "$said"; else record "package_api tests" FAIL "rc $rc, $said"; fi

# 4. The interop vectors (its own exit 2 means the machine is busy: wait and ask again).
if [ $cheap -eq 0 ]; then
  tries=0
  while :; do
    wait_quiet
    sealed-bucket/tools/vectors/check.sh > "$logs/vectors.log" 2>&1
    rc=$?
    tries=$((tries + 1))
    if [ $rc -ne 2 ] || [ $tries -ge 5 ]; then break; fi
    sleep 120
  done
  if [ $rc -eq 0 ]; then record "vectors check.sh" PASS "every cell green"; else record "vectors check.sh" FAIL "rc $rc after $tries tries, see vectors.log"; fi
else
  record "vectors check.sh" SKIP "--cheap"
fi

# 5. The node suites, as their READMEs run them (no npm, no dependency).
for suite in web/test ios/tools/test sealed-bucket/js/test sealed-bucket/service/test sealed-bucket/tools/b2-check/test; do
  log="$logs/node-$(echo "$suite" | tr / -).log"
  node --test --test-reporter=tap "$suite/*.test.mjs" > "$log" 2>&1
  rc=$?
  said="$(grep -E "^# (pass|fail) " "$log" | tr '\n' ' ')"
  if [ $rc -eq 0 ]; then record "node $suite" PASS "$said"; else record "node $suite" FAIL "rc $rc, $said"; fi
done

# 6. The iPhone core's tests (the package's Package.swift).
if [ $cheap -eq 0 ]; then
  (cd sealed-bucket && swift test) > "$logs/swift.log" 2>&1
  rc=$?
  said="$(grep -E "Executed [0-9]+ tests" "$logs/swift.log" | tail -1 | sed -E 's/^[[:space:]]*//' | cut -c1-60)"
  if [ $rc -eq 0 ]; then record "swift test" PASS "$said"; else record "swift test" FAIL "rc $rc, $said"; fi
else
  record "swift test" SKIP "--cheap"
fi

# 7. No conflict marker in a tracked file (git grep: 1 is no match, 2 or more an error).
git grep -n -E '^(<<<<<<<|>>>>>>>)( |$)' -- ':!*.png' ':!*.jpg' > "$logs/markers.log" 2>&1
rc=$?
case $rc in
  1) record "conflict markers" PASS "none" ;;
  0) record "conflict markers" FAIL "$(wc -l < "$logs/markers.log" | tr -d ' ') lines, see markers.log" ;;
  *) record "conflict markers" FAIL "git grep rc $rc" ;;
esac

# 8. No test file deleted since the base (a move is a rename, not a deletion), but for the intended ones on the list.
git diff -M --diff-filter=D --name-only "$base" HEAD > "$logs/deleted-all.log" 2>&1
rc=$?
grep -E '(/src/test/|/src/testFixtures/|/src/androidTest/|(^|/)test/|/Tests/|(^|/)test_[^/]*\.py$|\.test\.mjs$)' "$logs/deleted-all.log" > "$logs/deleted-tests-all.log"
# A deletion made on purpose is named by its exact path, with the reason, in tools/split/audit-deleted-ok.txt; any other fails.
awk '!/^#/ && NF { print $1 }' tools/split/audit-deleted-ok.txt > "$logs/deleted-ok.lst" 2>/dev/null
if [ -s "$logs/deleted-ok.lst" ]; then
  grep -vxF -f "$logs/deleted-ok.lst" "$logs/deleted-tests-all.log" > "$logs/deleted-tests.log"
else
  cp "$logs/deleted-tests-all.log" "$logs/deleted-tests.log"
fi
deleted=$(wc -l < "$logs/deleted-tests.log" | tr -d ' ')
listed=$(( $(wc -l < "$logs/deleted-tests-all.log" | tr -d ' ') - deleted ))
if [ $rc -ne 0 ]; then
  record "no test deleted" FAIL "git diff rc $rc"
elif [ "$deleted" -eq 0 ]; then
  record "no test deleted" PASS "since $(git rev-parse --short "$base"), $listed on the list of intended deletions"
else
  record "no test deleted" FAIL "$deleted test files deleted, see deleted-tests.log"
fi

# 9. No tool, model maker or co-author named in a commit after the base: messages, names and added lines.
python3 -I - "$base" > "$logs/wording.log" 2>&1 <<'EOF'
import re, subprocess, sys
base = sys.argv[1]
# Built from parts so this script never holds the words it looks for.
words = ["cla" + "ude", "anthr" + "opic", "co-" + "authored", "open" + "ai", "chat" + "gpt", "copi" + "lot"]
anywhere = re.compile(r"\b(?:" + "|".join(words) + r")\b", re.I)
# A message may not credit a model either; the app's own lines may say "ai" in other words, so this one is for messages only.
in_message = re.compile(r"\b(?:A" + r"I|L" + r"LM)\b")
def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout
bad = []
log = git("log", "--format=%h%x00%an <%ae>%x00%cn <%ce>%x00%B%x01", f"{base}..HEAD")
count = 0
for entry in log.split("\x01"):
    if not entry.strip():
        continue
    count += 1
    short, author, committer, body = entry.strip("\n").split("\0", 3)
    for what, text in (("author", author), ("committer", committer), ("message", body)):
        hit = anywhere.search(text) or (in_message.search(text) if what == "message" else None)
        if hit:
            bad.append(f"commit {short}: {what} has {hit.group(0)!r}")
for line in git("diff", "-U0", base, "HEAD").splitlines():
    if line.startswith("+++ b/"):
        where = line[6:]
    elif line.startswith("+") and not line.startswith("+++") and anywhere.search(line):
        bad.append(f"{where}: an added line has {anywhere.search(line).group(0)!r}")
print("\n".join(bad))
print(f"{count} commits read, {len(bad)} findings")
sys.exit(1 if bad else 0)
EOF
rc=$?
if [ $rc -eq 0 ]; then record "no tool or co-author" PASS "$(tail -1 "$logs/wording.log")"; else record "no tool or co-author" FAIL "$(tail -1 "$logs/wording.log"), see wording.log"; fi

# 10. gitleaks over the whole folder with the machine's config. A finding in a tracked file fails; one only in build output or
# scratch (untracked, never committed) is shown and counted, not failed.
gitleaks dir --config /usr/local/share/gitleaks/gitleaks.toml --no-banner --redact --report-format json --report-path "$logs/gitleaks.json" "$root" > "$logs/gitleaks.log" 2>&1
rc=$?
if [ $rc -eq 0 ]; then
  record "gitleaks dir" PASS "no leaks found"
elif [ -s "$logs/gitleaks.json" ]; then
  python3 -I - "$logs/gitleaks.json" "$root" > "$logs/gitleaks-files.log" 2>&1 <<'EOF'
import json, os, subprocess, sys
found, root = json.load(open(sys.argv[1], encoding="utf-8")), sys.argv[2]
tracked = set(subprocess.run(["git", "ls-files", "-z"], capture_output=True, text=True, check=True).stdout.split("\0"))
files = sorted({os.path.relpath(os.path.join(root, f["File"]) if not os.path.isabs(f["File"]) else f["File"], root) for f in found})
mine = [f for f in files if f in tracked]
print("\n".join(("tracked: " if f in tracked else "untracked: ") + f for f in files))
print(f"{len(found)} findings: {len(mine)} files tracked, {len(files) - len(mine)} untracked")
sys.exit(1 if mine else 0)
EOF
  rc=$?
  if [ $rc -eq 0 ]; then record "gitleaks dir" PASS "$(tail -1 "$logs/gitleaks-files.log"), see gitleaks-files.log"; else record "gitleaks dir" FAIL "$(tail -1 "$logs/gitleaks-files.log")"; fi
else
  record "gitleaks dir" FAIL "rc $rc, see gitleaks.log"
fi

failed=0
echo
echo "Final audit of $(git rev-parse --short HEAD) against base $(git rev-parse --short "$base"), $((SECONDS / 60)) min $((SECONDS % 60)) s"
printf '%-25s %-5s %s\n' "step" "state" "detail"
for i in "${!names[@]}"; do
  printf '%-25s %-5s %s\n' "${names[$i]}" "${states[$i]}" "$(echo "${details[$i]}" | cut -c1-100)"
  if [ "${states[$i]}" = FAIL ]; then failed=$((failed + 1)); fi
done
if [ $failed -eq 0 ]; then
  rm -rf "$logs"
  echo "PASS"
  exit 0
fi
echo "FAIL: $failed steps; logs in tmp/final-audit/"
exit 1
