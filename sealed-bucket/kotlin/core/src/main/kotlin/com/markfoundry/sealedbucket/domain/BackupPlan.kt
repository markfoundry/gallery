package com.markfoundry.sealedbucket.domain

/**
 * One file the ledger knows is at the destination: what it was on this phone ([sizeBytes], [modifiedMs]) when it was
 * copied, and where it went ([destPath], relative to the destination, for example `2026/12/IMG_1.jpg`).
 *
 * [sha256] and [copyTag] are kept only for a copy this phone's own upload made and the destination vouched for
 * ([com.markfoundry.sealedbucket.backup.StoredCopy]): the SHA-256 (lower-case hex) of the bytes that upload sealed and sent, and the
 * destination's tag of the object it stored. Null for a row written before they were kept, a drive's row, a file found already there
 * and a duplicate: such a row says nothing of the copy's bytes.
 */
data class BackupRecord(
    val key: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val destPath: String,
    val atMs: Long,
    val sha256: String? = null,
    val copyTag: String? = null,
)

/**
 * A file whose copy was deleted from the backup on purpose (spec/CLOUD_DELETE.md section 5.4): what it was on this phone ([sizeBytes],
 * [modifiedMs]), the object that held it ([destPath]) and the time of the tombstone that deleted it ([atMs]). Kept apart from
 * [BackupRecord], so nothing that reads the copied files can take it for a backed-up one, and no run uploads the file again while it is
 * as it was; [again] is the owner's "Back up again", which lets that one file past.
 */
data class BackupRemoved(val key: String, val sizeBytes: Long, val modifiedMs: Long, val destPath: String, val atMs: Long, val again: Boolean = false)

/**
 * A file a run could not copy and will not try again until it changes: the drive refuses it for its size ([TOO_BIG],
 * a file over 4 GiB on FAT32). Kept with the size and modified time it had, so an edited file is looked at again.
 */
data class BackupSkip(val key: String, val sizeBytes: Long, val modifiedMs: Long, val reason: String, val atMs: Long) {
    companion object {
        const val TOO_BIG = "too_big"
    }
}

/** How the last backup run ended: [complete] is false when it was stopped, or the drive went away part way. */
data class BackupRun(val finishedMs: Long, val copied: Int, val bytes: Long, val failed: Int, val complete: Boolean)

/** What a run still has to copy, from the ledger alone (no look at the destination). */
data class BackupPlan(
    val pending: List<BackupSource>,
    val done: Int,
    val skipped: Int = 0,
    val missing: Int = 0,
    /** Files left out because their copy was deleted from the backup on purpose and they are as they were then. */
    val removed: Int = 0,
) {
    val pendingBytes: Long get() = pending.sumOf { it.sizeBytes }
}

object BackupPlanner {
    /**
     * A source is done when the ledger has its key with the same size and modified time and [isOnDrive] still finds
     * the copy (a copy that was deleted, or cut short, is pending again); a file changed since is pending again too (it
     * is copied next to the old one, never over it). A file in [skipped] with the same size and time is left out: the
     * drive refused it and nothing about it changed. Pending files come newest first, so the photos taken last are
     * the first to be safe. A file in [removed] with the same size and time is left out and counted: its copy was deleted from the
     * backup on purpose, so it is not uploaded again until it changes (an edited file is a new one) or is marked to be backed up again.
     */
    fun plan(
        sources: List<BackupSource>,
        ledger: Map<String, BackupRecord>,
        skipped: Map<String, BackupSkip> = emptyMap(),
        isOnDrive: (BackupRecord) -> Boolean = { true },
        removed: Map<String, BackupRemoved> = emptyMap(),
    ): BackupPlan {
        var done = 0
        var left = 0
        var missing = 0
        var deleted = 0
        val pending = ArrayList<BackupSource>()
        for (s in sources) {
            val r = ledger[s.key]
            val skip = skipped[s.key]
            val gone = removed[s.key]
            when {
                // Asked first: a file deleted on purpose is never "missing" and never queued again as a loss.
                gone != null && gone.sizeBytes == s.sizeBytes && gone.modifiedMs == s.modifiedMs && !gone.again -> deleted++
                r != null && r.sizeBytes == s.sizeBytes && r.modifiedMs == s.modifiedMs ->
                    if (isOnDrive(r)) {
                        done++
                    } else {
                        missing++
                        pending += s
                    }
                skip != null && skip.sizeBytes == s.sizeBytes && skip.modifiedMs == s.modifiedMs -> left++
                else -> pending += s
            }
        }
        pending.sortByDescending { it.dateMs }
        return BackupPlan(pending, done, left, missing, deleted)
    }
}

/** The free-space check before a run starts. */
sealed interface BackupSpace {
    data object Ok : BackupSpace
    data class Refused(val needed: Long, val free: Long) : BackupSpace

    companion object {
        /** A drive keeps a little for itself (file tables, its own housekeeping): a run must leave this much free. */
        const val RESERVE_BYTES = 32L * 1024 * 1024

        /** [free] null: the drive does not say, and the run goes on (a full drive then stops it file by file). */
        fun check(needed: Long, free: Long?): BackupSpace = when {
            needed <= 0 || free == null -> Ok
            needed + RESERVE_BYTES > free -> Refused(needed, free)
            else -> Ok
        }
    }
}
