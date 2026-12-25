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
) {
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
