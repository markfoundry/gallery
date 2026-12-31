package com.markfoundry.gallery.freeup

import com.markfoundry.sealedbucket.backup.TargetUnavailable

/** [done] of [total] items looked at, [bytesDone] of [bytesTotal]. */
data class CheckProgress(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long)

/**
 * What a check is told while it runs. [stop]: the user or the system stopped it. [hold]: a reason to end at the next item (a backup
 * started, a Vault import opened, the destination changed), or null. [between]: the pacer, asked after each item; false pauses the
 * check (it goes on in the next run). [progress] after each item.
 */
class CheckControl(
    val stop: () -> Boolean = { false },
    val hold: () -> CheckEnd? = { null },
    val between: () -> Boolean = { true },
    val progress: (CheckProgress) -> Unit = {},
)

/** How a check ended: [verified] and [noMatch] are the items it settled this time, of [total] it had to look at. [busy]: another job ran. */
data class CheckResult(val end: CheckEnd, val verified: Int = 0, val noMatch: Int = 0, val looked: Int = 0, val total: Int = 0, val busy: Boolean = false)

/**
 * The check (design 1.4): each candidate's original bytes read whole and bracketed ([BracketedRead]), then its copy listed afresh
 * and read whole ([CopyReader.read]), then the photo's row looked at once more. Only equal bytes and lengths, with the photo
 * unchanged in between, make it [FreeUpState.VERIFIED], bound to the destination and the time. Anything else is
 * [FreeUpState.NO_MATCH] with its reason, and the photo stays. [FreeUpState.CHECKING] is written before each item, so a kill leaves
 * it for recovery to make a candidate again.
 *
 * A drive that goes away, location access taken back, a hold or a stop end the check; the item it was on goes back to being a
 * candidate. A write to the store that fails ends it as [CheckEnd.NO_ROOM].
 */
class FreeUpChecker(
    private val store: FreeUpStore,
    private val local: LocalPort,
    private val copies: CopyReader,
    private val running: FreeUpRunning,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The states a check never writes over: the item is in a step of its own. */
    private val busy = setOf(FreeUpState.MOVING, FreeUpState.IN_TRASH, FreeUpState.EMPTYING, FreeUpState.FREED, FreeUpState.RESTORED)

    private class End(val end: CheckEnd) : Exception(null, null, false, false)

    fun check(candidates: List<FreeUpCandidate>, control: CheckControl): CheckResult {
        if (!running.tryEnter()) return CheckResult(CheckEnd.STOPPED, busy = true)
        try {
            return run(candidates, control)
        } finally {
            running.exit()
        }
    }

    private fun run(candidates: List<FreeUpCandidate>, control: CheckControl): CheckResult {
        if (!local.canReadOriginals) return CheckResult(CheckEnd.LOCATION_ACCESS_LOST)
        try {
            copies.prepare()
        } catch (e: TargetUnavailable) {
            return CheckResult(CheckEnd.DESTINATION_GONE)
        }
        val dest = copies.destination
        val todo = candidates.filter { c ->
            val r = store.get(dest.target, c.item.id)
            when {
                c.record.destPath.isBlank() -> false
                r == null -> true
                r.state in busy -> false
                // Checked already, and the photo is as it was then: nothing to read again.
                FreeUpRules.isValid(r, dest, now()) && r.sizeBytes == c.item.sizeBytes && r.modifiedMs == c.item.modifiedSec * 1000 -> false
                else -> true
            }
        }
        val bytesTotal = todo.sumOf { it.item.sizeBytes }
        var bytesDone = 0L
        var verified = 0
        var noMatch = 0
        var looked = 0
        val stopNow = { control.stop() || control.hold() != null }
        fun result(end: CheckEnd) = CheckResult(end, verified, noMatch, looked, todo.size)
        control.progress(CheckProgress(0, todo.size, 0, bytesTotal))
        for (c in todo) {
            control.hold()?.let { return result(it) }
            if (control.stop()) return result(CheckEnd.STOPPED)
            val checking = recordOf(c, dest)
            try {
                store.put(checking)
            } catch (e: FreeUpStoreFull) {
                return result(CheckEnd.NO_ROOM)
            }
            val settled = try {
                one(c, checking, dest, stopNow)
            } catch (e: End) {
                // The item goes back to being a candidate: nothing is known about it.
                runCatching { store.remove(listOf(checking.storeKey)) }
                val end = if (e.end == CheckEnd.STOPPED) control.hold() ?: CheckEnd.STOPPED else e.end
                return result(end)
            }
            try {
                if (settled == null) store.remove(listOf(checking.storeKey)) else store.put(settled)
            } catch (e: FreeUpStoreFull) {
                return result(CheckEnd.NO_ROOM)
            }
            when (settled?.state) {
                FreeUpState.VERIFIED -> verified++
                FreeUpState.NO_MATCH -> noMatch++
                else -> Unit
            }
            looked++
            bytesDone += c.item.sizeBytes
            control.progress(CheckProgress(looked, todo.size, bytesDone, bytesTotal))
            if (looked < todo.size && !control.between()) return result(control.hold() ?: if (control.stop()) CheckEnd.STOPPED else CheckEnd.PAUSED)
        }
        return result(CheckEnd.DONE)
    }

    private fun recordOf(c: FreeUpCandidate, dest: FreeUpDestination) = FreeUpRecord(
        target = dest.target, stamp = dest.stamp, mediaId = c.item.id, key = c.source.key, name = c.item.name, folder = c.item.relativePath,
        mime = c.item.mime, video = c.item.isVideo, untyped = c.item.untyped, sizeBytes = c.item.sizeBytes,
        modifiedMs = c.item.modifiedSec * 1000, generation = 0, sha256 = "", destPath = c.record.destPath, favorite = c.item.favorite,
        takenMs = c.item.takenMs, group = c.group, state = FreeUpState.CHECKING, groupSize = c.groupSize, destName = dest.name,
    )

    private fun noMatch(r: FreeUpRecord, why: FreeUpWhy) = r.copy(state = FreeUpState.NO_MATCH, why = why, sha256 = "", verifiedAt = 0, copyTag = "")

    /** The settled record of one item, null when it left the library meanwhile; throws [End] to end the check. */
    private fun one(c: FreeUpCandidate, checking: FreeUpRecord, dest: FreeUpDestination, stop: () -> Boolean): FreeUpRecord? {
        val read = try {
            BracketedRead.read(local, checking.ref, trashed = false)
        } catch (e: LocationAccessLost) {
            throw End(CheckEnd.LOCATION_ACCESS_LOST)
        }
        val (row, print) = when (read) {
            is LocalRead.Read -> read.row to read.print
            LocalRead.Gone -> return null
            LocalRead.Changing -> return noMatch(checking, FreeUpWhy.PHOTO_CHANGED)
            LocalRead.NotRead -> return noMatch(checking, FreeUpWhy.PHOTO_NOT_READ)
        }
        val seen = checking.copy(sizeBytes = row.sizeBytes, modifiedMs = row.modifiedSec * 1000, generation = row.generation, volume = row.volume)
        // A bucket has no volume on this phone: the volume rules are a drive's.
        if (!dest.isBucket && FreeUpRules.sameVolume(row.volume, dest.volumeId)) return noMatch(seen, FreeUpWhy.SAME_VOLUME)
        // The ledger row describes the photo as it is now, or the copy is of something else.
        if (row.sizeBytes != c.record.sizeBytes || row.modifiedSec * 1000 != c.record.modifiedMs) return noMatch(seen, FreeUpWhy.NOT_BACKED_UP_AS_NOW)
        val copy = try {
            copies.read(c.record.destPath, print.size, stop)
        } catch (e: TargetUnavailable) {
            throw End(CheckEnd.DESTINATION_GONE)
        }
        val (copied, listedName, tag) = when (copy) {
            is CopyRead.Read -> Triple(copy.print, copy.name, copy.tag)
            CopyRead.Missing -> return noMatch(seen, FreeUpWhy.COPY_MISSING)
            is CopyRead.OtherSize -> return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)
            CopyRead.NotChecked -> return noMatch(seen, FreeUpWhy.COPY_NOT_CHECKED)
            CopyRead.NoChecksum -> return noMatch(seen, FreeUpWhy.NO_CHECKSUM)
            CopyRead.Stopped -> throw End(CheckEnd.STOPPED)
        }
        if (copied.size != print.size || copied.sha256 != print.sha256) return noMatch(seen, FreeUpWhy.COPY_DIFFERENT)
        // The two reads belong together only if the photo did not change while the copy was read.
        val after = try {
            local.row(checking.ref)
        } catch (e: java.io.IOException) {
            return noMatch(seen, FreeUpWhy.PHOTO_NOT_READ)
        }
        if (after != row) return noMatch(seen, FreeUpWhy.PHOTO_CHANGED)
        val folder = c.record.destPath.substringBeforeLast('/', "")
        val copyPath = if (folder.isEmpty()) listedName else "$folder/$listedName"
        return seen.copy(state = FreeUpState.VERIFIED, why = null, sha256 = print.sha256, destPath = copyPath, verifiedAt = now(), copyTag = tag)
    }
}
