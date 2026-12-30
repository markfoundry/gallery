package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.Fingerprint
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/**
 * One library row as a restore sees it (MediaStore on the phone, a fake in tests): [modifiedMs] is DATE_MODIFIED in milliseconds,
 * [generation] GENERATION_MODIFIED (it moves on every write), [trashed] the row is in the phone's Trash. [video] and [untyped] say which
 * collection it is in (Video, or the Files table). Names and folders are for ordering candidates and for words only, never proof.
 */
data class PhoneRow(
    val mediaId: Long,
    val relativePath: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val generation: Long,
    val takenMs: Long,
    val trashed: Boolean,
    val video: Boolean = false,
    val untyped: Boolean = false,
)

/** How a file's bytes are read for a comparison: as the original (location included), or as the view an app without location access gets. */
enum class View { ORIGINAL, REDACTED }

/** Photo-location access was taken back while a restore read the phone: nothing is compared on a redacted read instead. */
class NoLocationAccess(cause: Throwable? = null) : IOException("location access is off", cause)

/**
 * The phone's side of a restore (design section 2): what is in the library, the reads that tell whether an entry of the bucket is on the
 * phone already ([LocalMatch]), and the hidden pending rows a restore writes into ([RestoreEngine]). Every query answers for the library as it
 * is now; one that gets no answer throws [IOException], which is never taken for "not there".
 */
interface PhoneSide {
    /** Every item is visible to the app (not Android 14's partial photo access): only then can "not on this phone" be told. */
    fun seesEverything(): Boolean

    /** ACCESS_MEDIA_LOCATION is granted, so [hash] with [View.ORIGINAL] reads a photo as the camera saved it. */
    fun readsOriginals(): Boolean

    /**
     * Every library item a backup could take, keyed exactly as a backup keys it: `BackupSelection.sources` over every folder (Trash,
     * handed-over files and negative ids left out, and the `key#id` rule for two files that share a folder and a name).
     */
    fun library(): List<BackupSource>

    /** Every row of exactly [sizeBytes] bytes, in Trash or not (pending rows are not rows yet). */
    fun sameSize(sizeBytes: Long): List<PhoneRow>

    /** The row of [row]'s item now, null when it has none any more. */
    fun row(row: PhoneRow): PhoneRow?

    /**
     * The size and SHA-256 of [row]'s bytes as [view]. [View.ORIGINAL] asks for the original (`MediaStore.setRequireOriginal`) and throws
     * [NoLocationAccess] when that is refused; [View.REDACTED] reads the view MediaStore gives an app without location access. Any other
     * [IOException] or [SecurityException]: it could not be read.
     */
    fun hash(row: PhoneRow, view: View): Fingerprint

    // ---------------------------------------------------------------------------------------------- writing (RestoreEngine)

    /** Free bytes where restored files go now. */
    fun freeBytes(): Long

    /**
     * A new **hidden** pending row (`IS_PENDING = 1`) for [entry]: the folders tried in order `d`, `Pictures/Restored/<d>`, `Pictures/Restored/`
     * (the collection by mime type), the name `n` (the phone picks " (1)" on a clash, never an overwrite), `DATE_TAKEN = t` when above 0. Its Uri,
     * which the restore saves before a byte is written (never logged). [PhoneFull] when there is no room; any other [IOException]: not made.
     */
    fun create(entry: CloudEntry): String

    /** What the row of [uri] is now: gone (removed, expired), still pending (and how long its file is), or published. */
    fun look(uri: String): RowState

    /** The pending row of [uri], open to read and write; null when it is gone or no longer pending. */
    fun open(uri: String): PendingFile?

    /**
     * The file of the hidden row [uri] (this app's own, still hidden) gets the time [timeMs], through the file layer, just before its publish: the
     * publish scan then reads the photo's own date (an EXIF date with no time zone is placed by the file's time) and DATE_MODIFIED is it, where
     * a date given to the hidden row is lost at the publish. False when the phone refused it or the time did not take, or the row is not such a
     * row; the restore then publishes the file all the same. Never throws.
     */
    fun keepDate(uri: String, timeMs: Long): Boolean

    /**
     * `IS_PENDING = 0`, which must change exactly one row, then the row read back (step 6). Throws [IOException] when it did not change one
     * (the caller asks [look] to tell).
     */
    fun publish(uri: String): PublishedRow

    /** Removes the row of [uri] (a hidden one of the restore's own); a row that is gone already is fine. */
    fun delete(uri: String)

    /**
     * At the start of a run: hidden rows the restore made and never saved (a kill between [create] and the save of its Uri) are removed, so
     * the name they hold is free again. Only a row that is provably such an orphan goes: this app's own, still hidden, named by no Uri in
     * [tracked], made before this process began, empty, and in a folder with a name that one of [waiting] (entries not started yet) would
     * get. Anything else stays (Android removes a forgotten hidden row after about a week). The default removes nothing.
     */
    fun sweepUntracked(tracked: Set<String>, waiting: List<CloudEntry>) {}
}

/** The phone has no room for what is being written: the restore stops as "no room" (the item is not failed, and goes on after Continue). */
class PhoneFull(cause: Throwable? = null) : IOException("no room on the phone", cause)

/**
 * A published row as read back (design 3.5, step 6). [modifiedMs] is DATE_MODIFIED read after the publish (seconds times 1000); [key] is the
 * one a backup gives this file (`BackupSelection.sources`: relative path and name, `#<id>` when another library file has both).
 */
data class PublishedRow(val mediaId: Long, val relativePath: String, val name: String, val sizeBytes: Long, val modifiedMs: Long, val key: String)

/** What a saved Uri is now. */
sealed interface RowState {
    data object Gone : RowState

    /** Still hidden; its file holds [length] bytes. */
    data class Pending(val length: Long) : RowState

    data class Published(val row: PublishedRow) : RowState
}

/** A hidden pending row's file, open (`rw`). A failure to write is an [IOException] ([PhoneFull] for a full disk). */
interface PendingFile : Closeable {
    fun length(): Long

    /** Cuts the file to [length] bytes (what a kill left past the synced part goes). */
    fun cut(length: Long)

    /** The file's bytes from its start (a kept part is hashed again from what the phone holds). */
    fun read(): InputStream

    fun write(position: Long, bytes: ByteArray, offset: Int, length: Int)

    /** Makes what was written durable (fsync). */
    fun sync()
}
