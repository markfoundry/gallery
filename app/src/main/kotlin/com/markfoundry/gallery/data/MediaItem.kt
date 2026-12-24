package com.markfoundry.gallery.data

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore

/** Where an item's date came from. [SET]: the user set it in Photos ([DateOverrides]); the file has another or none. */
enum class DateSource { TAKEN, FILENAME, MODIFIED, ADDED, UNKNOWN, SET }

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
) {
    val uri: Uri
        get() = ContentUris.withAppendedId(
            if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            id,
        )
}
