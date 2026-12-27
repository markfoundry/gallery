package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import java.io.IOException
import java.io.InputStream

/** How MediaStore is asked about one item: its id and the collection it is in (Images, Video, or the Files table when untyped). */
data class LocalRef(val id: Long, val video: Boolean, val untyped: Boolean)

/**
 * One library row as MediaStore says it right now: [modifiedSec] is DATE_MODIFIED, [generation] GENERATION_MODIFIED,
 * [expiresSec] DATE_EXPIRES (0 when not in Trash), [volume] VOLUME_NAME ("external_primary" or a card's "1234-abcd").
 */
data class LocalRow(
    val id: Long,
    val sizeBytes: Long,
    val modifiedSec: Long,
    val generation: Long,
    val trashed: Boolean,
    val expiresSec: Long,
    val volume: String,
)

/**
 * When a row that is not there means the photo is gone (design 3.3): only with full photo access (partial access hides what the user
 * did not pick) and the photo's [volume] among the volumes MediaStore has mounted now ([mounted]; null when it did not answer: a
 * card taken out hides its photos). Names compared without case; a blank volume (a record from before it was kept) never tells.
 */
object Absence {
    fun isGone(volume: String, fullAccess: Boolean, mounted: Collection<String>?): Boolean {
        if (volume.isBlank() || !fullAccess || mounted == null) return false
        return mounted.any { it.equals(volume, ignoreCase = true) }
    }
}

/** The photo-location permission was taken back while Free up space ran: the run ends, it never falls back to a redacted read. */
class LocationAccessLost(cause: Throwable? = null) : IOException("location access is off", cause)

/**
 * The phone's side of a check (design 1.3): MediaStore on the phone ([LocalOriginals]), a fake library in tests. It only reads.
 * Every read is of the original bytes (`MediaStore.setRequireOriginal`): a port that cannot promise that ([canReadOriginals] false)
 * stops Free up space before anything starts.
 */
interface LocalPort {
    /** ACCESS_MEDIA_LOCATION is granted now, so [openOriginal] hands out the file as it is, location included. */
    val canReadOriginals: Boolean

    /**
     * The row of [ref] now, in Trash or not; null when there is no such row. Throws [IOException] when MediaStore did not answer:
     * a failed read is never taken for "gone".
     */
    fun row(ref: LocalRef): LocalRow?

    /**
     * [row] for many items at once (recovery looks at thousands): an entry for each of [refs], null for one that has no row, and no
     * entry for one whose row cannot be believed (no size): that one is unknown, the others are answered. Throws [IOException] when
     * MediaStore did not answer, for any of them.
     */
    fun rows(refs: List<LocalRef>): Map<Long, LocalRow?> = refs.associate { it.id to row(it) }

    /**
     * The original bytes of [ref]; [trashed]: it is in Trash now. The phone's port opens both the same way (by id, as the original):
     * MediaStore opens an item in Trash by its id, measured on the emulator (docs/FREE_UP_SPACE.md section 10, unknown 2); a fake may
     * use it. Throws [LocationAccessLost] when the permission is gone, any other [IOException] or [SecurityException] when it cannot
     * be read.
     */
    fun openOriginal(ref: LocalRef, trashed: Boolean): InputStream

    /**
     * Whether a row that is not there means the item is gone: true only when this app sees every item (full photo access, not
     * Android 14's partial access) and the volume [volume] (VOLUME_NAME) is mounted now. Otherwise a missing row may be one the app
     * cannot see (access taken back, a card removed, MediaStore rebuilding), and nothing about the item changes. False by default.
     */
    fun absenceIsGone(volume: String): Boolean = false
}

/** What a bracketed read of a photo found ([BracketedRead.read]). */
sealed interface LocalRead {
    /** [print] is the whole file as read, and [row] the row values that were the same before and after it. */
    data class Read(val row: LocalRow, val print: Fingerprint) : LocalRead

    /** No row, or the row is not where it was expected (in Trash, or out of it). */
    data object Gone : LocalRead

    /** The row changed while the file was read, every time it was tried: something is writing it. */
    data object Changing : LocalRead

    /** MediaStore or the file did not answer. */
    data object NotRead : LocalRead
}
