package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint

/**
 * What [AfterMoveLook.run] did: [gone] filed under their move's "gone" batch, [there] marked looked at, [pending] still not looked at.
 * [elsewhere] ([AfterMoveLook.again] only): not looked at because their bucket, or its key, is not the one the backup goes to now.
 */
data class AfterLookCount(val gone: Int = 0, val there: Int = 0, val pending: Int = 0, val elsewhere: Int = 0)

/**
 * The look after a move (docs/CLOUD_DELETE.md 12.1, guard 6), never silent: every photo of a bucket in Trash whose copy has not been
 * looked at since it got there ([FreeUpRecord.lookedAfter] false): a batch's own, a late Allow's, one a kill left. Each `HEAD` that proves
 * the copy gone or changed files the photo under its own move's "gone" batch ([FreeUpMover.goneBatchOf]), so "Put them back" takes
 * exactly those; one whose copy is there is marked looked at. One that cannot be looked at now stays as it is, counted as pending: the
 * screens say so and do not invite a delete, and the next session (a move, a check) looks again. It reads only.
 */
object AfterMoveLook {
    /** Of [records], a bucket's photos in Trash with no look since: what the next look takes, and what the screens count as not looked at. */
    fun pending(records: Collection<FreeUpRecord>): List<FreeUpRecord> =
        records.filter { it.state == FreeUpState.IN_TRASH && it.ofBucket && !it.lookedAfter && !FreeUpMover.isGoneBatch(it.batch) }

    /** The move a batch id is of: "m123" of "m123/4" and "m123/gone" ([moveId] when the record has none). */
    fun moveOf(batch: String, moveId: String = ""): String = batch.substringBefore('/').ifEmpty { moveId }

    /**
     * Looks at [store]'s pending photos of [reader]'s bucket (only those of its stamp: another key's copies are not this session's to speak
     * for) and writes what it found. [moveId]: the move that runs it, for a record with no batch. Throws [FreeUpStoreFull] when the
     * list cannot be written (nothing is then marked: the look is made again next time).
     */
    fun run(store: FreeUpStore, reader: CopyReader, moveId: String = ""): AfterLookCount {
        val dest = reader.destination
        if (!dest.isBucket) return AfterLookCount()
        val all = pending(store.of(dest.target))
        val mine = all.filter { it.stamp == dest.stamp }
        if (mine.isEmpty()) return AfterLookCount(pending = all.size)
        val looks = (reader as? HashedLook)?.lookHashedAfter(mine.associate { it.destPath to Fingerprint(it.sizeBytes, it.sha256) }).orEmpty()
        val gone = mine.filter { looks[it.destPath] == CopyLook.MISSING || looks[it.destPath] == CopyLook.OTHER_SIZE }
        val there = mine.filter { looks[it.destPath] == CopyLook.THERE }
        store.put(gone.map { it.copy(batch = FreeUpMover.goneBatchOf(moveOf(it.batch, moveId)), lookedAfter = true) } + there.map { it.copy(lookedAfter = true) })
        return AfterLookCount(gone = gone.size, there = there.size, pending = all.size - gone.size - there.size)
    }

    /**
     * "Look again" ([FreeUpEngine.lookAfterMoves]): every pending photo, whatever bucket it was moved against. Those of [dest] (its bucket
     * and key) are looked at by [look], over a session opened for their paths that runs [run] (null when none could be opened now: then
     * nothing is said of them); the others cannot be looked at from here and are counted as [AfterLookCount.elsewhere].
     */
    suspend fun again(store: FreeUpStore, dest: FreeUpDestination?, look: suspend (Set<String>) -> AfterLookCount?): AfterLookCount? {
        val all = pending(store.all())
        val here = all.filter { dest != null && dest.isBucket && it.target == dest.target && it.stamp == dest.stamp }
        val elsewhere = all.size - here.size
        if (here.isEmpty()) return AfterLookCount(elsewhere = elsewhere)
        val found = look(here.map { it.destPath }.toSet()) ?: return null
        return AfterLookCount(gone = found.gone, there = found.there, pending = here.size - found.gone - found.there, elsewhere = elsewhere)
    }
}
