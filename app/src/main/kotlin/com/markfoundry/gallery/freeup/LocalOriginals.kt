package com.markfoundry.gallery.freeup

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Locale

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
        return cursor.use { c -> if (c.moveToFirst()) rowAt(c, ref.id, 0) else null }
    }

    /** The row at the cursor, its [COLUMNS] from index [at] on. A row with no size is not believed. */
    private fun rowAt(c: Cursor, id: Long, at: Int): LocalRow {
        val size = if (c.isNull(at)) -1L else c.getLong(at)
        if (size < 0) throw IOException("MediaStore gave no size")
        return LocalRow(
            id = id,
            sizeBytes = size,
            modifiedSec = if (c.isNull(at + 1)) 0L else c.getLong(at + 1),
            generation = if (c.isNull(at + 2)) -1L else c.getLong(at + 2),
            trashed = !c.isNull(at + 3) && c.getInt(at + 3) == 1,
            expiresSec = if (c.isNull(at + 4)) 0L else c.getLong(at + 4),
            volume = if (c.isNull(at + 5)) "" else c.getString(at + 5),
        )
    }

    /** One query per [CHUNK] ids, through the Files table (images, videos and untyped rows share its ids). */
    override fun rows(refs: List<LocalRef>): Map<Long, LocalRow?> {
        val out = HashMap<Long, LocalRow?>(refs.size * 2)
        for (chunk in refs.map { it.id }.distinct().chunked(CHUNK)) {
            val args = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }})")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, chunk.map { it.toString() }.toTypedArray())
            }
            val cursor = try {
                resolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(MediaStore.MediaColumns._ID) + COLUMNS, args, null)
            } catch (e: RuntimeException) {
                throw IOException("the rows could not be read", e)
            } ?: throw IOException("MediaStore gave no answer")
            // A row MediaStore gives with no size is not believed, and left out: that item stays as it is, the others are settled.
            val unreadable = HashSet<Long>()
            cursor.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    try {
                        out[id] = rowAt(c, id, 1)
                    } catch (e: IOException) {
                        unreadable += id
                    }
                }
            }
            for (id in chunk) if (id !in out && id !in unreadable) out[id] = null
        }
        return out
    }

    /** Full photo access, and [volume] (VOLUME_NAME) among the volumes MediaStore has mounted now. */
    override fun absenceIsGone(volume: String): Boolean {
        if (volume.isBlank() || MediaAccess.current(app) != Access.FULL) return false
        val mounted = try {
            MediaStore.getExternalVolumeNames(app)
        } catch (e: RuntimeException) {
            return false
        }
        return volume.lowercase(Locale.ROOT) in mounted.map { it.lowercase(Locale.ROOT) }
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
        /** Ids per query: well under SQLite's limit of bound arguments. */
        const val CHUNK = 500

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
