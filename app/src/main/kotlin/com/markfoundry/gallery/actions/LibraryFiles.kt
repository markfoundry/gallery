package com.markfoundry.gallery.actions

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer

/** [ByteSource] over a file the system opened for us (positioned reads; nothing is copied). */
internal class PfdSource(private val pfd: ParcelFileDescriptor) : OpenSource {
    private val input = FileInputStream(pfd.fileDescriptor)
    private val channel = input.channel
    override val size: Long = pfd.statSize.takeIf { it >= 0 } ?: channel.size()

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= size || length <= 0) return ByteArray(0)
        val buf = ByteBuffer.allocate(minOf(length.toLong(), size - offset).toInt())
        while (buf.hasRemaining()) {
            if (channel.read(buf, offset + buf.position()) <= 0) break
        }
        return buf.array().copyOf(buf.position())
    }

    override fun close() {
        input.close()
        pfd.close()
    }
}

/**
 * The photos table takes only DCIM/ and Pictures/ (videos also Movies/); a copy under Download/ or Documents/ goes
 * in through the Files table, which takes any type there. Move does not offer these folders (see MediaActions.moveTo).
 */
internal object MediaFolders {
    private val ANY_TYPE = setOf("download", "documents")

    fun anyType(folder: String): Boolean = folder.trim('/').substringBefore('/').lowercase() in ANY_TYPE

    /** [folder] can take a moved ([move]) or copied item: never the top of storage, and a move never Download/ or Documents/. */
    fun takes(folder: String, move: Boolean): Boolean = folder.trim('/').isNotEmpty() && !(move && anyType(folder)) // albums3
}

/** A copy made in the library: its [uri] and the folder it really landed in ([path], MediaStore's RELATIVE_PATH; null when it could not be read). */
internal class LandedCopy(val uri: Uri, val path: String?)

/** New items in the library, written hidden (IS_PENDING) and shown only once complete. */
internal object LibraryCopies {
    /**
     * Inserts [from] as a new item named [name] in the first of [folders] the system accepts (it refuses folders
     * that do not suit the media type), with [takenMs] as its DATE_TAKEN when above 0: pass only a date the user set
     * or the camera recorded (`MediaItem.fileDateMs`). On any failure the half-made row is removed. Null when it could
     * not; never throws.
     */
    fun insert(context: Context, collection: Uri, name: String, mime: String, folders: List<String>, takenMs: Long, from: File, durable: Boolean = false): Uri? =
        insertAt(context, collection, name, mime, folders, takenMs, from, durable)?.uri

    /**
     * [insert] that also says which folder the copy landed in: the system may have taken another than the first asked for. With [durable] the
     * bytes are written through to storage (fsync) and counted against the file's length before the row is shown: for a copy that stands in
     * for a backup about to be deleted.
     */
    fun insertAt(context: Context, collection: Uri, name: String, mime: String, folders: List<String>, takenMs: Long, from: File, durable: Boolean = false): LandedCopy? =
        insertFromAt(context, collection, name, mime, folders, takenMs, { from.inputStream() }, if (durable) from.length() else -1L, durable)

    /**
     * [insert] for bytes that are not in a file here (a photo on a USB drive): [source] opens a fresh stream each time
     * it is called (null: it cannot be read). With [expectedBytes] 0 or more, a copy of any other length is a failure.
     */
    fun insertFrom(
        context: Context,
        collection: Uri,
        name: String,
        mime: String,
        folders: List<String>,
        takenMs: Long,
        source: () -> java.io.InputStream?,
        expectedBytes: Long = -1L,
    ): Uri? = insertFromAt(context, collection, name, mime, folders, takenMs, source, expectedBytes)?.uri

    /** [insertFrom] that also says which folder the copy landed in. */
    fun insertFromAt(
        context: Context,
        collection: Uri,
        name: String,
        mime: String,
        folders: List<String>,
        takenMs: Long,
        source: () -> java.io.InputStream?,
        expectedBytes: Long = -1L,
        durable: Boolean = false,
    ): LandedCopy? {
        val resolver = context.contentResolver
        for (folder in folders.filter { it.isNotEmpty() }.distinct()) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (takenMs > 0) put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
            }
            val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: continue
            val ok = runCatching {
                if (durable) {
                    // Through the descriptor, so the bytes can be synced before the row is shown (and a backup deleted on its word).
                    resolver.openFileDescriptor(uri, "wt")?.use { pfd ->
                        FileOutputStream(pfd.fileDescriptor).use { out ->
                            val copied = source()?.use { it.copyTo(out, 256 * 1024) }
                            out.flush()
                            out.fd.sync()
                            copied != null && (expectedBytes < 0 || copied == expectedBytes)
                        }
                    } == true
                } else {
                    resolver.openOutputStream(uri, "wt")?.use { out ->
                        source()?.use { it.copyTo(out, 256 * 1024) }?.let { copied -> expectedBytes < 0 || copied == expectedBytes }
                    } == true
                }
            }.getOrDefault(false)
            // Shown only once complete; a publish that throws or changes no row (the volume went away) removes the row,
            // so the screen never says "Copied" for a row MediaStore will expire (review 1225b, P2 14).
            val shown = ok && published {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            if (!shown) {
                runCatching { resolver.delete(uri, null, null) }
                return null
            }
            return LandedCopy(uri, runCatching { landedPath(resolver, uri) }.getOrNull() ?: folder)
        }
        return null
    }

    /** The RELATIVE_PATH MediaStore stored for [uri]: where the file really is, whatever was asked for. */
    private fun landedPath(resolver: android.content.ContentResolver, uri: Uri): String? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /**
     * The last step of every write into the library: [clearPending] is the MediaStore update that sets IS_PENDING = 0
     * on the hidden row and returns the rows it changed. True only when it changed one. Zero (the row is gone, access
     * was lost, the volume went away) or a throw means the item is NOT in the library: the caller removes the row and
     * reports a failure, never "Saved", "Copied" or "Moved". Never throws.
     */
    fun published(clearPending: () -> Int): Boolean = runCatching { clearPending() > 0 }.getOrDefault(false)
}
