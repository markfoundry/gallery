#!/usr/bin/env python3
"""The mutation pass of the recovery and date-write fixes (#1595 #1596 #1598 #1599): each edit is made in the working tree, ONE test class
runs, the original bytes are written back and `git diff --quiet` must hold for the file (never `git checkout`).

    tools/recovery/mutate.py            every edit
    tools/recovery/mutate.py R1 C3      only these
    tools/recovery/mutate.py 'D*'       a family

Prints one line per edit: KILLED with the tests that went red, SURVIVED, or NO TEST RAN. Refuses to start when a file it edits has changes
of its own. Needs JAVA_HOME (Android Studio's runtime by default) and the offline Gradle cache.
"""
import glob
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
A = "app/src/main/kotlin/com/markfoundry/gallery/actions/"
RESULTS = os.path.join(ROOT, "app/build/test-results/testDebugUnitTest")
ENV = dict(os.environ)
ENV.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
ENGINE = "com.markfoundry.gallery.actions.ReplaceEngineTest"
DATES = "com.markfoundry.gallery.actions.FileDatesTest"
PATCH = "com.markfoundry.gallery.actions.ExifDatePatchTest"

# (name, [(file, old, new)], the one test class that must kill it)
MUTATIONS = [
    # 1598: the new bytes kept beside the pending copy prove a cut-short write ours.
    ("R1 new bytes not compared", [(A + "ReplaceEngine.kt", "when (judge(item, note, listOfNotNull(pending, edit), now)) {", "when (judge(item, note, listOf(pending), now)) {")], ENGINE),
    ("R2 new bytes not kept", [(A + "ReplaceEngine.kt", " || !backups.keepEdit(item.id, newFile, target)) {", ") {")], ENGINE),
    ("R3 no length bound", [(A + "ReplaceEngine.kt", "streams.indices.any { state[it] != NO && size <= lengths[it] }", "streams.indices.any { state[it] != NO }")], ENGINE),
    ("R4 tail not checked for zeros", [(A + "ReplaceEngine.kt", "if (state[k] == ZEROS) for (i in from until n)", "if (false) for (i in from until n)")], ENGINE),
    ("R5 room for the new bytes not asked", [(A + "ReplaceEngine.kt", "before.size + target.size + SPARE_BYTES", "before.size + SPARE_BYTES")], ENGINE),
    ("R6 new bytes trusted unchecked", [(A + "ReplaceEngine.kt", "it.isFile && runCatching { Fingerprint.of(it) }.getOrNull() == note.target", "it.isFile")], ENGINE),
    ("R7 settle keeps the new bytes", [(A + "OriginalBackups.kt", "        pendingFile(id).delete()\n        editFile(id).delete()\n        savedMark(id).delete()\n    }", "        pendingFile(id).delete()\n        savedMark(id).delete()\n    }")], ENGINE),
    ("R8 forget keeps the new bytes", [(A + "OriginalBackups.kt", "        editFile(id).delete()\n        savedMark(id).delete()\n        keptFile(id).delete()", "        savedMark(id).delete()\n        keptFile(id).delete()")], ENGINE),
    ("R9 sweep keeps strays beside a kept note", [(A + "OriginalBackups.kt", "            kept(id) == null -> forget(id)\n            else -> endWrite(id)", "            kept(id) == null -> forget(id)\n            else -> pendingFile(id).delete()")], ENGINE),
    ("R10 put back saves what the photo held", [(A + "ReplaceEngine.kt", "                    Judgment.OURS -> Unit\n", "                    Judgment.OURS -> if (!runCatching { port.saveAsCopy(item, pending, \"x_unfinished.jpg\") }.getOrDefault(false)) return false\n")], ENGINE),
    # 1595: the photo is read as a stream, never copied out.
    ("S1 photo copied out first", [(A + "ReplaceEngine.kt", "port.read(item)?.use { photo ->", "backups.probeFile(note.id).takeIf { port.copyOriginal(item, it) }?.inputStream()?.use { photo ->")], ENGINE),
    ("S2 short read judged", [(A + "ReplaceEngine.kt", "        if (read.first != now) return Judgment.UNKNOWN\n", "")], ENGINE),
    ("S3 failed read is another app's", [(A + "ReplaceEngine.kt", "}.getOrNull() ?: return Judgment.UNKNOWN", "}.getOrNull() ?: return Judgment.FOREIGN")], ENGINE),
    # 1596: a saved pending copy is saved once.
    ("C1 mark not read", [(A + "ReplaceEngine.kt", "        if (backups.pendingSaved(item.id)) return true\n", "")], ENGINE),
    ("C2 mark not made", [(A + "ReplaceEngine.kt", "        if (!backups.markPendingSaved(item.id)) Log.w(TAG, \"savePending: photo ${item.id} saved, its mark could not be made\")\n", "")], ENGINE),
    ("C3 marked photo written again", [(A + "ReplaceEngine.kt", "if (backups.pendingSaved(note.id)) {", "if (false) {")], ENGINE),
    ("C4 stale mark kept by a new write", [(A + "OriginalBackups.kt", "        if (!savedMark(id).delete() && savedMark(id).exists()) return null\n", "")], ENGINE),
    ("C5 undeletable mark ignored", [(A + "OriginalBackups.kt", "        if (!savedMark(id).delete() && savedMark(id).exists()) return null\n", "        savedMark(id).delete()\n")], ENGINE),
    ("C6 settle keeps the mark", [(A + "OriginalBackups.kt", "        editFile(id).delete()\n        savedMark(id).delete()\n    }", "        editFile(id).delete()\n    }")], ENGINE),
    ("C7 forget keeps the mark", [(A + "OriginalBackups.kt", "        savedMark(id).delete()\n        keptFile(id).delete()", "        keptFile(id).delete()")], ENGINE),
    # 1599: every date tag the file holds moves, Undo puts back exactly those.
    ("D1 DateTime not written", [(A + "ExifDatePatch.kt", "DIGITIZED to w, DATE_TIME to w, ", "DIGITIZED to w, ")], DATES),
    ("D1b DateTime not written (real ExifInterface)", [(A + "ExifDatePatch.kt", "DIGITIZED to w, DATE_TIME to w, ", "DIGITIZED to w, ")], PATCH),
    ("D2 every tag added", [(A + "ExifDatePatch.kt", "values(ms, zone).filterKeys { it in NEEDED || it in now }", "values(ms, zone).filterKeys { true }")], DATES),
    ("D3 needed tags not added", [(A + "ExifDatePatch.kt", "values(ms, zone).filterKeys { it in NEEDED || it in now }", "values(ms, zone).filterKeys { it in now }")], DATES),
    ("D4 Undo records every tag", [(A + "FileDates.kt", "val before: Map<String, String?> = tags.keys.associateWith { now[it] }", "val before: Map<String, String?> = ExifDateTags.ALL.associateWith { now[it] }")], DATES),
    ("D5 DateTime looked for in the Exif IFD", [(A + "ExifDatePatch.kt", "(tag == DATE_TIME) != inIfd0", "inIfd0")], DATES),
    ("D6 copy ignores the file's tags", [(A + "FileDates.kt", "if (!tagged(temp, item.mime, ExifDateTags.forFile(ms, ExifDateTags.zoneOf(now, zone), now))) return Result.FAILED to null", "if (!tagged(temp, item.mime, ExifDateTags.values(ms, ExifDateTags.zoneOf(now, zone)))) return Result.FAILED to null")], DATES),
]


def run(cmd, **kw):
    return subprocess.run(cmd, cwd=ROOT, env=ENV, capture_output=True, text=True, **kw)


def failed_tests():
    out = []
    for path in glob.glob(os.path.join(RESULTS, "*.xml")):
        text = open(path, encoding="utf-8").read()
        for m in re.finditer(r'<testcase name="([^"]+)" classname="([^"]+)"[^>]*>\s*<(failure|error)', text):
            out.append(m.group(2).rsplit(".", 1)[-1] + "." + m.group(1))
    return out


def main():
    only = set(sys.argv[1:])
    files = sorted({p for _, edits, _ in MUTATIONS for p, _, _ in edits})
    dirty = [p for p in files if run(["git", "diff", "--quiet", "--", p]).returncode != 0]
    if dirty:
        sys.exit("these files have changes of their own: " + ", ".join(dirty))
    for name, edits, test in MUTATIONS:
        tag = name.split()[0]
        if only and tag not in only and not any(o.endswith("*") and tag.startswith(o[:-1]) for o in only):
            continue
        originals = {}
        ok = True
        for path, old, new in edits:
            full = os.path.join(ROOT, path)
            originals.setdefault(path, open(full, encoding="utf-8").read())
            current = open(full, encoding="utf-8").read()
            if current.count(old) != 1:
                print(f"{name}: SKIP, text found {current.count(old)} times in {path}", flush=True)
                ok = False
                break
            open(full, "w", encoding="utf-8").write(current.replace(old, new, 1))
        try:
            if not ok:
                continue
            for p in glob.glob(os.path.join(RESULTS, "*.xml")):
                os.remove(p)
            cmd = ["nice", "-n", "15", "./gradlew", "--offline", "-q", "--max-workers=2", ":app:testDebugUnitTest", "--tests", test]
            r = run(cmd, timeout=1200)
            fails = failed_tests()
            if r.returncode != 0 and not fails:
                tail = (r.stdout + r.stderr).strip().splitlines()[-6:]
                print(f"{name}: rc={r.returncode} NO TEST RAN (compile?) " + " | ".join(tail), flush=True)
            else:
                verdict = "KILLED" if fails else "SURVIVED"
                print(f"{name}: rc={r.returncode} {verdict} {len(fails)} {sorted(set(fails))[:4]}", flush=True)
        finally:
            for path, text in originals.items():
                open(os.path.join(ROOT, path), "w", encoding="utf-8").write(text)
            for path in originals:
                if run(["git", "diff", "--quiet", "--", path]).returncode != 0:
                    print(f"{name}: RESTORE FAILED for {path}", flush=True)
                    sys.exit(2)


if __name__ == "__main__":
    main()
