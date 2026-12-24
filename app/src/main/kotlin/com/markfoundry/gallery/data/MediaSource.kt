package com.markfoundry.gallery.data

import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as C

/** Reads every photo and video the app is allowed to see, newest first. Trashed items are excluded unless [trashed]. */
object MediaSource {
    private val projection = arrayOf(
        C._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, C.MIME_TYPE, C.DISPLAY_NAME,
        C.DATE_TAKEN, C.DATE_ADDED, C.DATE_MODIFIED, C.SIZE, C.WIDTH, C.HEIGHT, C.DURATION,
        C.BUCKET_DISPLAY_NAME, C.RELATIVE_PATH, C.IS_FAVORITE, C.DATE_EXPIRES,
    )

    fun load(context: Context, trashed: Boolean = false): List<MediaItem> {
        val args = Bundle().apply {
            putString(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)",
            )
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
                ),
            )
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
        }
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val out = ArrayList<MediaItem>()
        val name = if (trashed) "MediaSource.trashed" else "MediaSource.live"
        // The query section ends when the first window of rows is filled; the rest of the read is the loop below.
        traced("$name.query") { context.contentResolver.query(uri, projection, args, null)?.also { it.count } }?.use { c ->
            val iId = c.getColumnIndexOrThrow(C._ID)
            val iType = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val iMime = c.getColumnIndexOrThrow(C.MIME_TYPE)
            val iName = c.getColumnIndexOrThrow(C.DISPLAY_NAME)
            val iTaken = c.getColumnIndexOrThrow(C.DATE_TAKEN)
            val iAdded = c.getColumnIndexOrThrow(C.DATE_ADDED)
            val iMod = c.getColumnIndexOrThrow(C.DATE_MODIFIED)
            val iSize = c.getColumnIndexOrThrow(C.SIZE)
            val iW = c.getColumnIndexOrThrow(C.WIDTH)
            val iH = c.getColumnIndexOrThrow(C.HEIGHT)
            val iDur = c.getColumnIndexOrThrow(C.DURATION)
            val iBucket = c.getColumnIndexOrThrow(C.BUCKET_DISPLAY_NAME)
            val iPath = c.getColumnIndexOrThrow(C.RELATIVE_PATH)
            val iFav = c.getColumnIndexOrThrow(C.IS_FAVORITE)
            val iExp = c.getColumnIndexOrThrow(C.DATE_EXPIRES)
            while (c.moveToNext()) {
                val name = c.getString(iName).orEmpty()
                val date = DateResolver.resolve(c.getLong(iTaken), name, c.getLong(iMod), c.getLong(iAdded))
                out += MediaItem(
                    id = c.getLong(iId),
                    isVideo = c.getInt(iType) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
                    mime = c.getString(iMime).orEmpty(),
                    name = name,
                    takenMs = date.millis,
                    dateSource = date.source,
                    sizeBytes = c.getLong(iSize),
                    width = c.getInt(iW),
                    height = c.getInt(iH),
                    durationMs = c.getLong(iDur),
                    bucket = c.getString(iBucket).orEmpty(),
                    relativePath = c.getString(iPath).orEmpty(),
                    favorite = c.getInt(iFav) == 1,
                    expiresSec = c.getLong(iExp),
                    addedSec = c.getLong(iAdded),
                    modifiedSec = c.getLong(iMod),
                )
            }
        }
        // Newest first; id breaks ties so the order is stable between reloads.
        traced("$name.sort") { out.sortWith(compareByDescending<MediaItem> { it.takenMs }.thenByDescending { it.id }) }
        return out
    }
}
