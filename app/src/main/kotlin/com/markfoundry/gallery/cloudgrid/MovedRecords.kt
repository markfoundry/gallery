package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.freeup.FreeUpDestination
import com.markfoundry.gallery.freeup.FreeUpMover
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpState
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.sealedbucket.domain.BackupRecord

/**
 * What the grid reads of the moved photos in one go: the records that are tiles, and the files the ledger says a restore made of them.
 * [read] is false when the records could not be read (or were not yet): no tile then says nothing about what was moved.
 */
data class MovedRead(
    val items: List<MovedItem> = emptyList(),
    val copies: Map<String, List<PhoneCopy>> = emptyMap(),
    val read: Boolean = true,
    /** Photos this phone moved to a bucket that cannot be read now (its key is not on the phone, the consent is off): said in one line, never as "none moved". */
    val unshown: Int = 0,
) {
    companion object {
        val NONE = MovedRead()

        /** Not read yet, or the read failed. */
        val UNREAD = MovedRead(read = false)
    }
}

/** The free-up store's records as the grid's moved items (docs/MOVE_TO_CLOUD.md 2.1). Pure. */
object MovedRecords {
    const val OBJECTS = "o/"

    /**
     * A record that can be a tile: a bucket's, in Trash by our move or gone from it. Every other state is a photo on the phone, or never
     * ours. A photo that changed and was then put in Trash ([FreeUpWhy.CHANGED_THEN_TRASHED], a `LEFT` record) is never one, whatever its
     * state says: the bucket holds the version from before the change, not the photo that is in Trash.
     */
    fun isMoved(r: FreeUpRecord): Boolean =
        r.ofBucket && (r.state == FreeUpState.IN_TRASH || r.state == FreeUpState.FREED) && r.why != FreeUpWhy.CHANGED_THEN_TRASHED

    /**
     * The records that are tiles: of the bucket and recovery code the backup uses **now** ([now]: its target and stamp; a record of another
     * cannot be opened by this phone, and the Freed up list keeps saying where it is), moved by this phone ([isMoved]). One whose days in
     * Trash ran out before [nowSec] counts as gone from the phone, whatever the record still says: Android deleted the file, and the record is
     * only settled at the next look.
     */
    fun of(records: List<FreeUpRecord>, now: FreeUpDestination?, nowSec: Long): List<MovedItem> {
        if (now == null || !now.isBucket) return emptyList()
        return records.mapNotNull { r ->
            if (!isMoved(r) || r.target != now.target || r.stamp != now.stamp) return@mapNotNull null
            if (!r.destPath.startsWith(OBJECTS)) return@mapNotNull null
            MovedItem(
                objectId = r.destPath.removePrefix(OBJECTS), mediaId = r.mediaId, name = r.name, folder = r.folder, mime = r.mime, isVideo = r.video,
                sizeBytes = r.sizeBytes, takenMs = r.takenMs,
                inTrashUntilSec = if (r.state == FreeUpState.IN_TRASH && r.expiresSec > nowSec) r.expiresSec else 0,
                movedAtMs = r.trashedAt,
                // The look after the move found the copy gone: the tile says so, and only Put back is left while Trash has the file.
                lost = FreeUpMover.isGoneBatch(r.batch),
            )
        }
    }

    /**
     * One read for the grid: [all] the store's records, the backup's bucket now ([place]; null when it is refused or the backup is not to
     * a bucket) and the ledger's files for what is shown ([copiesOf]). With no place the moved photos cannot be shown, and their number
     * is kept ([MovedRead.unshown]) so the grid can say so instead of looking as if nothing had been moved.
     */
    fun read(all: List<FreeUpRecord>, place: FreeUpDestination?, nowSec: Long, copiesOf: (FreeUpDestination, List<MovedItem>) -> Map<String, List<PhoneCopy>>): MovedRead {
        val ours = all.filter { isMoved(it) && it.destPath.startsWith(OBJECTS) }
        if (ours.isEmpty()) return MovedRead.NONE
        if (place == null || !place.isBucket) return MovedRead(unshown = ours.size)
        val moved = of(ours, place, nowSec)
        return if (moved.isEmpty()) MovedRead.NONE else MovedRead(moved, copiesOf(place, moved))
    }

    /** Of the ledger's rows ([rows], by key), the files filed under the objects of [moved]: what a restore of a moved photo wrote. */
    fun copies(moved: List<MovedItem>, rows: Map<String, BackupRecord>): Map<String, List<PhoneCopy>> {
        if (moved.isEmpty() || rows.isEmpty()) return emptyMap()
        val wanted = moved.mapTo(HashSet(moved.size * 2)) { OBJECTS + it.objectId }
        val out = HashMap<String, MutableList<PhoneCopy>>()
        for (row in rows.values) {
            if (row.destPath in wanted) out.getOrPut(row.destPath.removePrefix(OBJECTS)) { ArrayList(1) } += PhoneCopy(PhoneCopy.pathOf(row.key), row.sizeBytes)
        }
        return out
    }

    /**
     * The records a restore of the object at [destPath] of the destination [target] ends: each [isMoved] record of it becomes
     * [FreeUpState.RESTORED]. A record of another destination that names the same path is another bucket's photo and is left.
     */
    fun restored(records: List<FreeUpRecord>, target: String, destPath: String): List<FreeUpRecord> =
        if (!destPath.startsWith(OBJECTS)) emptyList()
        else records.filter { isMoved(it) && it.target == target && it.destPath == destPath }.map { it.copy(state = FreeUpState.RESTORED) }
}

/**
 * The files the ledger files under the moved objects, kept between reads of the records: the ledger is a whole table, and a move reads the
 * records twice a second. Read at the first question of a destination, when a photo was moved that the last read did not ask about, when
 * the rows are [OLD_MS] old, and after a restore wrote a row ([epoch] changed), at most once every [EVERY_MS]: a restore ends its own records as it goes ([RestoreLedger]), so the rows only matter for one a kill cut short, and that
 * one is found at the next start. Only the rows of the photos moved at that read are kept.
 */
class MovedCopies(private val rowsOf: (target: String) -> Map<String, BackupRecord>, private val nowMs: () -> Long = System::currentTimeMillis) {
    private var target: String? = null
    private var epoch = 0L
    private var atMs = 0L
    private var copies: Map<String, List<PhoneCopy>> = emptyMap()
    private var asked: Set<String> = emptySet()

    @Synchronized
    fun of(target: String, moved: List<MovedItem>, epoch: Long): Map<String, List<PhoneCopy>> {
        val now = nowMs()
        // A photo moved since the last read was never looked up: its object may be one another file of the phone shares.
        val unknown = moved.any { it.objectId !in asked }
        if (target != this.target || unknown || epoch != this.epoch && now - atMs >= EVERY_MS || now - atMs >= OLD_MS) {
            copies = MovedRecords.copies(moved, rowsOf(target))
            asked = moved.mapTo(HashSet(moved.size * 2)) { it.objectId }
            this.target = target
            this.epoch = epoch
            atMs = now
        }
        return copies
    }

    companion object {
        const val EVERY_MS = 30_000L

        /** Rows this old are read again at the next read of the records (a backup may have filed a file that came back by another way). */
        const val OLD_MS = 10L * 60 * 1000
    }
}
