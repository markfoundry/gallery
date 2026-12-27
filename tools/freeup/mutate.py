#!/usr/bin/env python3
"""The mutation pass of docs/FREE_UP_SPACE.md (section 9): each edit is made in the working tree, the Free up space tests run,
the original bytes are written back and `git diff --quiet` must hold for the file (never `git checkout`).

    tools/freeup/mutate.py            every edit
    tools/freeup/mutate.py M3 B9      only these
    tools/freeup/mutate.py 'B*'       a family

Prints one line per edit: KILLED with the tests that went red, SURVIVED, or NO TEST RAN. M17 is expected to survive: it drops
one arm of a condition whose other arm is the same test (see the doc). Refuses to start when a file it edits has changes of its
own. Needs JAVA_HOME (Android Studio's runtime by default) and the offline Gradle cache.
"""
import glob
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
M = "app/src/main/kotlin/com/markfoundry/gallery/"
F = M + "freeup/"
A = M + "actions/"
T = "app/src/test/kotlin/com/markfoundry/gallery/freeup/"
LOCKS = ["com.markfoundry.gallery.actions.PhotoWriteLocksTest"]
IDS = ["com.markfoundry.gallery.NotificationIdsTest"]
RESULTS = os.path.join(ROOT, "app/build/test-results/testDebugUnitTest")
ENV = dict(os.environ)
ENV.setdefault("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home")
FILTERS = ["com.markfoundry.gallery.freeup.*"]
V = "return seen.copy(state = FreeUpState.VERIFIED, why = null, sha256 = print.sha256, verifiedAt = now())"

MUTATIONS = [
    ("M1 no setRequireOriginal", [(F + "LocalOriginals.kt", "val uri = MediaStore.setRequireOriginal(uriOf(ref))", "val uri = uriOf(ref)")], []),
    ("M2 gate skips re-hash", [(F + "FreeUpMover.kt", "read is LocalRead.Read && read.row == row && read.print.size == r.sizeBytes && read.print.sha256 == r.sha256 ->", "read is LocalRead.Read && read.row == row ->")], []),
    ("M3 checker sizes only", [(F + "FreeUpChecker.kt", "if (copied.size != print.size || copied.sha256 != print.sha256)", "if (copied.size != print.size)")], []),
    ("M4 failed listing is there", [(F + "DriveCopyReader.kt", "entries == null -> CopyLook.NOT_CHECKED", "entries == null -> CopyLook.THERE")], []),
    ("M5 size -1 is there", [(F + "DriveCopyReader.kt", "e.sizeBytes < 0 -> CopyLook.NOT_CHECKED", "e.sizeBytes < 0 -> CopyLook.THERE")], []),
    ("M6a mover skips AfterMove", [(F + "FreeUpMover.kt", "row.trashed -> when (AfterMove.check(local, r, row, asked.before[r.mediaId])) {", "row.trashed -> when (AfterMove.Verdict.SAME) {")], []),
    ("M6b recovery skips AfterMove", [(F + "FreeUpRecovery.kt", "        when (AfterMove.check(local, r, row, before = null)) {\n", "        when (AfterMove.Verdict.SAME) {\n")], []),
    ("M6c row fallback always same", [(F + "FreeUpRecovery.kt", "if (trashedRow.sizeBytes == sizeThen && trashedRow.modifiedSec == modifiedThen) Verdict.SAME else Verdict.CHANGED", "Verdict.SAME")], []),
    ("M7a trash note counts LEFT", [(F + "FreeUpCounts.kt", "r.state == FreeUpState.IN_TRASH && r.mediaId in wanted && rows[r.mediaId]?.let { FreeUpRules.stillAsMoved(r, it) } == true", "(r.state == FreeUpState.IN_TRASH || r.state == FreeUpState.LEFT) && r.mediaId in wanted && rows[r.mediaId]?.let { FreeUpRules.stillAsMoved(r, it) } == true")], []),
    ("M7b gate takes trashed as ours", [(F + "FreeUpMover.kt", "row.trashed -> settled += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.ALREADY_IN_TRASH)", "row.trashed -> settled += r.copy(state = FreeUpState.IN_TRASH, why = FreeUpWhy.ALREADY_IN_TRASH)")], []),
    ("M7c summary counts LEFT in Trash", [(F + "FreeUpCounts.kt", "val inTrash = here.filter { it.state == FreeUpState.IN_TRASH }", "val inTrash = here.filter { it.state == FreeUpState.IN_TRASH || it.state == FreeUpState.LEFT }")], []),
    ("M8a isValid ignores stamp", [(F + "FreeUpRules.kt", "r.target == destination.target && r.stamp == destination.stamp && r.sha256", "r.target == destination.target && r.sha256")], []),
    ("M8b mover keeps other-stamp checks", [(F + "FreeUpMover.kt", "it.state == FreeUpState.VERIFIED && !it.askedOnce && (it.target != dest.target || it.stamp != dest.stamp)", "it.state == FreeUpState.VERIFIED && !it.askedOnce && it.target != dest.target")], []),
    ("M9 batch 201", [(F + "FreeUpEngine.kt", "const val BATCH_SIZE = 200", "const val BATCH_SIZE = 201")], []),
    ("M10 moved from the answer", [(F + "FreeUpMover.kt", "tally.moved += landed.size", "tally.moved += if (asked.wait.settlesAsAnswered) asked.sent.size else landed.size")], []),
    ("M11 no 24h limit", [(F + "FreeUpRules.kt", "r.verifiedAt in 1..nowMs && nowMs - r.verifiedAt < FreeUpLimits.VALID_MS", "r.verifiedAt in 1..nowMs")], []),
    ("M12 no wait timeout", [(F + "FreeUpMover.kt", "val wait = TrashWait(elapsed())", "val wait = TrashWait(elapsed(), timeoutMs = Long.MAX_VALUE)")], []),
    ("M13 MOVING written after request", [
        (F + "FreeUpMover.kt", "            store.put(moving)\n            sent.mark(moving.map { it.storeKey }, elapsed())\n", "            sent.mark(moving.map { it.storeKey }, elapsed())\n"),
        (F + "FreeUpMover.kt", "            requests.trash(moving.map { it.item() })?.join()\n", "            requests.trash(moving.map { it.item() })?.join()\n            store.put(moving)\n")], []),
    ("M14 recovery no 2 min wait", [(F + "FreeUpRecovery.kt", "elapsed() - maxOf(appStartMs, sent.of(r.storeKey) ?: appStartMs) < waitMs -> out.copy(stillMoving", "false -> out.copy(stillMoving")], []),
    ("M15 lock waits", [(M + "actions/PhotoWriteLocks.kt",
        "                if (mutex.tryLock()) {\n                    taken += mutex",
        "                if (true) {\n                    mutex.lock()\n                    taken += mutex")], LOCKS),
    ("M16a checker no volume", [(F + "FreeUpChecker.kt", "        if (FreeUpRules.sameVolume(row.volume, dest.volumeId)) return noMatch(seen, FreeUpWhy.SAME_VOLUME)\n", "")], []),
    ("M16b rules no volume", [(F + "FreeUpRules.kt", "sameVolume(facts.volumes[item.id], destination.volumeId) -> KeptReason.SAME_VOLUME", "false -> KeptReason.SAME_VOLUME")], []),
    ("M16c primary not mapped", [(F + "FreeUpRules.kt", "        if (photo == \"external_primary\" || photo == \"external\") return tree == \"primary\"\n", "")], []),
    ("M17 phone destination allowed", [(F + "FreeUpRules.kt", "if (config.folderOnThisPhone != null || TreeIds.isPhoneStorage(tree)) return", "if (config.folderOnThisPhone != null) return")], []),
    ("M18 no 7 day floor", [(F + "FreeUpEngine.kt", "ageDays.coerceAtLeast(FreeUpLimits.MIN_AGE_DAYS)", "ageDays")], []),
    ("M19 checker no after row", [(F + "FreeUpChecker.kt", "        if (after != row) return noMatch(seen, FreeUpWhy.PHOTO_CHANGED)\n", "")], []),
    ("M20 drive gone is one item", [(F + "FreeUpChecker.kt", "        } catch (e: TargetUnavailable) {\n            throw End(CheckEnd.DESTINATION_GONE)", "        } catch (e: TargetUnavailable) {\n            return noMatch(seen, FreeUpWhy.COPY_NOT_CHECKED)")], []),
    ("M21 gate splits groups", [(F + "FreeUpMover.kt", "if (members.all { it.mediaId in ok }) sending += members else partners += members.count { it.mediaId in ok }", "sending += members.filter { it.mediaId in ok }")], []),
    ("M22 no half-landed repair", [(F + "FreeUpMover.kt", "val repair = landed.values.filter { unitOf(it) in incomplete }", "val repair = emptyList<FreeUpRecord>()")], []),
    ("M23 rules no partner kept", [(F + "FreeUpRules.kt", "if (stays) members.forEach", "if (false) members.forEach")], []),
    ("M24 favourite moves", [(F + "FreeUpRules.kt", "item.favorite && !options.includeFavourites -> KeptReason.FAVOURITE", "false -> KeptReason.FAVOURITE")], []),
    ("M25 private folder moves", [(F + "FreeUpRules.kt", "(facts.privateUnknown || Albums.keyOf(item) in facts.privateFolders) && !options.includePrivate -> KeptReason.PRIVATE_FOLDER", "false -> KeptReason.PRIVATE_FOLDER")], []),
    ("M26 unknown id data moves", [(F + "FreeUpRules.kt", "facts.idDataUnknown || item.id in facts.idData -> KeptReason.ID_DATA", "item.id in facts.idData -> KeptReason.ID_DATA")], []),
    ("M27 bracket not checked", [(F + "BracketedRead.kt", "if (after.row == row && print.size == row.sizeBytes) return LocalRead.Read(row, print)", "return LocalRead.Read(row, print)")], []),
    ("M28 moving gone is freed", [(F + "FreeUpRecovery.kt", "            row == null -> {\n                changes += r.copy(state = FreeUpState.LEFT, why = FreeUpWhy.GONE)", "            row == null -> {\n                changes += r.copy(state = FreeUpState.FREED, freedAt = t)")], []),
    ("M29 checker ignores ledger as now", [(F + "FreeUpChecker.kt", "        if (row.sizeBytes != c.record.sizeBytes || row.modifiedSec * 1000 != c.record.modifiedMs) return noMatch(seen, FreeUpWhy.NOT_BACKED_UP_AS_NOW)\n", "")], []),
    ("M30 bracket ignores location", [(F + "BracketedRead.kt", "        if (!port.canReadOriginals) throw LocationAccessLost()\n", "")], []),
    ("M31 mover double start", [(F + "FreeUpMover.kt", "        if (!running.tryEnter()) return MoveResult(MoveEnd.BUSY)\n", "        running.tryEnter()\n")], []),
    ("M32 checker double start", [(F + "FreeUpChecker.kt", "        if (!running.tryEnter()) return CheckResult(CheckEnd.STOPPED, busy = true)\n", "        running.tryEnter()\n")], []),
    ("M33 unasked waits out", [(F + "FreeUpMover.kt", "            if (!all && requests.unasked > seenUnasked) return TrashWait.End.NOT_ASKED\n", "")], []),
    ("M34 gate ignores held", [(F + "FreeUpMover.kt", "                if (r.mediaId !in held) {", "                if (false) {")], []),
    ("M35 recovery IN_TRASH gone stays", [(F + "FreeUpRecovery.kt", "            row == null -> {\n                changes += r.copy(state = FreeUpState.FREED, freedAt = t)\n                out.copy(freed = out.freed + 1)\n            }\n            !row.trashed -> {\n                changes += r.copy(state = FreeUpState.PUT_BACK, why = FreeUpWhy.TAKEN_BACK)", "            row == null -> out\n            !row.trashed -> {\n                changes += r.copy(state = FreeUpState.PUT_BACK, why = FreeUpWhy.TAKEN_BACK)")], []),
    ("M36 recent rule dropped", [(F + "FreeUpRules.kt", "dated <= 0 || addedMs <= 0 || nowMs - dated < ageMs || nowMs - addedMs < ageMs -> KeptReason.RECENT", "dated <= 0 || nowMs - dated < ageMs -> KeptReason.RECENT")], []),
    ("M37 changed today dropped", [(F + "FreeUpRules.kt", "modifiedMs <= 0 || nowMs - modifiedMs < FreeUpLimits.CHANGED_WITHIN_MS -> KeptReason.CHANGED_TODAY", "false -> KeptReason.CHANGED_TODAY")], []),
    ("M38 not backed up moves", [(F + "FreeUpRules.kt", "copyAtMs == null -> KeptReason.NOT_BACKED_UP_AS_NOW", "copyAtMs == null -> null")], []),
    ("M17b no phone check at all", [(F + "FreeUpRules.kt", "        if (config.folderOnThisPhone != null || TreeIds.isPhoneStorage(tree)) return null to FreeUpRefusal.ON_THIS_PHONE\n", "")], []),
    ("M39 no newline repair", [(F + "FreeUpStore.kt", "                if (needsBreak) append('\\n')\n", "")], []),
    ("M41 back up again ignores why", [(F + "BackUpAgain.kt", "it.why?.backUpAgain == true && ", "")], []),
    ("M42 copy read ignores stop", [(F + "DriveCopyReader.kt", "                    if (stop()) return CopyRead.Stopped\n", "")], []),

    ("B1 quiet read done twice", [(F + "BracketedRead.kt", "if (after.row == row && print.size == row.sizeBytes) return LocalRead.Read(row, print)", "if (it > 0 && after.row == row && print.size == row.sizeBytes) return LocalRead.Read(row, print)")], []),
    ("B2a Trash flag not compared", [(F + "BracketedRead.kt", "            if (row.trashed != trashed) return LocalRead.Gone\n", "")], []),
    ("B2b no row is not read", [(F + "BracketedRead.kt", "val row = before.row ?: return LocalRead.Gone", "val row = before.row ?: return LocalRead.NotRead")], []),
    ("B3 listing cached", [(F + "DriveCopyReader.kt", "    override fun prepare() {", "    private val seen = HashMap<List<String>, List<TargetEntry>?>()\n\n    override fun prepare() {"),
                            (F + "DriveCopyReader.kt", "        val entries = listing(dir) ?: return CopyRead.NotChecked", "        val entries = seen.getOrPut(dir) { listing(dir) } ?: return CopyRead.NotChecked")], []),
    ("B4 failed open while gone not thrown", [(F + "DriveCopyReader.kt",
        "        } catch (e: IOException) {\n            if (!reachable()) throw TargetUnavailable(\"the drive went away\", e)\n            null\n        } catch (e: RuntimeException) {\n            if (!reachable()) throw TargetUnavailable(\"the drive went away\", e)\n            null\n        } ?: return CopyRead.NotChecked",
        "        } catch (e: IOException) {\n            null\n        } catch (e: RuntimeException) {\n            null\n        } ?: return CopyRead.NotChecked")], []),
    ("B5 first case match", [(F + "DriveCopyReader.kt", "entries.filter { it.name.equals(name, ignoreCase = true) }.singleOrNull()", "entries.firstOrNull { it.name.equals(name, ignoreCase = true) }")], []),
    ("B6 unknown size is other size", [(F + "DriveCopyReader.kt", "if (entry.sizeBytes >= 0 && entry.sizeBytes != expectedSize)", "if (entry.sizeBytes != expectedSize)")], []),
    ("B7 folder read as copy", [(F + "DriveCopyReader.kt", "        if (entry.isDir) return CopyRead.Missing\n", "")], []),
    ("B8 no cache drop call", [(F + "DriveCopyReader.kt", "                runCatching { dropCache(stream) }\n", "")], []),
    ("B9 missing copy verifies", [(F + "FreeUpChecker.kt", "CopyRead.Missing -> return noMatch(seen, FreeUpWhy.COPY_MISSING)", "CopyRead.Missing -> " + V)], []),
    ("B10 other size verifies", [(F + "FreeUpChecker.kt", "is CopyRead.OtherSize -> return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)", "is CopyRead.OtherSize -> " + V)], []),
    ("B11 not checked verifies", [(F + "FreeUpChecker.kt", "CopyRead.NotChecked -> return noMatch(seen, FreeUpWhy.COPY_NOT_CHECKED)", "CopyRead.NotChecked -> " + V)], []),
    ("B12 CHECKING not written", [(F + "FreeUpChecker.kt", "            try {\n                store.put(checking)\n", "            try {\n                Unit\n")], []),
    ("B13 full store ignored", [(F + "FreeUpChecker.kt", "                store.put(checking)\n            } catch (e: FreeUpStoreFull) {\n                return result(CheckEnd.NO_ROOM)\n            }\n", "                store.put(checking)\n            } catch (e: FreeUpStoreFull) {\n            }\n")], []),
    ("B14a no stop per item", [(F + "FreeUpChecker.kt", "            if (control.stop()) return result(CheckEnd.STOPPED)\n", "")], []),
    ("B14b no hold per item", [(F + "FreeUpChecker.kt", "            control.hold()?.let { return result(it) }\n", "")], []),
    ("B15 no pause between", [(F + "FreeUpChecker.kt", "            if (looked < todo.size && !control.between()) return result(control.hold() ?: if (control.stop()) CheckEnd.STOPPED else CheckEnd.PAUSED)\n", "")], []),
    ("B16a checker no early location gate", [(F + "FreeUpChecker.kt", "        if (!local.canReadOriginals) return CheckResult(CheckEnd.LOCATION_ACCESS_LOST)\n", "")], []),
    ("B16b no location gate at all", [(F + "FreeUpChecker.kt", "        if (!local.canReadOriginals) return CheckResult(CheckEnd.LOCATION_ACCESS_LOST)\n", ""),
                                       (F + "BracketedRead.kt", "        if (!port.canReadOriginals) throw LocationAccessLost()\n", "")], []),
    ("B17a verified time off", [(F + "FreeUpChecker.kt", "destPath = copyPath, verifiedAt = now())", "destPath = copyPath, verifiedAt = now() - 1)")], []),
    ("B17b generation not taken", [(F + "FreeUpChecker.kt", "val seen = checking.copy(sizeBytes = row.sizeBytes, modifiedMs = row.modifiedSec * 1000, generation = row.generation, volume = row.volume)", "val seen = checking.copy(sizeBytes = row.sizeBytes, modifiedMs = row.modifiedSec * 1000, volume = row.volume)")], []),
    ("B18a freed oldest first", [(F + "FreeUpCounts.kt", "sortedByDescending { it.freedAt }", "sortedBy { it.freedAt }")], []),
    ("B18b show them any stamp", [(F + "FreeUpCounts.kt", "records.filter { it.state == FreeUpState.NO_MATCH && it.target == destination.target && it.stamp == destination.stamp }", "records.filter { it.state == FreeUpState.NO_MATCH && it.target == destination.target }")], []),
    ("B19a missing copy moves", [(F + "FreeUpMover.kt", "CopyLook.MISSING -> changes += r.copy(state = FreeUpState.NO_MATCH, why = FreeUpWhy.COPY_MISSING, sha256 = \"\", verifiedAt = 0).also { tally.copyMissing++ }", "CopyLook.MISSING -> looked += r.mediaId")], []),
    ("B19b look carries on when gone", [(F + "FreeUpMover.kt", "        } catch (e: TargetUnavailable) {\n            tally.notMoved += batch.size\n            return MoveEnd.DESTINATION_GONE\n        }", "        } catch (e: TargetUnavailable) {\n            batch.associate { it.destPath to CopyLook.THERE }\n        }")], []),
    ("B19c gone ignored twice", [(F + "FreeUpMover.kt", "        } catch (e: TargetUnavailable) {\n            tally.notMoved += batch.size\n            return MoveEnd.DESTINATION_GONE\n        }", "        } catch (e: TargetUnavailable) {\n            batch.associate { it.destPath to CopyLook.THERE }\n        }"),
                                  (F + "FreeUpMover.kt", "        } catch (e: TargetUnavailable) {\n            return MoveResult(MoveEnd.DESTINATION_GONE, notMoved = batches.sumOf { it.size })\n        }", "        } catch (e: TargetUnavailable) {\n        }")], []),
    ("B20 counted only with an answer", [(F + "FreeUpMover.kt", "row.trashed -> when (AfterMove.check(local, r, row, asked.before[r.mediaId])) {", "row.trashed && requests.answered > 0 -> when (AfterMove.check(local, r, row, asked.before[r.mediaId])) {")], []),
    ("B21 gate access loss sends on", [(F + "FreeUpMover.kt", "return@tryWithLocks Gated.AccessLost", "return@tryWithLocks null")], []),
    ("B22 lock let go at once", [(A + "PhotoWriteLocks.kt", "                if (mutex.tryLock()) {\n                    taken += mutex\n", "                if (mutex.tryLock()) {\n                    mutex.unlock()\n")], LOCKS),
    ("B23 put back exact batch only", [(F + "FreeUpMover.kt", "r.state == FreeUpState.IN_TRASH && (r.batch == batch || r.batch.startsWith(\"$batch/\"))", "r.state == FreeUpState.IN_TRASH && r.batch == batch")], []),
    ("B24 no answer read as gone", [(F + "FreeUpRecovery.kt", "val all = rows ?: return Result.failure(IOException(\"MediaStore did not answer\"))", "val all = rows ?: return Result.success(null)")], []),
    ("B25 emptying in Trash is freed", [(F + "FreeUpRecovery.kt", "            row.trashed -> {\n                changes += r.copy(state = FreeUpState.IN_TRASH)", "            row.trashed -> {\n                changes += r.copy(state = FreeUpState.FREED, freedAt = t)")], []),
    ("B26 CHECKING kept", [(F + "FreeUpRecovery.kt", "                FreeUpState.CHECKING -> {\n                    removals += r.storeKey", "                FreeUpState.CHECKING -> {\n                    Unit")], []),
    ("B27 recovery double start", [(F + "FreeUpRecovery.kt", "        if (!running.tryEnter()) return RecoveryOutcome(busy = true)\n", "        running.tryEnter()\n")], []),
    ("B28 in progress offered", [(F + "FreeUpRules.kt", "record != null && record.state in busy -> KeptReason.IN_PROGRESS", "false -> KeptReason.IN_PROGRESS")], []),
    ("B29 everything kept", [(F + "FreeUpRules.kt", "            else -> null\n        }\n    }\n\n    /** A copy's path", "            else -> KeptReason.NOT_CHOSEN\n        }\n    }\n\n    /** A copy's path")], []),
    ("B30 folders not chosen offered", [(F + "FreeUpRules.kt", "!kindChosen || (folders != null && BackupSelection.normal(Albums.keyOf(item)) !in folders) -> KeptReason.NOT_CHOSEN", "!kindChosen -> KeptReason.NOT_CHOSEN")], []),
    ("B31 in use offered", [(F + "FreeUpRules.kt", "facts.inUseUnknown || item.id in facts.inUse -> KeptReason.IN_USE", "false -> KeptReason.IN_USE")], []),
    ("B32 recovery copy offered", [(F + "FreeUpRules.kt", "isRecoveryCopy(item.name) -> KeptReason.RECOVERY_COPY", "false -> KeptReason.RECOVERY_COPY")], []),
    ("B33 vault offered", [(F + "FreeUpRules.kt", "item.id in facts.vaultOffered -> KeptReason.VAULT", "false -> KeptReason.VAULT")], []),
    ("B34 unknown state guessed", [(F + "FreeUpStore.kt", "state = FreeUpState.valueOf(o.getString(\"state\")),", "state = runCatching { FreeUpState.valueOf(o.getString(\"state\")) }.getOrDefault(FreeUpState.VERIFIED),")], []),
    ("B35 failed write swallowed", [(F + "FreeUpStore.kt", "        } catch (e: IOException) {\n            throw FreeUpStoreFull(e)\n        }", "        } catch (e: IOException) {\n        }")], []),
    ("B36 a field dropped", [(F + "FreeUpStore.kt", ".put(\"expires\", r.expiresSec)", ".put(\"expires\", 0L)")], []),
    ("B37 filed by id only", [(F + "FreeUpRecord.kt", "fun keyOf(target: String, mediaId: Long): String = \"$target|$mediaId\"", "fun keyOf(target: String, mediaId: Long): String = \"$mediaId\"")], []),
    ("B38 files without a journal", [(F + "FreeUpStore.kt", "        if (!journal.exists()) return true\n", "")], []),
    ("B39 replay not idempotent", [(F + "FreeUpStore.kt", "\"put\" -> decode(o.optJSONObject(\"r\"))?.let { out[it.storeKey] = it }", "\"put\" -> decode(o.optJSONObject(\"r\"))?.let { if (out.remove(it.storeKey) == null) out[it.storeKey] = it }")], []),
    ("B40 notice id clash", [(F + "FreeUpNotices.kt", "const val DONE_ID = 4127", "const val DONE_ID = 4126")], IDS),
    ("B41 locks never let go", [(A + "PhotoWriteLocks.kt", "            taken.asReversed().forEach { it.unlock() }", "            if (held.size < 0) taken.asReversed().forEach { it.unlock() }")], LOCKS),
    ("G1 a delete call", [(F + "LocalOriginals.kt", "    private companion object {\n        /** Ids per query", "    private fun gone(ref: LocalRef) = resolver.delete(uriOf(ref), null, null)\n\n    private companion object {\n        /** Ids per query")], []),
    ("G2 a name in a log", [(F + "FreeUp.kt", "Log.i(TAG, \"move: ended ${it.end}", "Log.i(TAG, \"move: ended ${it.end} at ${dest.name}")], []),
    ("G3 exception passed to a log", [(F + "FreeUp.kt", "            Log.w(TAG, \"choice: the backup's list could not be read\")", "            Log.w(TAG, \"choice: the backup's list could not be read\", e)")], []),
    ("G4a people words", [(F + "FreeUpNotices.kt", "const val STOP = \"Stop\"", "const val STOP = \"Stop finding faces\"")], []),
    ("G4b ml import", [(F + "FreeUpWorker.kt", "import com.markfoundry.gallery.backup.VaultImportHold\n", "import com.markfoundry.gallery.backup.VaultImportHold\nimport com.markfoundry.gallery.ml.ScanPolicy\n")], []),
    ("G5 android in the engine", [(F + "FreeUpRules.kt", "package com.markfoundry.gallery.freeup\n\nimport ", "package com.markfoundry.gallery.freeup\n\nimport android.net.Uri\nimport ")], []),
    ("G6 journal name drifts", [(F + "FreeUpFactsReader.kt", "internal const val SINGLE_JOURNAL = \"single.jsonl\"", "internal const val SINGLE_JOURNAL = \"single2.jsonl\"")], []),
    ("G7 a name in a notice", [(F + "FreeUpNotices.kt", "return FreeUpNotice(TITLE, \"${nf.format(done)} of ${nf.format(p.total)}$bytes\", done, p.total)", "return FreeUpNotice(TITLE, \"${nf.format(done)} of ${nf.format(p.total)}$bytes IMG/x\", done, p.total)")], []),
    ("G8 a second Trash request", [(F + "FreeUpMover.kt", "    suspend fun putBack(requests: TrashRequests, batch: String): PutBackResult = locked {\n", "    suspend fun putBack(requests: TrashRequests, batch: String): PutBackResult = locked {\n        if (batch.isEmpty()) requests.trash(emptyList())\n")], []),
    ("G9a not dataSync", [(F + "FreeUpWorker.kt", "ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)", "ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)")], []),
    ("G9b no Stop", [(F + "FreeUpWorker.kt", "            .addAction(0, FreeUpNotices.STOP, stop)\n", "")], []),
    ("B42 checker compares nothing", [(F + "FreeUpChecker.kt", "if (copied.size != print.size || copied.sha256 != print.sha256) return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)", "if (false) return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)")], []),
    # Round 2.
    ("R1a home accepted", [(F + "FreeUpRules.kt", "        if (volume.lowercase(Locale.ROOT) in phoneRoots) return null to FreeUpRefusal.ON_THIS_PHONE\n", "")], []),
    ("R1b any volume mounted", [(F + "FreeUpRules.kt", "return if (same.any { it.mounted }) null else FreeUpRefusal.NOT_CONNECTED", "return null")], []),
    ("R1c phone volume of that id", [(F + "FreeUpRules.kt", "if (id.lowercase(Locale.ROOT) in phoneRoots || same.any { it.primary }) return FreeUpRefusal.ON_THIS_PHONE", "if (id.lowercase(Locale.ROOT) in phoneRoots) return FreeUpRefusal.ON_THIS_PHONE")], []),
    ("R1d id case kept", [(F + "FreeUpRules.kt", "v.uuid != null && v.uuid.equals(id, ignoreCase = true)", "v.uuid != null && v.uuid == id")], []),
    ("R1e volume not asked", [(F + "FreeUpRules.kt", "        if (onVolume != null) return onVolume\n", "")], []),
    # Item 2: a late Allow after a revert.
    ("R2a mover revert drops the request", [(F + "FreeUpMover.kt", "asked.wait.settlesAsAnswered -> stayed += r.copy(state = FreeUpState.VERIFIED)", "asked.wait.settlesAsAnswered -> stayed += r.copy(state = FreeUpState.VERIFIED, batch = \"\", sentAt = 0)")], []),
    ("R2b recovery revert drops the request", [(F + "FreeUpRecovery.kt", "                changes += r.copy(state = FreeUpState.VERIFIED)\n", "                changes += r.copy(state = FreeUpState.VERIFIED, batch = \"\", sentAt = 0)\n")], []),
    ("R2c recovery ignores a late Allow", [(F + "FreeUpRecovery.kt", "} else if (r.askedOnce && rowOf(r).getOrNull()?.trashed == true) {", "} else if (false && rowOf(r).getOrNull()?.trashed == true) {")], []),
    ("R2d gate ignores a late Allow", [(F + "FreeUpMover.kt", "row.trashed && r.askedOnce && FreeUpRules.answers(r, row) -> when (AfterMove.check(local, r, row, before = null)) {", "row.trashed && false -> when (AfterMove.check(local, r, row, before = null)) {")], []),
    ("R2e gate late Allow unchecked", [(F + "FreeUpMover.kt", "row.trashed && r.askedOnce && FreeUpRules.answers(r, row) -> when (AfterMove.check(local, r, row, before = null)) {", "row.trashed && r.askedOnce && FreeUpRules.answers(r, row) -> when (AfterMove.Verdict.SAME) {")], []),
    ("R2g recovery window on the wall clock", [(F + "FreeUpRecovery.kt", "elapsed() - maxOf(appStartMs, sent.of(r.storeKey) ?: appStartMs) < waitMs", "now() - appStartMs < waitMs")], []),
    ("R2h recovery window from the start only", [(F + "FreeUpRecovery.kt", "maxOf(appStartMs, sent.of(r.storeKey) ?: appStartMs)", "appStartMs")], []),
    ("R2i mover wait on the wall clock", [(F + "FreeUpMover.kt", "        val wait = TrashWait(elapsed())\n", "        val wait = TrashWait(now())\n"), (F + "FreeUpMover.kt", "wait.poll(elapsed(), all,", "wait.poll(now(), all,")], []),
    # Item 3: the restore at start, with or without a drive.
    ("R3a start offers every time", [(F + "FreeUpRecovery.kt", "if (settle().busy || offered.get()) return 0", "if (settle().busy) return 0"), (F + "FreeUpRecovery.kt", "if (n <= 0 || !offered.compareAndSet(false, true)) return 0", "if (n <= 0) return 0")], []),
    ("R3d a busy start uses up the offer", [(F + "FreeUpRecovery.kt", "if (settle().busy || offered.get()) return 0", "settle()\n        if (offered.get()) return 0")], []),
    ("R3b restore needs a destination", [(F + "FreeUp.kt", "        if (requests != null) restorer().putBackChanged(requests)\n", "        if (requests != null && dest != null) mover(dest).putBackChanged(requests)\n")], []),
    ("R3c shell puts nothing back at start", [(A + "MediaActions.kt", "freeUp.putBackAtStart(startScope, actions.freeUpRequests())", "Unit")], []),
    # Item 4: the permanent-delete note.
    ("R4a note looks at another drive", [(F + "FreeUpCounts.kt", "val seen = if (current != null) looks else null", "val seen = looks")], []),
    ("R4b note dated by no check", [(F + "FreeUpCounts.kt", "val checked = ours.map { it.verifiedAt }.filter { it > 0 }", "val checked = ours.map { it.verifiedAt }")], []),
    ("R4c present tense", [(F + "FreeUpNotices.kt", "\"It was checked against its copy on $drive$`when`.\"", "\"Its only copy is on $drive.\"")], []),
    ("R4d not-looked unsaid", [(F + "FreeUpNotices.kt", "!note.looked -> listOf(\"${note.destination} is not connected or could not be read, so $its not looked at now.\")", "!note.looked -> emptyList()")], []),
    ("R4e note looks while unmounted", [(F + "FreeUp.kt", "val looks = if (!look) null else current().first?.let { dest ->", "val looks = if (!look) null else destination().first?.let { dest ->")], []),
    ("R4f viewer asks only by setting", [(M + "ui/viewer/" + "ViewerScreen.kt", "if (DeleteNote.ask(note, settings.confirmPermanentDelete)) {", "if (settings.confirmPermanentDelete) {")], []),
    # Item 5: a row that is not visible.
    ("R5a recovery moving null is gone", [(F + "FreeUpRecovery.kt", "            row == null && !local.absenceIsGone(r.volume) -> out.notThere()\n            // Our request only moves to Trash", "            // Our request only moves to Trash")], []),
    ("R5b recovery in Trash null is gone", [(F + "FreeUpRecovery.kt", "            row == null && !local.absenceIsGone(r.volume) -> out.notThere()\n            row == null -> {\n                changes += r.copy(state = FreeUpState.FREED, freedAt = t)\n                out.copy(freed = out.freed + 1)\n            }\n            !row.trashed", "            row == null -> {\n                changes += r.copy(state = FreeUpState.FREED, freedAt = t)\n                out.copy(freed = out.freed + 1)\n            }\n            !row.trashed")], []),
    ("R5c recovery emptying null is gone", [(F + "FreeUpRecovery.kt", "            row == null && !local.absenceIsGone(r.volume) -> out.notThere()\n            row == null -> {\n                changes += r.copy(state = FreeUpState.FREED, freedAt = t)\n                out.copy(freed = out.freed + 1)\n            }\n            row.trashed", "            row == null -> {\n                changes += r.copy(state = FreeUpState.FREED, freedAt = t)\n                out.copy(freed = out.freed + 1)\n            }\n            row.trashed")], []),
    ("R5d settle null is gone", [(F + "FreeUpMover.kt", "                row == null && !local.absenceIsGone(r.volume) -> waiting++\n", "")], []),
    ("R5e restore null is gone", [(F + "FreeUpMover.kt", "                row == null && !local.absenceIsGone(r.volume) -> r.stillInTrash()\n", "")], []),
    ("R5f gate null is gone", [(F + "FreeUpMover.kt", "                    row == null && !local.absenceIsGone(r.volume) -> unread++\n", "")], []),
    ("R5g partial access tells", [(F + "LocalPort.kt", "if (volume.isBlank() || !fullAccess || mounted == null) return false", "if (volume.isBlank() || mounted == null) return false")], []),
    # Item 6: half a group.
    ("R6a group size ignored", [(F + "FreeUpRules.kt", "        if (members.any { it.groupSize != members.size }) return false\n", "")], []),
    ("R6b checker keeps no size", [(F + "FreeUpChecker.kt", "groupSize = ", "groupSize = 0 * ")], []),
    # Item 7: the rules at the move.
    ("R7a offered ignored", [(F + "FreeUpRules.kt", "        if (offered != null && members.any { it.mediaId !in offered }) return false\n", "")], []),
    ("R7b offered group size ignored", [(F + "FreeUpRules.kt", "return offered == null || members.all { offered[it.mediaId] == members.size }", "return true")], []),
    ("R7d unreadable choices are the defaults", [(F + "FreeUpStore.kt", "        } catch (e: Exception) {\n            null\n        }", "        } catch (e: Exception) {\n            FreeUpOptions()\n        }")], []),
    ("R7c move offers nothing", [(F + "FreeUp.kt", "mover(dest, choice.candidates.associate { it.item.id to it.groupSize }).move(", "mover(dest).move(")], []),
    # Item 8: a store that holds less than its file.
    ("R8a damaged store known", [(F + "FreeUpFactsReader.kt", "if (!readWhole(healthy, File(app.filesDir, name))) idUnknown = true", "if (false) idUnknown = true")], []),
    ("R8b bak never asked", [(F + "FreeUpFactsReader.kt", "return !bak.exists() || (file.exists() && file.lastModified() > bak.lastModified())", "return true")], []),
    ("R8c private unknown ignored", [(F + "FreeUpRules.kt", "(facts.privateUnknown || Albums.keyOf(item) in facts.privateFolders)", "(Albums.keyOf(item) in facts.privateFolders)")], []),
    ("R8d healthy is always", [(M + "data/OrganizeStores.kt", "val healthy: Boolean get() = !readOnly && !movedAside", "val healthy: Boolean get() = !readOnly")], ["com.markfoundry.gallery.data.JsonFileStateTest"]),
    # Item 9: a copy read back from the phone's memory.
    ("R9a no day", [(F + "FreeUpRules.kt", "copyAtMs <= 0 || nowMs - copyAtMs < FreeUpLimits.COPY_SETTLE_MS || copyAtMs >= facts.copiesSettledBeforeMs", "copyAtMs <= 0 || copyAtMs >= facts.copiesSettledBeforeMs")], []),
    ("R9b no restart or unplug", [(F + "FreeUpRules.kt", "copyAtMs <= 0 || nowMs - copyAtMs < FreeUpLimits.COPY_SETTLE_MS || copyAtMs >= facts.copiesSettledBeforeMs", "copyAtMs <= 0 || nowMs - copyAtMs < FreeUpLimits.COPY_SETTLE_MS")], []),
    # Items 10 to 19.
    ("R10 a null row never settles", [(F + "FreeUpMover.kt", "fold({ it == null || it.trashed == wantTrashed }, { false })", "fold({ it != null && it.trashed == wantTrashed }, { false })")], []),
    ("R11 a sizeless row stops all", [(F + "LocalOriginals.kt", "                        unreadable += id\n", "                        throw e\n")], []),
    ("R12a compacts over damage", [(F + "FreeUpStore.kt", "        if (damaged) return false\n", "")], []),
    ("R12b unread records not damage", [(F + "FreeUpStore.kt", "if (snap.readOnly || snap.movedAside != null || unread > 0) damaged = true", "if (snap.readOnly || snap.movedAside != null) damaged = true")], []),
    ("R15 done while watched", [(F + "FreeUpNotices.kt", "verified > 0 && !appVisible", "verified > 0")], []),
    ("R16a destination not asked per batch", [(F + "FreeUpMover.kt", "if (nowDest == null || nowDest.target != dest.target || nowDest.stamp != dest.stamp) {", "if (false) {")], []),
    ("R16b gone told as changed", [(F + "FreeUpMover.kt", "if (why == FreeUpRefusal.NOT_CONNECTED) MoveEnd.DESTINATION_GONE else MoveEnd.DESTINATION_CHANGED", "MoveEnd.DESTINATION_CHANGED")], []),
    ("R17a shared copies all go", [(F + "FreeUpRules.kt", "val stay = if (path in taken) sharing else sharing.sortedBy { it.key }.drop(1)", "val stay = if (path in taken) sharing else emptyList()")], []),
    ("R17b a freed copy not seen", [(F + "FreeUpRules.kt", "val stay = if (path in taken) sharing else sharing.sortedBy { it.key }.drop(1)", "val stay = sharing.sortedBy { it.key }.drop(1)")], []),
    ("R17c path case kept", [(F + "FreeUpRules.kt", "private fun pathKey(destPath: String): String = destPath.lowercase(Locale.ROOT)", "private fun pathKey(destPath: String): String = destPath")], []),
    ("R19 answers per screen", [(F + "FreeUp.kt", "override val answered: Int get() = ProcessDialogs.ANSWERED.get()", "override val answered: Int get() = actions.answered")], []),
    # The guard's own scanner, broken on purpose: its self-checks must see it.
    ("T1 log scanner blind to names", [(T + "FreeUpGuardsTest.kt", "(name|relativePath|", "(relativePath|")], []),
    ("T2 scan looks elsewhere", [(T + "FreeUpGuardsTest.kt", 'private val roots = listOf("freeup/", "ui/freeup/")', 'private val roots = listOf("freeupx/", "ui/freeup/")')], []),
    ("S1a any trash is a late Allow", [(F + "FreeUpRules.kt", "return at >= from - FreeUpLimits.TRASH_TIME_SLACK_MS && at <= r.sentAt + FreeUpLimits.LATE_ALLOW_MS", "return true")], []),
    ("S1b a trash before the request answers it", [(F + "FreeUpRules.kt", "return at >= from - FreeUpLimits.TRASH_TIME_SLACK_MS && at <= r.sentAt + FreeUpLimits.LATE_ALLOW_MS", "return at <= r.sentAt + FreeUpLimits.LATE_ALLOW_MS")], []),
    ("S1c still as moved ignores the expiry", [(F + "FreeUpRules.kt", " && (r.expiresSec <= 0 || row.expiresSec == r.expiresSec)", "")], []),
    ("S1d still as moved ignores size and date", [(F + "FreeUpRules.kt", "row.trashed && row.sizeBytes == r.sizeBytes && row.modifiedSec * 1000 == r.modifiedMs && ", "row.trashed && ")], []),
    ("S1e recovery keeps a retrashed IN_TRASH", [(F + "FreeUpRecovery.kt", "            !FreeUpRules.stillAsMoved(r, row) -> {", "            false -> {")], []),
    ("S1f note never marks a retrashed one", [(F + "FreeUpCounts.kt", "rows[r.mediaId]?.let { it.trashed && !FreeUpRules.stillAsMoved(r, it) } == true", "false")], []),
    ("S1g note counts without the rows", [(F + "FreeUpCounts.kt", "r.mediaId in wanted && rows[r.mediaId]?.let { FreeUpRules.stillAsMoved(r, it) } == true", "r.mediaId in wanted")], []),
    ("S2a note leaves out the changed", [(F + "FreeUpCounts.kt", "r.isChangedLeft && r.mediaId in wanted &&", "false && r.mediaId in wanted &&")], []),
    ("S2b confirm by setting only", [(F + "FreeUpNotices.kt", "note.note != null || note.unknown || setting", "note.unknown || setting")], []),
    ("S2c unreadable list deletes", [(F + "FreeUpNotices.kt", "note.note != null || note.unknown || setting", "note.note != null || setting")], []),
    ("S2d changed line unsaid", [(F + "FreeUpNotices.kt", "        if (note.changed > 0) {", "        if (false) {")], []),
    ("S2e a start offer not shown is used up", [(F + "FreeUpRecovery.kt", "        offered.set(false)\n", "")], []),
    ("S3a changed taken out by hand stays changed", [(F + "FreeUpRecovery.kt", "            !row.trashed -> {\n                changes += r.copy(state = FreeUpState.PUT_BACK)\n", "            false -> {\n                changes += r.copy(state = FreeUpState.PUT_BACK)\n")], []),
    ("S3b same trash ignores the expiry", [(F + "FreeUpRules.kt", "row.trashed && r.expiresSec > 0 && row.expiresSec == r.expiresSec", "row.trashed")], []),
    ("S3c put back changed in any trash", [(F + "FreeUpMover.kt", "return left.filter { r -> rows[r.mediaId]?.let { FreeUpRules.sameTrash(r, it) } == true }", "return left.filter { r -> rows[r.mediaId]?.trashed == true }")], []),
    ("S3d recovery takes any trash as the answer", [(F + "FreeUpRecovery.kt", "if (FreeUpRules.answers(r, row)) return lateAnswer(", "if (true) return lateAnswer(")], []),
    ("S4a a failed save believed in this run", [(F + "FreeUpStore.kt", "        optionsLost = !ok\n", "        optionsLost = false\n")], []),
    ("S4b a failed save still believed", [(F + "FreeUpStore.kt", "if (optionsLost || File(dir, OPTIONS_SAVING).exists()) return null", "if (File(dir, OPTIONS_SAVING).exists()) return null")], []),
    ("S5a never looked at", [(F + "FreeUpNotices.kt", "fun looks(note: DeleteNote): Boolean = (note.note?.count ?: 0) > 0", "fun looks(note: DeleteNote): Boolean = false")], []),
    ("S5b looking unsaid", [(F + "FreeUpNotices.kt", "            looking && note.destination.isNotBlank() -> listOf(\"Looking at ${note.destination} now.\")\n", "")], []),
    ("S5c a failed look keeps looking", [(F + "FreeUpNotices.kt", "if (looked.note != null) looked else quick.copy(looking = false)", "if (looked.note != null) looked else quick")], []),
    ("S6a unplug noted from any list", [(F + "FreeUpRules.kt", "refusal == FreeUpRefusal.NOT_CONNECTED && volumes != null && volumes.any { it.primary }", "refusal == FreeUpRefusal.NOT_CONNECTED")], []),
    ("S6b no volume list lets it go on", [(F + "FreeUpRules.kt", "if (volumes == null) return if (id.lowercase(Locale.ROOT) in phoneRoots) FreeUpRefusal.ON_THIS_PHONE else FreeUpRefusal.NOT_CONNECTED", "if (volumes == null) return null")], []),
    ("S8a a note dated ahead counts", [(F + "FreeUpRules.kt", "it.atMs in 1..nowMs", "it.atMs > 0")], []),
    ("S8b a note of another boot counts", [(F + "FreeUpRules.kt", "boot != null && it.boot == boot && ", "")], []),
    ("S8c a new boot waits a minute", [(F + "FreeUpStore.kt", "if (last != null && last.optInt(\"boot\", -1) == boot && atMs", "if (last != null && atMs")], []),
    ("S9a rows of every asked record", [(F + "FreeUpRecovery.kt", "it.state in looked || (it.state == FreeUpState.VERIFIED && it.askedOnce) || it.changedAfterAsking || it.isChangedLeft", "it.state in looked || it.askedOnce || it.isChangedLeft")], []),
    ("S9b a deleted changed one stays looked up", [(F + "FreeUpRecovery.kt", "                changes += r.copy(why = FreeUpWhy.GONE)\n                out\n", "                out\n")], []),
    ("S10 restore race is LEFT", [(F + "FreeUpMover.kt", "                row == null && r.state == FreeUpState.IN_TRASH -> r.copy(state = FreeUpState.FREED, why = null, freedAt = now())\n", "")], []),
    ("S11 a held check succeeds", [(F + "FreeUpWorker.kt", "if (result.busy) return@withContext Result.retry()", "if (result.busy) return@withContext Result.success()")], []),
    ("S12 choices saved on the main thread", [(F + "FreeUp.kt", "        work.launch {\n            val before = store.options()\n", "        run {\n            val before = store.options()\n")], []),
    ("S14a Android folder allowed", [(F + "FreeUpRules.kt", "        if (inAndroidFolder(tree)) return null to FreeUpRefusal.IN_ANDROID_FOLDER\n", "")], []),
    ("S14b Android folder by case", [(F + "FreeUpRules.kt", "path.substringBefore('/').equals(\"Android\", ignoreCase = true)", "path.substringBefore('/') == \"Android\"")], []),
    ("S15 drive before the backup", [(F + "FreeUpRules.kt", "        if (backupRunning()) return FreeUpRefusal.BACKUP_RUNNING\n        if (onVolume != null) return onVolume\n", "        if (onVolume != null) return onVolume\n        if (backupRunning()) return FreeUpRefusal.BACKUP_RUNNING\n")], []),
    ("SA1 put back in one request", [(F + "FreeUpMover.kt", "for (chunk in FreeUpRules.putBackChunks(items, batchSize)) {", "for (chunk in listOf(items)) {")], []),
    ("SA2 put back goes on after a decline", [(F + "FreeUpMover.kt", "            if (settled.any { it.state == FreeUpState.IN_TRASH || it.isChangedLeft }) break\n", "")], []),
    ("SA3 put back splits groups", [(F + "FreeUpRules.kt", "val units = records.groupBy { it.group.ifEmpty { \"id:${it.mediaId}\" } }.values.flatMap { it.sortedBy { r -> r.mediaId }.chunked(limit) }", "val units = records.sortedBy { it.mediaId }.map { listOf(it) }")], []),
    ("SA4 put back says all came back", [(F + "FreeUpMover.kt", "PutBackResult(back, items.size, left, gone = items.size - back - left)", "PutBackResult(back, back, 0)")], []),
    ("SA5 a held put back is quiet", [(F + "FreeUpMover.kt", "} ?: PutBackResult(0, 0, 0, busy = true)", "} ?: PutBackResult(0, 0, 0)")], []),
    ("SA6 a big Restore in one request", [(A + "ActionEngine.kt", "if (kind in IN_TURNS && refused.isNotEmpty() && (refused.size > maxUris || leftOut > 0)) {", "if (false) {")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("SA7 turns go on after a short one", [(A + "ActionEngine.kt", "                if (landed.size < turn.size) {", "                if (false) {")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("SA8 a turn trusts the answer", [(A + "ActionEngine.kt", "val landed = if (ui.ask(kind, turn)) leftTrash(turn) else emptyList()", "val landed = if (ui.ask(kind, turn)) turn else emptyList()")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("SB2a the drive name not kept at the check", [(F + "FreeUpChecker.kt", "groupSize = c.groupSize, destName = dest.name,", "groupSize = c.groupSize,")], []),
    ("SB2b the drive name not stored", [(F + "FreeUpStore.kt", ".put(\"destName\", r.destName)", "")], []),
    ("SB4a the cloud is no destination", [(F + "FreeUpRules.kt", "fun isCloud(treeUri: String?, hasDestination: Boolean): Boolean = treeUri == null && hasDestination", "fun isCloud(treeUri: String?, hasDestination: Boolean): Boolean = false")], []),
    ("SB4b cloud rule not asked", [(F + "FreeUpRules.kt", "        if (isCloud(config.treeUri, config.hasDestination)) return null to FreeUpRefusal.CLOUD_DESTINATION\n", "")], []),
    ("SB3 a held recover compacts", [(F + "FreeUp.kt", "        if (settle(dest).busy) return@withContext\n", "        if (settle(dest).busy && false) return@withContext\n")], []),
    ("T1a a put back that did not run uses the offer up", [(F + "FreeUpRecovery.kt", "            if (!ran && !sent.get()) offered.set(false)\n", "")], []),
    ("T1b a closed screen uses the offer up", [(F + "FreeUpRecovery.kt", "        } finally {\n            if (!ran && !sent.get()) offered.set(false)\n        }", "        } catch (e: IOException) {\n            throw e\n        }\n        if (!ran && !sent.get()) offered.set(false)")], []),
    ("T1c any start-up put back ran", [(F + "FreeUpMover.kt", "        out || changedInTrashOrNull()?.isEmpty() == true\n    } ?: false", "        true\n    } ?: false")], []),
    ("T1d a held start-up put back ran", [(F + "FreeUpMover.kt", "        out || changedInTrashOrNull()?.isEmpty() == true\n    } ?: false", "        out || changedInTrashOrNull()?.isEmpty() == true\n    } ?: true")], []),
    ("T2a request time not taken again", [(F + "FreeUpMover.kt", "            val out = moving.map { it.copy(sentAt = now()) }\n", "            val out = moving\n")], []),
    ("T2b slack widened to 30 s again", [(F + "FreeUpEngine.kt", "const val TRASH_TIME_SLACK_MS = 5_000L", "const val TRASH_TIME_SLACK_MS = 30_000L")], []),
    ("T3a unread rows counted as they are", [(F + "FreeUpCounts.kt", "        if (rows == null || asked.any { it.mediaId !in rows || it.state == FreeUpState.MOVING }) {\n            return if (asked.isEmpty()) null else FreeUpTrashNote(0, \"\", unknown = true)\n        }\n        val ours = inTrash(records, ids, rows)\n        val changed = changedInTrash(records, ids, rows)", "        val ours = if (rows == null) records.filter { it.state == FreeUpState.IN_TRASH && it.mediaId in ids } else inTrash(records, ids, rows)\n        val changed = if (rows == null) emptyList() else changedInTrash(records, ids, rows)")], []),
    ("T3b an unknown note is a note", [(F + "FreeUpNotices.kt", "if (note?.unknown == true) DeleteNote(null, unknown = true) else DeleteNote(note)", "DeleteNote(note)")], []),
    ("T3c the line ignores unknown", [(F + "FreeUpNotices.kt", "        if (note.unknown) return UNKNOWN\n", "")], []),
    ("T3d service counts unread rows", [(F + "FreeUp.kt", "            return FreeUpTrashNote(0, \"\", unknown = true)\n        }\n        val notOurs = FreeUpCounts.notOursAnyMore(asked, ids, rows)", "            emptyMap()\n        }\n        val notOurs = FreeUpCounts.notOursAnyMore(asked, ids, rows)")], []),
    ("T4a put back ignores a second trash", [(F + "FreeUpMover.kt", "                FreeUpRules.stillAsMoved(r, row) -> sending += r.copy(why = FreeUpWhy.TAKEN_BACK)", "                true -> sending += r.copy(why = FreeUpWhy.TAKEN_BACK)")], []),
    ("T4b put back takes unread rows as gone", [(F + "FreeUpMover.kt", "            return@locked PutBackResult(0, items.size, items.size)\n", "            items.associate { it.mediaId to null }\n")], []),
    ("T5 gone not counted", [(F + "FreeUpMover.kt", "PutBackResult(back, items.size, left, gone = items.size - back - left)", "PutBackResult(back, items.size, left)")], []),
    ("T6 changed late Allow counted twice", [(F + "FreeUpMover.kt", "            tally.changed += before.changed\n", "            tally.changed += before.changed + before.changedInTrash.size\n")], []),
    ("T7 delete turns read the Trash once", [(A + "ActionEngine.kt", "                val turn = if (!onlyStillTrashed) {\n", "                val turn = if (true) {\n")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("T8a the saving marker not believed", [(F + "FreeUpStore.kt", "if (optionsLost || File(dir, OPTIONS_SAVING).exists()) return null", "if (optionsLost) return null")], []),
    ("T8b no marker before the write", [(F + "FreeUpStore.kt", "(saving.exists() || runCatching { saving.createNewFile() }.getOrDefault(false)) &&", "")], []),
    ("T8c the marker never taken away", [(F + "FreeUpStore.kt", ".toString()) && saving.delete()", ".toString())")], []),
    ("T9a any kept choices start a check", [(F + "FreeUpRules.kt", "        saved != asked -> CheckEnd.STOPPED\n", "")], []),
    ("T9b the worker starts whatever is kept", [(F + "FreeUpWorker.kt", "FreeUpRules.choicesEnd(service.store.options(), options)?.let { end ->", "FreeUpRules.choicesEnd(options, options)?.let { end ->")], []),
    # Round 5.
    ("U1a start-up put back not started on a closed screen", [(F + "FreeUpRecovery.kt", "scope.launch(start = CoroutineStart.ATOMIC) { putBackOnce(delayMs, putBack) }", "scope.launch { putBackOnce(delayMs, putBack) }")], []),
    ("U1b a closed shell still shows the line", [(A + "MediaActions.kt", "                if (!startScope.isActive) return@recoverAtStart false\n", "")], []),
    ("U1c a sent put back gives the offer back", [(F + "FreeUpRecovery.kt", "if (!ran && !sent.get()) offered.set(false)", "if (!ran) offered.set(false)")], []),
    ("U2a an unread Trash is a run", [(F + "FreeUpMover.kt", "        } catch (e: IOException) {\n            return null\n        }\n        return left.filter", "        } catch (e: IOException) {\n            return emptyList()\n        }\n        return left.filter")], []),
    ("U2b an unshown put back counts as sent", [(F + "FreeUpMover.kt", "if (requests.unasked == seenUnasked) onSent()", "onSent()")], []),
    ("U4a move answer count taken before the request", [(F + "FreeUpMover.kt", "            val seenUnasked = requests.unasked\n            requests.trash(moving.map { it.item() })?.join()\n            val seen = requests.answered\n", "            val seen = requests.answered\n            val seenUnasked = requests.unasked\n            requests.trash(moving.map { it.item() })?.join()\n")], []),
    ("U4b put back answer count taken before the request", [(F + "FreeUpMover.kt", "        val seenUnasked = requests.unasked\n        requests.restore(items.map { it.item() })?.join()\n        val seen = requests.answered\n", "        val seen = requests.answered\n        val seenUnasked = requests.unasked\n        requests.restore(items.map { it.item() })?.join()\n")], []),
    ("U5a full disk stops put back", [(F + "FreeUpMover.kt", "        putIfRoom(settled)\n", "        store.put(settled)\n")], []),
    ("U5b full disk fails after the restore", [(F + "FreeUpMover.kt", "        putIfRoom(out)\n        return out", "        store.put(out)\n        return out")], []),
    ("U5c left counted from the store", [(F + "FreeUpMover.kt", "        val left = items.count { inBatch(after[it.storeKey] ?: it) }", "        val left = store.all().count(::inBatch)")], []),
    ("U6 a row with no size ignored", [(F + "FreeUpCounts.kt", "asked.any { it.mediaId !in rows || it.state == FreeUpState.MOVING }", "asked.any { it.state == FreeUpState.MOVING }")], []),
    ("U7a declined late-Allow restore not counted", [(F + "FreeUpMover.kt", "            tally.changed += back.count { it.isChangedLeft }\n        }\n        return end", "        }\n        return end")], []),
    ("U7b declined settle restore not counted", [(F + "FreeUpMover.kt", "            tally.changed += back.count { it.isChangedLeft }\n            tally.notMoved", "            tally.notMoved")], []),
    ("U9a lower bound from the second stamp", [(F + "FreeUpRules.kt", "        val from = if (r.firstSentAt in 1..r.sentAt) r.firstSentAt else r.sentAt\n", "        val from = r.sentAt\n")], []),
    ("U9b first stamp after the second believed", [(F + "FreeUpRules.kt", "        val from = if (r.firstSentAt in 1..r.sentAt) r.firstSentAt else r.sentAt\n", "        val from = if (r.firstSentAt > 0) r.firstSentAt else r.sentAt\n")], []),
    ("U9c window end from the first stamp", [(F + "FreeUpRules.kt", "return at >= from - FreeUpLimits.TRASH_TIME_SLACK_MS && at <= r.sentAt + FreeUpLimits.LATE_ALLOW_MS", "return at >= from - FreeUpLimits.TRASH_TIME_SLACK_MS && at <= from + FreeUpLimits.LATE_ALLOW_MS")], []),
    ("U9d first stamp not kept", [(F + "FreeUpStore.kt", "firstSentAt = o.optLong(\"firstSent\", 0L)", "firstSentAt = 0L")], []),
    ("U9e first stamp not set by the move", [(F + "FreeUpMover.kt", "sentAt = asking, firstSentAt = asking)", "sentAt = asking)")], []),
    ("U10a direct delete not read per chunk", [(A + "ActionEngine.kt", "chunked(kind, items, stillIn) { item ->", "chunked(kind, items) { item ->")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("U10b unreadable part way said as a stop", [(A + "ActionEngine.kt", "                lostTrash -> {\n                    ui.changed()\n                    onStopped()\n                    ui.trashUnreadable(done, items.size)\n                }\n", "")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("U10c turns unreadable said as a stop", [(A + "ActionEngine.kt", "                lostTrash -> ui.trashUnreadable(done, items.size)\n", "")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("U10d left out not told", [(A + "ActionEngine.kt", "                    if (leftOut > 0) {\n                        onStopped()\n                        ui.stopped(kind, done, items.size)\n                    }\n", "")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("U10e Trash screen says its own count too", [(M + "ui/albums/TrashScreen.kt", "if (told || count == null || count == 0)", "if (count == null || count == 0)")], ["com.markfoundry.gallery.ui.albums.TrashDeleteGuardTest"]),
    ("U10f Trash screen reads its count before the engine ends", [(M + "ui/albums/TrashScreen.kt", "            job?.join()\n", "")], ["com.markfoundry.gallery.ui.albums.TrashDeleteGuardTest"]),
    ("U11a other choices keep the waiting check", [(F + "FreeUpRules.kt", "fun replacesCheck(before: FreeUpOptions?, asked: FreeUpOptions): Boolean = before != asked", "fun replacesCheck(before: FreeUpOptions?, asked: FreeUpOptions): Boolean = false")], []),
    ("U11b scheduler always keeps", [(F + "FreeUpWorker.kt", "if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP", "ExistingWorkPolicy.KEEP")], []),
    # Round 6.
    ("V1a what goes to the dialog not read again", [(A + "ActionEngine.kt", "                if (stillIn != null && refused.isNotEmpty()) {\n                    val still = withContext(io) { stillIn(refused.toList()) }\n                    refused.clear()\n                    refused += still\n                }\n", "")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("V1b direct delete whatever the Trash", [(A + "ActionEngine.kt", "BulkKind.DELETE -> if (onlyTrashed) port.deleteIfTrashed(item) else port.delete(item)", "BulkKind.DELETE -> port.delete(item)")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("V1c phone delete not conditional", [(A + "MediaActions.kt", "resolver.delete(item.uri, \"${MediaStore.MediaColumns.IS_TRASHED} = 1\", null)", "resolver.delete(item.uri, null, null)")], ["com.markfoundry.gallery.ui.albums.TrashDeleteGuardTest"]),
    ("V2 left out and some for the dialog in one request", [(A + "ActionEngine.kt", "(refused.size > maxUris || leftOut > 0)", "refused.size > maxUris")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("V3 turns start whole after a left out one", [(A + "ActionEngine.kt", "startsWhole = leftOut == 0)", "startsWhole = true)")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    ("V4 Trash read takes rows out of it", [(A + "MediaActions.kt", "putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)", "putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)")], ["com.markfoundry.gallery.ui.albums.TrashDeleteGuardTest"]),
    ("V5a full disk at the settle stops the put back", [(F + "FreeUpMover.kt", "        val written = putIfRoom(updates + stayed + changed + landed.values + repair)", "        val written = store.put(updates + stayed + changed + landed.values + repair).let { true }")], []),
    ("V5e a full disk at the settle ends done", [(F + "FreeUpMover.kt", "        if (!written) return MoveEnd.NO_ROOM\n", "")], []),
    ("V5b a MOVING record is a known note", [(F + "FreeUpCounts.kt", "asked.any { it.mediaId !in rows || it.state == FreeUpState.MOVING }", "asked.any { it.mediaId !in rows }")], []),
    ("V5c counts leave MOVING out", [(F + "FreeUpCounts.kt", "it.isChangedLeft || it.state == FreeUpState.MOVING) }", "it.isChangedLeft) }")], []),
    ("V5d service leaves MOVING out", [(F + "FreeUp.kt", "val asked = FreeUpCounts.atDelete(all, ids)", "val asked = all.filter { it.mediaId in ids && (it.state == FreeUpState.IN_TRASH || it.isChangedLeft) }")], []),
    ("V8 no check after the start-up delay", [(F + "FreeUpRecovery.kt", "            currentCoroutineContext().ensureActive()\n", "")], []),
    ("V9 unreadable Trash not told to the screen", [(A + "ActionEngine.kt", "                    ui.changed()\n                    onStopped()\n                    ui.trashUnreadable()\n", "                    ui.changed()\n                    ui.trashUnreadable()\n")], ["com.markfoundry.gallery.actions.ActionEngineTest"]),
    # Round 7.
    ("W1a no room between batches loses the counts", [(F + "FreeUpMover.kt", "            } catch (e: FreeUpStoreFull) {\n                // No room for the list before", "            } catch (e: TargetUnavailable) {\n                // No room for the list before")], []),
    ("W1b no room keeps no earlier batch", [(F + "FreeUpMover.kt", "tally = before.copy(end = MoveEnd.NO_ROOM, notMoved = before.notMoved + batches.drop(n).sumOf { it.size })", "tally = Tally(end = MoveEnd.NO_ROOM)")], []),
    ("W2 put back does not settle first", [(F + "FreeUp.kt", "        settle(destination().first)\n        restorer().putBack(requests, batch)", "        restorer().putBack(requests, batch)")], []),
    ("W3a a changed MOVING row is checked again", [(F + "FreeUpRecovery.kt", "            row.sizeBytes != r.sizeBytes || row.modifiedSec * 1000 != r.modifiedMs || row.generation != r.generation -> {", "            false -> {")], []),
    ("W3b generation not compared", [(F + "FreeUpRecovery.kt", " || row.generation != r.generation -> {", " -> {")], []),
    ("W3c a late Allow of a changed one not caught", [(F + "FreeUpRecovery.kt", "FreeUpState.NO_MATCH -> if (r.changedAfterAsking && rowOf(r).getOrNull()?.trashed == true) {", "FreeUpState.NO_MATCH -> if (false) {")], []),
    ("W3d its row not read", [(F + "FreeUpRecovery.kt", " || it.changedAfterAsking || it.isChangedLeft }", " || it.isChangedLeft }")], []),
    ("W5 viewer deletes whatever the Trash", [(M + "ui/viewer/ViewerScreen.kt", "                actions.deletePermanently(listOf(item), onlyStillTrashed = true)\n            },", "                actions.deletePermanently(listOf(item))\n            },")], ["com.markfoundry.gallery.ui.albums.TrashDeleteGuardTest"]),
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
    for name, edits, extra in MUTATIONS:
        tag = name.split()[0]
        if only and tag not in only and not any(o.endswith("*") and tag.startswith(o[:-1]) for o in only):
            continue
        originals = {}
        ok = True
        for path, old, new in edits:
            full = os.path.join(ROOT, path)
            text = originals.get(path) or open(full, encoding="utf-8").read()
            originals.setdefault(path, text)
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
            cmd = ["nice", "-n", "15", "./gradlew", "--offline", "-q", "--max-workers=2", ":app:testDebugUnitTest"]
            for f in FILTERS + extra:
                cmd += ["--tests", f]
            r = run(cmd, timeout=900)
            fails = failed_tests()
            if r.returncode != 0 and not fails:
                tail = (r.stdout + r.stderr).strip().splitlines()[-6:]
                print(f"{name}: rc={r.returncode} NO TEST RAN (compile?) " + " | ".join(tail), flush=True)
            else:
                verdict = "KILLED" if fails else "SURVIVED"
                print(f"{name}: rc={r.returncode} {verdict} {sorted(set(fails))}", flush=True)
        finally:
            for path, text in originals.items():
                open(os.path.join(ROOT, path), "w", encoding="utf-8").write(text)
            for path in originals:
                d = run(["git", "diff", "--quiet", "--", path])
                if d.returncode != 0:
                    print(f"{name}: RESTORE FAILED for {path}", flush=True)
                    sys.exit(2)


if __name__ == "__main__":
    main()
