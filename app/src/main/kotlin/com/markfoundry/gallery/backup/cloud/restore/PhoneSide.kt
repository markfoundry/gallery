package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.domain.BackupSource
import java.io.IOException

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
 * The phone's side of a restore (design section 2): what is in the library, and the reads that tell whether an entry of the bucket is on
 * the phone already ([LocalMatch]). Every query answers for the library as it is now; one that gets no answer throws [IOException], which
 * is never taken for "not there".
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
}
