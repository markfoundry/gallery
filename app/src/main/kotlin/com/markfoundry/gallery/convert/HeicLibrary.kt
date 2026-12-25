package com.markfoundry.gallery.convert

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import com.markfoundry.gallery.actions.LibraryCopies
import java.io.File
import java.io.FileOutputStream

/**
 * The converter's writes to MediaStore (plan g, step 3, and Undo): the HEIC goes in as a hidden row next to its JPG,
 * its id is handed to [onInserted] (the journal) before a byte is written, and it is shown only through
 * [LibraryCopies.published] (a publish that changes no row is a failure and the row is deleted). Rows the app made are
 * its own, so deleting them needs no dialog. Trashing the JPG directly works only with media management; the screen
 * asks the system otherwise (through `MediaActions`).
 */
class HeicLibrary(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    /** The HEIC as it is in the library after publishing. [version] is its DATE_MODIFIED in seconds (People's version). */
    data class Published(val id: Long, val file: FileId, val version: Long)

    fun uriOf(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    /** The volume of the JPG, so a photo on an SD card gets its HEIC on that card. */
    private fun volumeOf(id: Long): String = runCatching {
        resolver.query(uriOf(id), arrayOf(MediaStore.MediaColumns.VOLUME_NAME), null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: MediaStore.VOLUME_EXTERNAL_PRIMARY

    /**
     * Inserts [heic] as `<base>.heic` in [planned]'s folder, with the camera's DATE_TAKEN when known and its favourite
     * mark; null when Android refused (the row, if made, is deleted). [onInserted] gets the new id first.
     */
    fun publish(planned: Planned, heic: File, onInserted: (Long) -> Unit): Published? {
        val takenMs = planned.takenMs
        val name = planned.file.name.substringBeforeLast('.') + ".heic"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/heic")
            put(MediaStore.MediaColumns.RELATIVE_PATH, planned.file.path)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (takenMs > 0) put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
        }
        val uri = runCatching { resolver.insert(MediaStore.Images.Media.getContentUri(volumeOf(planned.sourceId)), values) }
            .onFailure { Log.w(TAG, "publish: insert refused for ${planned.sourceId}", it) }
            .getOrNull() ?: return null
        val id = ContentUris.parseId(uri)
        onInserted(id)
        val written = runCatching {
            resolver.openFileDescriptor(uri, "wt")?.use { pfd ->
                FileOutputStream(pfd.fileDescriptor).use { out ->
                    heic.inputStream().use { it.copyTo(out, BUFFER) }
                    out.flush()
                    out.fd.sync()
                }
            } != null
        }.getOrDefault(false)
        val shown = written && LibraryCopies.published {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
        val row = if (shown) read(uri) else null
        if (row == null || row.file.size != heic.length()) {
            Log.w(TAG, "publish: ${planned.sourceId} not published (written=$written shown=$shown size=${row?.file?.size} of ${heic.length()})")
            delete(id)
            return null
        }
        if (planned.favorite) {
            runCatching { resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_FAVORITE, 1) }, null, null) }
        }
        return row
    }

    private fun read(uri: Uri): Published? = runCatching {
        resolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED),
            null, null,
        )?.use { c ->
            if (!c.moveToFirst()) return@use null
            Published(c.getLong(0), FileId(c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getLong(3)), c.getLong(4))
        }
    }.getOrNull()

    /** The JPG as the library lists it now (not in Trash, not hidden), or null when it is gone. */
    fun current(id: Long): FileId? = runCatching {
        resolver.query(uriOf(id), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE), null, null)
            ?.use { c -> if (c.moveToFirst()) FileId(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getLong(2)) else null }
    }.getOrNull()

    /** People's version of a row (`ScanPlanner.version`: DATE_MODIFIED in seconds, else the size); 0 when unknown. */
    fun versionOf(id: Long): Long = runCatching {
        resolver.query(uriOf(id), arrayOf(MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE), null, null)
            ?.use { c -> if (c.moveToFirst()) c.getLong(0).takeIf { it > 0 } ?: c.getLong(1) else 0L }
    }.getOrNull() ?: 0L

    /** The published HEIC opens and has the frame's size (decoded at 1/8, so it is quick). */
    fun verify(id: Long, width: Int, height: Int): Boolean = runCatching {
        var size: android.util.Size? = null
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uriOf(id))) { d, info, _ ->
            size = info.size
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetSampleSize(VERIFY_SAMPLE)
        }.recycle()
        size?.width == width && size?.height == height
    }.getOrDefault(false)

    /** Removes a row the app made (pending or not). False when it could not (it is not ours any more). */
    fun delete(id: Long): Boolean {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        return runCatching { resolver.delete(uriOf(id), args) > 0 }
            .onFailure { Log.w(TAG, "delete: $id refused", it) }
            .getOrDefault(false) || !exists(id)
    }

    /** True while the row is there, trashed or pending included. */
    fun exists(id: Long): Boolean = state(id) != null

    /** IS_TRASHED of the row, or null when there is no such row. */
    fun state(id: Long): Boolean? {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        return runCatching {
            resolver.query(uriOf(id), arrayOf(MediaStore.MediaColumns.IS_TRASHED), args, null)?.use { c -> if (c.moveToFirst()) c.getInt(0) == 1 else null }
        }.getOrNull()
    }

    /** Ids among [ids] that MediaStore says are in Trash now. */
    fun trashedNow(ids: Collection<Long>): Set<Long> = ids.filterTo(HashSet()) { state(it) == true }

    /** With media management: moves the JPGs to Trash directly. Returns those MediaStore then reports as trashed. */
    fun trashDirect(ids: Collection<Long>): Set<Long> {
        for (id in ids) {
            runCatching { resolver.update(uriOf(id), ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null) }
                .onFailure { Log.w(TAG, "trashDirect: $id refused", it) }
        }
        return trashedNow(ids)
    }

    /** With media management: back from Trash directly (Undo). Returns those no longer trashed. */
    fun restoreDirect(ids: Collection<Long>): Set<Long> {
        for (id in ids) {
            runCatching { resolver.update(uriOf(id), ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 0) }, null, null) }
                .onFailure { Log.w(TAG, "restoreDirect: $id refused", it) }
        }
        return ids.filterTo(HashSet()) { state(it) == false }
    }

    /** Free bytes on the volume photos are written to (cache-clearable space counted). */
    fun freeBytes(): Long = runCatching {
        val sm = app.getSystemService(android.os.storage.StorageManager::class.java)
        sm.getAllocatableBytes(sm.getUuidForPath(android.os.Environment.getExternalStorageDirectory()))
    }.getOrElse { android.os.Environment.getExternalStorageDirectory().usableSpace }

    companion object {
        private const val TAG = "HeicLibrary"
        private const val BUFFER = 256 * 1024
        private const val VERIFY_SAMPLE = 8
    }
}
