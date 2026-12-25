package com.markfoundry.gallery.ui.viewer.cutout

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import com.markfoundry.gallery.log.Log
import androidx.core.content.FileProvider
import com.markfoundry.gallery.actions.LibraryCopies
import com.markfoundry.gallery.actions.SharePreparer
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.ml.cutout.BitmapPixelSource
import com.markfoundry.gallery.ml.cutout.CutoutDecoder
import com.markfoundry.gallery.ml.cutout.CutoutRender
import com.markfoundry.gallery.ml.cutout.CutoutResult
import com.markfoundry.gallery.ml.cutout.CutoutSizing
import com.markfoundry.gallery.ml.cutout.CutoutSupport
import com.markfoundry.gallery.domain.BlurredCopies
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import java.io.File

/**
 * The PNG files of "Cut out subject". They are made in the cache's `share` folder (the one folder the app's file
 * provider exposes), named `<id>-<stamp>/<photo>_cutout.png`: the photo's id first so the Vault's clean-up finds them,
 * and each new one removes any over a day old ([cleanOldShares], the rule of `SharePreparer.cleanOld`). The original is only read.
 */
internal object CutoutExport {
    private const val TAG = "CutoutExport"
    private const val SHARE_DIR = "share"
    private const val BUFFER = 256 * 1024

    /** Where new cut-outs of the saved copy go: a folder of their own under Pictures, else Pictures itself. */
    private val FOLDERS = listOf("Pictures/Cutouts/", "Pictures/")

    /**
     * Writes the PNG for these settings and returns the file. Decodes the photo again at the size the file needs (up to
     * 12 MP, or about 2000 px long for a [sticker]) so the preview's small copy is never what gets saved. Blocking.
     * [cancelled] true stops it and removes the half-written file by throwing a cancellation.
     */
    fun write(context: Context, item: MediaItem, result: CutoutResult, softness: Float, sticker: Boolean, cancelled: () -> Boolean): File {
        val bitmap = if (sticker) CutoutDecoder.decode(context, item, longSide = CutoutSizing.STICKER_MAX_SIDE) else CutoutDecoder.decode(context, item)
        try {
            val render = CutoutRender(BitmapPixelSource(bitmap), result, softness, sticker, cancelled)
            val shareDir = File(context.cacheDir, SHARE_DIR)
            cleanOldShares(shareDir, System.currentTimeMillis())
            val folder = File(shareDir, "${item.id}-${System.nanoTime()}").apply { mkdirs() }
            val file = File(folder, CutoutSupport.savedName(item.name, sticker))
            try {
                file.outputStream().buffered(BUFFER).use { render.writePng(it, cancelled) }
            } catch (t: Throwable) {
                folder.deleteRecursively()
                throw t
            }
            Log.i(TAG, "write: id=${item.id} ${render.width}x${render.height} sticker=$sticker ${file.length()} bytes")
            return file
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The share folder's own rule (the same as `SharePreparer.cleanOld`, kept here so that shared file stays as it was):
     * a file over a day old goes (the receiving app has read it by then), and so does a folder left empty.
     */
    fun cleanOldShares(dir: File, nowMs: Long) {
        for (f in dir.listFiles().orEmpty()) {
            if (f.isDirectory) {
                f.listFiles()?.filter { nowMs - it.lastModified() > SharePreparer.DAY_MS }?.forEach { it.delete() }
                if (f.list().isNullOrEmpty()) f.delete()
            } else if (nowMs - f.lastModified() > SharePreparer.DAY_MS) {
                f.delete()
            }
        }
    }

    /** The system share sheet with [file] as a PNG. False when no sheet could open. */
    fun share(context: Context, file: File): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri(context, file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(TAG, "share: no share sheet", it) }
            .isSuccess
    }

    /** Puts [file] on the clipboard as an image the receiving app may read once, through the app's own file provider. */
    fun copy(context: Context, file: File): Boolean = runCatching {
        val clip = ClipData.newUri(context.contentResolver, "Cut-out", uri(context, file))
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }.onFailure { Log.w(TAG, "copy: clipboard refused", it) }.isSuccess

    /**
     * A new PNG in the library, dated like the original when it has a real date. The original is untouched. A photo of a
     * blurred folder gets its copy in that folder first (`BlurredCopies`). Null when it could not be saved, else the
     * folder it landed in.
     */
    fun saveToLibrary(context: Context, item: MediaItem, file: File): Saved? {
        val folders = BlurredCopies.folders(item, PrivateBlur.current, FOLDERS)
        val landed = LibraryCopies.insertAt(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, file.name, "image/png", folders, item.fileDateMs, file) ?: return null
        return Saved(landed.path)
    }

    /** [path]: where the saved PNG is (its RELATIVE_PATH), null when unknown. */
    class Saved(val path: String?)

    private fun uri(context: Context, file: File) = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}
