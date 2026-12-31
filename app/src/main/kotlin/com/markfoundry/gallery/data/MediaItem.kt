package com.markfoundry.gallery.data

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore

/**
 * Where an item's date came from. [SET]: the user set it in Photos ([DateOverrides]); the file has another or none.
 * [SET_ESTIMATE]: the user shifted it in Photos from a date that was only an estimate (the file name or the file's
 * times, with no EXIF date to start from): set, but still shown as an estimate (review 1225b, P2 5).
 */
enum class DateSource { TAKEN, FILENAME, MODIFIED, ADDED, UNKNOWN, SET, SET_ESTIMATE }

/** A date the user set in Photos, from a real date or as a shifted estimate: "Reset to original" applies. */
val DateSource.isSet: Boolean get() = this == DateSource.SET || this == DateSource.SET_ESTIMATE

/**
 * What a moved item is beside a library item's fields. No object id is kept here: it is looked up by the item's id where the item came from
 * (`MovedTiles.of`). [inTrashUntilSec]: while this phone still has the file in Trash, when Android deletes it for good (epoch seconds), else 0.
 * [formerMediaId]: the library id it had on this phone. [gridKey]: the tile's key, or null for the item's own id. [ownFile]: this phone's
 * Trash has a file under [formerMediaId] now with this photo's size and date, so that id is still this photo (after the system rebuilt its
 * media list an id can be another file's).
 */
data class CloudPart(
    val inTrashUntilSec: Long = 0,
    val formerMediaId: Long = 0,
    val lost: Boolean = false,
    val gridKey: Long? = null,
    val ownFile: Boolean = false,
)

data class MediaItem(
    val id: Long,
    val isVideo: Boolean,
    val mime: String,
    val name: String,
    /** Best known capture time in epoch ms, or 0 when nothing usable exists. */
    val takenMs: Long,
    val dateSource: DateSource,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val bucket: String,
    val relativePath: String,
    val favorite: Boolean,
    /** For items in the trash: when the system will delete them for good (epoch seconds), else 0. */
    val expiresSec: Long = 0,
    val addedSec: Long = 0,
    val modifiedSec: Long = 0,
    /**
     * MediaStore left the row untyped (MEDIA_TYPE_NONE, docs/FORMATS.md): it is not in the Images or Video
     * collection, so it is reached through the Files table.
     */
    val untyped: Boolean = false,
    /**
     * A file another app handed over ("Open with", a share): its own Uri, used as is. Such an item is never in the
     * library; its [id] is negative so it can never match a MediaStore row.
     */
    val source: Uri? = null,
    /** Set when this phone moved the item to the cloud and has no live file for it: it is shown from the bucket (docs/CLOUD_GRID.md). */
    val cloud: CloudPart? = null,
) {
    /** The phone has no live file for it: never ask its [uri]. */
    val isCloudOnly: Boolean get() = cloud != null

    /**
     * The key of its tile in a grid: the [id], except for a moved item whose file is still in this phone's Trash, which keeps the library id it had,
     * so the tile stays the same tile when a photo is moved or put back. The list's maker sees to it that no two items share one (`MovedTiles`).
     */
    val gridKey: Long get() = cloud?.gridKey ?: id

    val uri: Uri
        get() = source ?: ContentUris.withAppendedId(
            when {
                untyped -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
                isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            },
            id,
        )
}

/**
 * The date a new file made from this item may carry (Copy to folder, a rotated copy, an edited save, Vault Move out):
 * a date the user set in Photos, or the camera's own (DATE_TAKEN or EXIF DateTimeOriginal). Never an estimate from the
 * file name or the file's times: a copy must not turn a guess into a capture date (review 1225b, P2 4). 0 when there
 * is none. Making the copy does not change the original.
 */
val MediaItem.fileDateMs: Long get() = if (dateSource == DateSource.TAKEN || dateSource == DateSource.SET) takenMs else 0L

/** The camera's own capture time (DATE_TAKEN or EXIF), 0 when the date shown is set in Photos or only estimated. */
val MediaItem.cameraDateMs: Long get() = if (dateSource == DateSource.TAKEN) takenMs else 0L
