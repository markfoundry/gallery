package com.markfoundry.gallery.data

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore

enum class DateSource { TAKEN, FILENAME, MODIFIED, ADDED, UNKNOWN }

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
) {
    val uri: Uri
        get() = ContentUris.withAppendedId(
            if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            id,
        )
}
