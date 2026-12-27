package com.markfoundry.gallery.freeup

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * [LocalPort] on the phone: MediaStore rows and the original bytes. Unlike the backup's reader it never falls back to the redacted
 * file: without ACCESS_MEDIA_LOCATION every open throws [LocationAccessLost], and every open asks for the original
 * (`MediaStore.setRequireOriginal`). A row is read with Trash included, so "in Trash" and "gone" are told apart; a query with no
 * answer is an [IOException], never "gone".
 */
class LocalOriginals(context: Context) : LocalPort {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    override val canReadOriginals: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun uriOf(ref: LocalRef): Uri = ContentUris.withAppendedId(
        when {
            ref.untyped -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            ref.video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        },
        ref.id,
    )

    override fun row(ref: LocalRef): LocalRow? {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        val cursor = try {
            resolver.query(uriOf(ref), COLUMNS, args, null)
        } catch (e: RuntimeException) {
            throw IOException("the row could not be read", e)
        } ?: throw IOException("MediaStore gave no answer")
        return cursor.use { c ->
            if (!c.moveToFirst()) return null
            val size = if (c.isNull(0)) -1L else c.getLong(0)
            if (size < 0) throw IOException("MediaStore gave no size")
            LocalRow(
                id = ref.id,
                sizeBytes = size,
                modifiedSec = if (c.isNull(1)) 0L else c.getLong(1),
                generation = if (c.isNull(2)) -1L else c.getLong(2),
                trashed = !c.isNull(3) && c.getInt(3) == 1,
                expiresSec = if (c.isNull(4)) 0L else c.getLong(4),
                volume = if (c.isNull(5)) "" else c.getString(5),
            )
        }
    }

    override fun openOriginal(ref: LocalRef, trashed: Boolean): InputStream {
        if (!canReadOriginals) throw LocationAccessLost()
        val uri = MediaStore.setRequireOriginal(uriOf(ref))
        return try {
            resolver.openInputStream(uri) ?: throw FileNotFoundException("no stream")
        } catch (e: UnsupportedOperationException) {
            // MediaProvider's answer to a request for the original without the permission.
            throw LocationAccessLost(e)
        } catch (e: SecurityException) {
            if (!canReadOriginals) throw LocationAccessLost(e)
            throw IOException("refused", e)
        }
    }

    private companion object {
        val COLUMNS = arrayOf(
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.VOLUME_NAME,
        )
    }
}
