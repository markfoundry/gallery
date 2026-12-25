package com.markfoundry.gallery.ml.smart

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.markfoundry.gallery.log.Log
import android.util.Size
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.SizedPool

/**
 * Thumbnails from Android's own cache (`ContentResolver.loadThumbnail`): no full-size decode, EXIF rotation applied,
 * HEIC and AVIF through the platform, and for a video the frame its thumbnail shows. Asked at a square size that keeps
 * the short side at 224 or more ([ClipPreprocess.thumbnailSide]). Null for anything that cannot be read.
 */
class MediaStoreThumbs(context: Context) : ThumbSource {
    private val resolver = context.applicationContext.contentResolver

    override fun recycle(image: ArgbImage) = pixels.give(image.pixels)

    override fun load(item: MediaItem): ArgbImage? {
        val side = ClipPreprocess.thumbnailSide(item.width, item.height)
        val bmp = try {
            resolver.loadThumbnail(item.uri, Size(side, side), null)
        } catch (e: Exception) {
            Log.w(TAG, "load: no thumbnail (${e.javaClass.simpleName})")
            return null
        }
        return try {
            val soft = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
            if (soft == null || soft.width <= 0 || soft.height <= 0) return null
            val px = pixels.take(soft.width * soft.height)
            soft.getPixels(px, 0, soft.width, 0, 0, soft.width, soft.height)
            if (soft !== bmp) soft.recycle()
            ArgbImage(soft.width, soft.height, px)
        } finally {
            bmp.recycle()
        }
    }

    private companion object {
        const val TAG = "SmartSearch"

        /** A scan loads thumbnails of a few sizes one after another; their pixel arrays are reused, and let go of on a memory trim (docs/EFFICIENCY.md). */
        val pixels = SizedPool<IntArray>(maxKept = 2, maxBytes = 8L shl 20, bytesPer = 4, create = { IntArray(it) }, size = { it.size })
            .also { Perf.onShortage(it::clear) }
    }
}

/**
 * The library for a pass, read fresh from MediaStore (the library and the Trash) with the hidden albums: never the
 * saved copy the screens start from. Null when either read failed, so a failed read never looks like an empty library.
 */
fun readSmartLibrary(context: Context, vaultIds: Set<Long> = emptySet()): SmartLibrary? {
    val live = MediaSource.read(context)
    val bin = MediaSource.read(context, trashed = true)
    if (live !is MediaRead.Items || bin !is MediaRead.Items) {
        Log.w("SmartSearch", "readSmartLibrary: the library could not be read; nothing is forgotten")
        return null
    }
    val hidden = OrganizeStores.albumPrefs(context).flow.value.hidden
    return SmartLibrary(live.items, bin.items, hidden, vaultIds)
}

/** The files in a folder the user picked (`ACTION_OPEN_DOCUMENT_TREE`), and in its direct subfolders (`onnx/`). */
fun treeSources(context: Context, tree: Uri): List<SmartSource> {
    val resolver = context.contentResolver
    val out = ArrayList<SmartSource>()

    fun list(parentDocId: String, depth: Int) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        resolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(3)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (depth == 0) list(id, 1)
                    continue
                }
                val size = if (c.isNull(2)) null else c.getLong(2)
                val doc = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                out += SmartSource(name, size) { resolver.openInputStream(doc) }
            }
        }
    }
    list(DocumentsContract.getTreeDocumentId(tree), 0)
    return out
}

/** Files the user picked one by one (`ACTION_OPEN_DOCUMENT`, several at once). */
fun documentSources(context: Context, uris: List<Uri>): List<SmartSource> {
    val resolver = context.contentResolver
    return uris.mapNotNull { uri ->
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val name = c.getString(0) ?: return@use null
            val size = if (c.isNull(1)) null else c.getLong(1)
            SmartSource(name, size) { resolver.openInputStream(uri) }
        }
    }
}
