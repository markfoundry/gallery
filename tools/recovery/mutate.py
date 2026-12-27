#!/usr/bin/env python3
"""The mutation pass of the recovery and date-write fixes (#1595 #1596 #1598 #1599; round 2: L, U, D7-D12, P, E; round 3: V, W):
each edit is made in the working tree, ONE test class runs, the original bytes are written back and `git diff --quiet` must hold for the
file (never `git checkout`).

    tools/recovery/mutate.py            every edit
    tools/recovery/mutate.py R1 C3      only these
    tools/recovery/mutate.py 'D*'       a family

Prints one line per edit: KILLED with the tests that went red, SURVIVED, or NO TEST RAN. Refuses to start when a file it edits has changes
of its own, and waits before each run while the machine is busy (load 8, a second Gradle test executor). Needs JAVA_HOME (Android Studio's
runtime by default) and the offline Gradle cache.
"""
import glob
import os
import re
import subprocess
import sys
import time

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
    ("R1 new bytes not compared", [(A + "ReplaceEngine.kt", "judge(item, note, listOfNotNull(pending, edit), now).let {", "judge(item, note, listOf(pending), now).let {")], ENGINE),
    ("R2 new bytes not kept", [(A + "ReplaceEngine.kt", " || (!fromKept && !backups.keepEdit(item.id, newFile, target))) {", ") {")], ENGINE),
    ("R3 no length bound", [(A + "ReplaceEngine.kt", "streams.indices.any { state[it] != NO && size <= lengths[it] }", "streams.indices.any { state[it] != NO }")], ENGINE),
    ("R4 tail not checked for zeros", [(A + "ReplaceEngine.kt", "                if (buf[i] != 0.toByte()) {\n                    s = NO", "                if (false) {\n                    s = NO")], ENGINE),
    ("R5 room for the new bytes not asked", [(A + "ReplaceEngine.kt", "before.size + (if (fromKept) 0L else target.size) + SPARE_BYTES", "before.size + SPARE_BYTES")], ENGINE),
    ("R6 new bytes trusted unchecked", [(A + "ReplaceEngine.kt", "fun holdsTarget(file: File) = file.isFile && runCatching { Fingerprint.of(file) }.getOrNull() == note.target", "fun holdsTarget(file: File) = file.isFile")], ENGINE),
    ("R7 settle keeps the new bytes", [(A + "OriginalBackups.kt", "        pendingFile(id).delete()\n        editFile(id).delete()\n        savedMark(id).delete()\n        heldMark(id).delete()\n    }", "        pendingFile(id).delete()\n        savedMark(id).delete()\n        heldMark(id).delete()\n    }")], ENGINE),
    ("R8 forget keeps the new bytes", [(A + "OriginalBackups.kt", "        editFile(id).delete()\n        savedMark(id).delete()\n        heldMark(id).delete()\n        keptFile(id).delete()", "        savedMark(id).delete()\n        heldMark(id).delete()\n        keptFile(id).delete()")], ENGINE),
    ("R9 sweep keeps strays beside a kept note", [(A + "OriginalBackups.kt", "            kept(id) == null -> forget(id)\n            else -> endWrite(id)", "            kept(id) == null -> forget(id)\n            else -> pendingFile(id).delete()")], ENGINE),
    ("R10 put back saves what the photo held", [(A + "ReplaceEngine.kt", "                    Judgment.OURS -> Unit\n", "                    Judgment.OURS -> if (!runCatching { port.saveAsCopy(item, pending, \"x_unfinished.jpg\") }.getOrDefault(false)) return false\n")], ENGINE),
    # 1595: the photo is read as a stream, never copied out.
    ("S1 photo copied out first", [(A + "ReplaceEngine.kt", "port.read(item)?.use { photo ->", "backups.probeFile(note.id).takeIf { port.copyOriginal(item, it) }?.inputStream()?.use { photo ->")], ENGINE),
    ("S2 short read judged", [(A + "ReplaceEngine.kt", "        if (read.first != now) return Judgment.UNKNOWN\n", "")], ENGINE),
    ("S3 failed read is another app's", [(A + "ReplaceEngine.kt", "}.getOrNull() ?: return Judgment.UNKNOWN", "}.getOrNull() ?: return Judgment.FOREIGN")], ENGINE),
    # 1596: a saved pending copy is saved once.
    ("C1 mark not read", [(A + "ReplaceEngine.kt", "        if (backups.pendingSaved(item.id)) return true\n", "")], ENGINE),
    ("C2 mark not made", [(A + "ReplaceEngine.kt", "        if (!backups.markPendingSaved(item.id)) Log.w(TAG, \"savePending: photo ${item.id} saved, its mark could not be made\")\n", "")], ENGINE),
    ("C3 a marked photo never written back", [(A + "ReplaceEngine.kt", "                val back = runCatching { port.overwrite(item, pending) }", "                if (backups.pendingSaved(note.id)) { settleBroken(note.id, older, now); return false }\n                val back = runCatching { port.overwrite(item, pending) }")], ENGINE),
    ("C4 stale mark kept by a new write", [(A + "OriginalBackups.kt", "        if (!savedMark(id).delete() && savedMark(id).exists()) return null\n", "")], ENGINE),
    ("C5 undeletable mark ignored", [(A + "OriginalBackups.kt", "        if (!savedMark(id).delete() && savedMark(id).exists()) return null\n", "        savedMark(id).delete()\n")], ENGINE),
    ("C6 settle keeps the mark", [(A + "OriginalBackups.kt", "        editFile(id).delete()\n        savedMark(id).delete()\n        heldMark(id).delete()\n    }", "        editFile(id).delete()\n        heldMark(id).delete()\n    }")], ENGINE),
    ("C7 forget keeps the mark", [(A + "OriginalBackups.kt", "        savedMark(id).delete()\n        heldMark(id).delete()\n        keptFile(id).delete()", "        heldMark(id).delete()\n        keptFile(id).delete()")], ENGINE),
    # 1599: every date tag the file holds moves, Undo puts back exactly those.
    ("D1 DateTime not written", [(A + "ExifDatePatch.kt", "DIGITIZED to w, DATE_TIME to w, ", "DIGITIZED to w, ")], DATES),
    ("D1b DateTime not written (real ExifInterface)", [(A + "ExifDatePatch.kt", "DIGITIZED to w, DATE_TIME to w, ", "DIGITIZED to w, ")], PATCH),
    ("D2 every tag added", [(A + "ExifDatePatch.kt", "values(ms, zone).filterKeys { it in NEEDED || it in now }", "values(ms, zone).filterKeys { true }")], DATES),
    ("D3 needed tags not added", [(A + "ExifDatePatch.kt", "values(ms, zone).filterKeys { it in NEEDED || it in now }", "values(ms, zone).filterKeys { it in now }")], DATES),
    ("D4 Undo records every tag", [(A + "FileDates.kt", "val before = changed.associateWith { now[it] }", "val before = ExifDateTags.ALL.associateWith { now[it] }")], DATES),
    ("D5 DateTime looked for in the Exif IFD", [(A + "ExifDatePatch.kt", "(tag == DATE_TIME) != inIfd0", "inIfd0")], DATES),
    ("D6 copy ignores the file's tags", [(A + "FileDates.kt", "if (!tagged(temp, item.mime, ExifDateTags.forFile(ms, ExifDateTags.zoneOf(now, zone), now), madeUp)) return Result.FAILED to null", "if (!tagged(temp, item.mime, ExifDateTags.values(ms, ExifDateTags.zoneOf(now, zone)), madeUp)) return Result.FAILED to null")], DATES),
    # Round 2. A write note an older build left (no copy of the new bytes at all) keeps that build's rule.
    ("L1 older build's note judged like a new one", [(A + "ReplaceEngine.kt", "if (it == Judgment.FOREIGN && legacy && now.size <= note.target.size) Judgment.UNPROVEN else it", "it")], ENGINE),
    ("L2 a mismatched .new taken for an older build's note", [(A + "ReplaceEngine.kt", "val legacy = edit == null && !backups.editFile(note.id).exists()", "val legacy = edit == null")], ENGINE),
    ("L3 no length bound for an older build's note", [(A + "ReplaceEngine.kt", " && legacy && now.size <= note.target.size)", " && legacy)")], ENGINE),
    ("L4 held mark not read", [(A + "ReplaceEngine.kt", "        if (backups.heldSaved(item.id, now)) return true\n", "")], ENGINE),
    ("L5 held mark ignores the bytes", [(A + "OriginalBackups.kt", "runCatching { heldMark(id).readText() == heldText(print) }.getOrDefault(false)", "heldMark(id).isFile")], ENGINE),
    ("L6 held mark not made", [(A + "ReplaceEngine.kt", "        if (!backups.markHeldSaved(item.id, now)) Log.w(TAG, \"saveHeld: photo ${item.id} saved, its mark could not be made\")\n", "")], ENGINE),
    ("L7 held copy left in the app", [(A + "ReplaceEngine.kt", "        } finally {\n            probe.delete()\n        }\n", "        } finally {\n        }\n")], ENGINE),
    ("L8 held copy not checked", [(A + "ReplaceEngine.kt", "port.copyOriginal(item, probe) && Fingerprint.of(probe) == now && port.saveAsCopy", "port.copyOriginal(item, probe) && port.saveAsCopy")], ENGINE),
    ("L9 forget keeps the held mark", [(A + "OriginalBackups.kt", "        heldMark(id).delete()\n        keptFile(id).delete()", "        keptFile(id).delete()")], ENGINE),
    ("L10 settle keeps the held mark", [(A + "OriginalBackups.kt", "        savedMark(id).delete()\n        heldMark(id).delete()\n    }", "        savedMark(id).delete()\n    }")], ENGINE),
    # Round 2. Undo writes the kept file: no second copy, no room for one, and its recovery compares with the kept file.
    ("U1 Undo copies the kept file", [(A + "ReplaceEngine.kt", "(!fromKept && !backups.keepEdit(item.id, newFile, target))", "!backups.keepEdit(item.id, newFile, target)")], ENGINE),
    ("U2 Undo asks room for a copy", [(A + "ReplaceEngine.kt", "(if (fromKept) 0L else target.size)", "target.size")], ENGINE),
    ("U3 an Undo cut short not finished forward", [(A + "ReplaceEngine.kt", "val undoing = note.older?.original == note.target && holdsTarget(backups.keptFile(note.id))", "val undoing = false")], ENGINE),
    ("U4 a damaged kept file written over the photo", [(A + "ReplaceEngine.kt", "&& holdsTarget(backups.keptFile(note.id))", "&& backups.keptFile(note.id).isFile")], ENGINE),
    ("U5 an Undo finished forward only within its hour", [(A + "ReplaceEngine.kt", "val undoing = note.older?.original == note.target && holdsTarget(backups.keptFile(note.id))", "val undoing = older?.original == note.target")], ENGINE),
    # Round 2. The DateTime ExifInterface makes up from DateTimeOriginal.
    ("D7 made-up DateTime moved", [(A + "FileDates.kt", "return (if (madeUp) read - ExifDateTags.DATE_TIME else read) to madeUp", "return read to madeUp")], DATES),
    ("D8 rewrite writes the made-up DateTime in", [(A + "FileDates.kt", "port.rewriteTags(file, if (madeUp && ExifDateTags.DATE_TIME !in tags) tags + (ExifDateTags.DATE_TIME to null) else tags)", "port.rewriteTags(file, tags)")], DATES),
    ("D9 Undo of a first DateTimeOriginal leaves DateTime out", [(A + "FileDates.kt", "val changed = if (ExifDateTags.ORIGINAL in now) tags.keys else tags.keys + ExifDateTags.DATE_TIME", "val changed = tags.keys")], DATES),
    ("D10 IFD1 not looked in", [(A + "ExifDatePatch.kt", "        if (next == 0L) return false\n", "        if (true) return false\n")], PATCH),
    ("D11 Exif IFD not looked in", [(A + "ExifDatePatch.kt", "if (has(ifd0) || has(exif)) return true", "if (has(ifd0)) return true")], PATCH),
    ("D12 no EXIF block taken for no DateTime", [(A + "ExifDatePatch.kt", "        val t = tiff(src) ?: return null\n        val ifd0 = entries(src, t.t0, t.ifd0, t.limit, t.little) ?: return null\n        fun has", "        val t = tiff(src) ?: return false\n        val ifd0 = entries(src, t.t0, t.ifd0, t.limit, t.little) ?: return null\n        fun has")], PATCH),
    # Round 2. Page by page, files read in step, nothing left open.
    ("P1 a lost page ends the match", [(A + "ReplaceEngine.kt", "if (s == ZEROS && at % PAGE == 0L) s = SAME", "if (false) s = SAME")], ENGINE),
    ("P2 pages counted from each read", [(A + "ReplaceEngine.kt", "if (s == ZEROS && at % PAGE == 0L) s = SAME", "if (s == ZEROS && (i == 0 || at % PAGE == 0L)) s = SAME")], ENGINE),
    ("P3 nothing after the first difference looked at", [(A + "ReplaceEngine.kt", "            if (state[k] == NO) continue\n", "            if (state[k] != SAME) continue\n")], ENGINE),
    ("P4 files left open when one cannot be opened", [(A + "ReplaceEngine.kt", "    private val streams = ArrayList<InputStream>(files.size)\n\n    init {\n        try {\n            for (f in files) streams += f.inputStream()\n        } catch (e: Exception) {\n            close()\n            throw e\n        }\n    }\n", "    private val streams = files.map { it.inputStream() }\n")], ENGINE),
    # Round 2. The kept file an unfinished Undo was writing is its proof: no timer deletes it before the settle.
    ("E1 an unfinished Undo's kept file deleted at its hour", [(A + "OriginalBackups.kt", "hourOver(note.older.atMs) && !undoTarget(note) -> keptFile(id).delete()", "hourOver(note.older.atMs) -> keptFile(id).delete()")], ENGINE),
    ("E2 an unfinished Undo's kept file on the timer", [(A + "OriginalBackups.kt", "note.older != null && pendingFile(id).isFile && !undoTarget(note) -> note.older.atMs + KEEP_MS", "note.older != null && pendingFile(id).isFile -> note.older.atMs + KEEP_MS")], ENGINE),
    # Round 3. An Undo cut short is finished forward, and its kept file goes only once it is safe somewhere else.
    ("V1 the kept file not saved when the Undo cannot be written", [(A + "ReplaceEngine.kt", "if (done || saveKept(item)) backups.forget(note.id)", "backups.forget(note.id)")], ENGINE),
    ("V2 the kept file goes before it is safe", [(A + "ReplaceEngine.kt", "if (done || saveKept(item)) backups.forget(note.id)", "if (done || saveKept(item) || true) backups.forget(note.id)")], ENGINE),
    ("V3 another app's save under an Undo written over", [(A + "ReplaceEngine.kt", "        if (judgment != Judgment.OURS) {\n            if (saveKept(item))", "        if (false) {\n            if (saveKept(item))")], ENGINE),
    ("V4 an abandoned Undo saves the edit, not the original", [(A + "ReplaceEngine.kt", "(if (undoing) saveKept(item) else (", "(if (false) saveKept(item) else (")], ENGINE),
    ("V5 an Undo writes a kept file that is gone", [(A + "ReplaceEngine.kt", "        if (fromKept && runCatching { Fingerprint.of(newFile) }.getOrNull() != target) return ReplaceOutcome.Failed(ReplaceProblem.GONE)\n", "")], ENGINE),
    # Round 3. An older build's note without media management: no duplicate, and nothing written over the unsaved photo.
    ("W1 older build's note without media management saves what it held", [(A + "ReplaceEngine.kt", "Judgment.UNPROVEN -> if (!port.canManage) {", "Judgment.UNPROVEN -> if (false) {")], ENGINE),
    ("W2 ...and is written back on a leftover grant", [(A + "ReplaceEngine.kt", "settleBroken(note.id, older, now)\n                        return false\n                    } else if", "settleBroken(note.id, older, now)\n                    } else if")], ENGINE),
    ("W3 a new write keeps a stale .new", [(A + "OriginalBackups.kt", "        editFile(id).delete()\n        heldMark(id).delete()\n        return pendingFile(id)", "        heldMark(id).delete()\n        return pendingFile(id)")], ENGINE),
    ("W4 a new write keeps a stale .held", [(A + "OriginalBackups.kt", "        editFile(id).delete()\n        heldMark(id).delete()\n        return pendingFile(id)", "        editFile(id).delete()\n        return pendingFile(id)")], ENGINE),
]


def quiet():
    """Waits (2 minutes at a time) until the 1-minute load is under 8 and at most one Gradle test executor runs."""
    while True:
        load = os.getloadavg()[0]
        execs = len(run(["pgrep", "-f", "Gradle Test Executo[r]"]).stdout.split())
        if load < 8 and execs <= 1:
            return
        print(f"waiting: load={load:.2f} executors={execs}", flush=True)
        time.sleep(120)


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
            quiet()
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
