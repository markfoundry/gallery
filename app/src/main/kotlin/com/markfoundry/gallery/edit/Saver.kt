package com.markfoundry.gallery.edit

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.actions.LibraryCopies
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.cameraDateMs
import com.markfoundry.gallery.data.fileDateMs
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class SaveOptions(val quality: Int = SaveRules.DEFAULT_QUALITY, val stripLocation: Boolean = false)

/** The new file. [notes] are the facts the editor shows once (format change, dropped HDR or motion). */
data class SavedCopy(val id: Long, val uri: Uri, val name: String, val relativePath: String, val notes: List<SaveNote>)

/** The edit rendered for "Replace original" ([Saver.renderReplacement]): [file] in the original's own format. Delete [dir] after. */
class Replacement(val file: File, val dir: File, val width: Int, val height: Int)

/** [tooLarge]: the photo does not fit in this phone's memory ([DecodeBudget], or an [OutOfMemoryError]). */
class SaveFailedException(message: String, cause: Throwable? = null, val tooLarge: Boolean = false) : Exception(message, cause)

/**
 * Saves an edit as a new photo ([saveCopy]; the original is only opened for reading), or renders it for "Replace
 * original" ([renderReplacement]; the replace itself is `OriginalWrites`').
 *
 * 1. Decode the original band by band into a temporary [SpillRaster] (cache dir, 4 bytes a pixel).
 * 2. Render with the same [Renderer] as the preview, 32 output rows at a time, into [JpegEncoder].
 * 3. Write EXIF on the temporary JPEG ([ExifCarry]: date, GPS unless stripped, Orientation = 1).
 * 4. Insert a MediaStore row with IS_PENDING = 1 in the original's folder (or [SaveRules.FALLBACK_FOLDER])
 *    and the original's date when it is one the user set or the camera recorded (`MediaItem.fileDateMs`, never an
 *    estimate), copy the bytes, then clear IS_PENDING. Any failure deletes the row.
 *
 * Memory bound (JPEG, PNG, WebP), independent of the height:
 * - decode pass: one band of about 4 MP, i.e. a 16 MB Bitmap (native) plus a 16 MB IntArray (heap);
 * - render and encode pass: about 1 KB per output column (render band with sharpen halo and window
 *   sums, plus the encoder's 16-row strip), 8 MB at 8160 px wide.
 * - markup: 4 bytes per pixel of one render band for ink coverage (1 MB at 8160 px wide), and text labels
 *   drawn at output size but capped together at [MarkPlan.LABEL_PIXEL_BUDGET] pixels (8 MB).
 * So a 50 MP photo peaks at about 16 MB of heap and 16 MB of native memory (plus 9 MB with text), never a
 * full-size Bitmap.
 * Disk: width x height x 4 bytes of temporary space (200 MB for 50 MP) plus the output, deleted
 * afterwards. HEIC and other formats without a region decoder are decoded whole (4 bytes a pixel once).
 */
object Saver {
    suspend fun saveCopy(
        context: Context,
        item: MediaItem,
        state: EditState,
        options: SaveOptions = SaveOptions(),
        onProgress: (Float) -> Unit = {},
    ): SavedCopy = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val budget = DecodeBudget.forTotalMemory(totalMemory(context))
        val canLocate = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        // Without setRequireOriginal the system hands out a copy with the GPS tags redacted.
        val readUri = if (canLocate) MediaStore.setRequireOriginal(item.uri) else item.uri
        val work = File(context.cacheDir, "edit-save-${System.nanoTime()}").apply { mkdirs() }
        try {
            DecodeBudget.checkBefore(item.mime, item.width, item.height, budget)
            val features = EditSource.readFeatures(resolver, readUri)
            val exif = EditSource.readExif(resolver, readUri)
            val out = File(work, "copy.jpg")
            val job = coroutineContext[Job]
            val (frame, spill) = EditSource.spill(resolver, readUri, item.mime, File(work, "source.px"), budget)
            val (width, height) = spill.use {
                val plan = Renderer.plan(state, frame, spill.width, spill.height, labels = TextLabels)
                out.outputStream().buffered(256 * 1024).use { os ->
                    val encoder = JpegEncoder(os, plan.width, plan.height, options.quality)
                    Renderer.renderBands(spill, plan, EXPORT_BAND_ROWS) { px, y0, count ->
                        job?.ensureActive()
                        encoder.writeRows(px, 0, count)
                        onProgress((y0 + count).toFloat() / plan.height)
                    }
                    encoder.finish()
                }
                plan.width to plan.height
            }
            // Only a date the user set or the camera recorded goes into the copy (review 1225b, P2 4).
            val fileDate = item.fileDateMs
            ExifInterface(out).apply {
                for ((tag, value) in ExifCarry.plan(exif, options.stripLocation, fileDate, ZoneId.systemDefault(), width, height, item.cameraDateMs)) {
                    setAttribute(tag, value)
                }
                saveAttributes()
            }
            val folder = SaveRules.targetFolder(item.relativePath)
            val name = SaveRules.copyName(item.name, existingNames(context, folder, item.name))
            val pending = MediaStorePending(context, insertPending(context, name, folder, fileDate))
            publish(pending, out, fileDate)
            val uri = pending.uri
            // Transparency is known from the preview; the editor shows that note before saving.
            val notes = SaveRules.notes(item.mime, features, state, hasAlpha = false, canReadLocation = canLocate)
            // MediaStore renames on a collision it can see and we cannot (other apps' pending files).
            val stored = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            SavedCopy(ContentUris.parseId(uri), uri, stored ?: name, folder, notes)
        } catch (e: SaveFailedException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ImageTooLargeException) {
            throw SaveFailedException("Saver.saveCopy: ${e.message}", e, tooLarge = true)
        } catch (e: OutOfMemoryError) {
            // A whole decode (HEIC, AVIF, GIF) that did not fit after all: say so instead of crashing.
            throw SaveFailedException("Saver.saveCopy: out of memory for ${item.width} x ${item.height}", e, tooLarge = true)
        } catch (e: Exception) {
            throw SaveFailedException("Saver.saveCopy: ${e.javaClass.simpleName}: ${e.message}", e)
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * The edit of [item] rendered at full size into a temporary file in the original's own format ([ReplaceRules.format]:
     * JPEG through [JpegEncoder] band by band, PNG and WebP encoded whole within the decode budget), carrying the
     * original's EXIF (camera, date, location; Orientation 1 as the pixels are upright) when it had any. Nothing is
     * written to the library here. Throws [SaveFailedException] (with `tooLarge` for memory) like [saveCopy].
     */
    suspend fun renderReplacement(context: Context, item: MediaItem, state: EditState, onProgress: (Float) -> Unit = {}): Replacement =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val budget = DecodeBudget.forTotalMemory(totalMemory(context))
            if (context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                throw SaveFailedException("Saver.renderReplacement: the location cannot be read, the original would lose it")
            }
            val readUri = MediaStore.setRequireOriginal(item.uri)
            val work = File(context.cacheDir, "edit-save-${System.nanoTime()}").apply { mkdirs() }
            try {
                DecodeBudget.checkBefore(item.mime, item.width, item.height, budget)
                val head = resolver.openInputStream(readUri)?.use { input -> readHead(input, HEAD_BYTES) } ?: ByteArray(0)
                val format = ReplaceRules.format(item.mime, head) ?: throw SaveFailedException("Saver.renderReplacement: ${item.mime} cannot be written back")
                val exif = EditSource.readExif(resolver, readUri)
                val out = File(work, "replace")
                val job = coroutineContext[Job]
                val (frame, spill) = EditSource.spill(resolver, readUri, item.mime, File(work, "source.px"), budget)
                val (width, height) = spill.use {
                    val plan = Renderer.plan(state, frame, spill.width, spill.height, labels = TextLabels)
                    if (format == ReplaceFormat.JPEG) {
                        out.outputStream().buffered(256 * 1024).use { os ->
                            val encoder = JpegEncoder(os, plan.width, plan.height, ReplaceRules.QUALITY)
                            Renderer.renderBands(spill, plan, EXPORT_BAND_ROWS) { px, y0, count ->
                                job?.ensureActive()
                                encoder.writeRows(px, 0, count)
                                onProgress((y0 + count).toFloat() / plan.height)
                            }
                            encoder.finish()
                        }
                    } else {
                        // PNG and WebP have no band encoder here: the picture is built whole, within the same budget as a whole decode.
                        DecodeBudget.check(plan.width, plan.height, budget)
                        val bitmap = android.graphics.Bitmap.createBitmap(plan.width, plan.height, android.graphics.Bitmap.Config.ARGB_8888)
                        try {
                            Renderer.renderBands(spill, plan, EXPORT_BAND_ROWS) { px, y0, count ->
                                job?.ensureActive()
                                bitmap.setPixels(px, 0, plan.width, 0, y0, plan.width, count)
                                onProgress((y0 + count).toFloat() / plan.height * 0.9f)
                            }
                            // The editor works on opaque pixels (see-through photos are copy-only): write no alpha channel.
                            bitmap.setHasAlpha(false)
                            val (how, quality) = when (format) {
                                ReplaceFormat.PNG -> android.graphics.Bitmap.CompressFormat.PNG to 100
                                ReplaceFormat.WEBP_LOSSLESS -> android.graphics.Bitmap.CompressFormat.WEBP_LOSSLESS to 100
                                else -> android.graphics.Bitmap.CompressFormat.WEBP_LOSSY to ReplaceRules.QUALITY
                            }
                            val ok = out.outputStream().buffered(256 * 1024).use { bitmap.compress(how, quality, it) }
                            if (!ok) throw SaveFailedException("Saver.renderReplacement: the $format encoder refused")
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    plan.width to plan.height
                }
                // The original's own metadata, never a date it did not have: a replace is not a new photo.
                if (exif.isNotEmpty() || format == ReplaceFormat.JPEG) {
                    ExifInterface(out).apply {
                        for ((tag, value) in ExifCarry.plan(exif, false, 0L, ZoneId.systemDefault(), width, height, item.cameraDateMs)) {
                            setAttribute(tag, value)
                        }
                        saveAttributes()
                    }
                }
                onProgress(1f)
                Replacement(out, work, width, height)
            } catch (e: Throwable) {
                work.deleteRecursively()
                throw when (e) {
                    is SaveFailedException, is kotlinx.coroutines.CancellationException -> e
                    is ImageTooLargeException -> SaveFailedException("Saver.renderReplacement: ${e.message}", e, tooLarge = true)
                    is OutOfMemoryError -> SaveFailedException("Saver.renderReplacement: out of memory for ${item.width} x ${item.height}", e, tooLarge = true)
                    is Exception -> SaveFailedException("Saver.renderReplacement: ${e.javaClass.simpleName}: ${e.message}", e)
                    else -> e
                }
            }
        }

    /**
     * Writes [from] into the hidden new row and shows it, or removes the row: a failed save never leaves a half-written
     * or empty photo in the library, and a row that never became visible is a failed save, not "Saved". Never touches
     * the original.
     */
    internal fun publish(pending: PendingCopy, from: File, takenMs: Long) {
        try {
            if (!pending.write(from)) throw SaveFailedException("Saver.publish: no output stream")
            if (!pending.publish(takenMs)) throw SaveFailedException("Saver.publish: MediaStore did not show the copy")
        } catch (e: Exception) {
            try {
                pending.discard()
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
    }

    /** Up to [max] bytes from the start of [input]. */
    private fun readHead(input: java.io.InputStream, max: Int): ByteArray {
        val b = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = input.read(b, n, max - n)
            if (r < 0) break
            n += r
        }
        return b.copyOf(n)
    }

    /** The phone's memory, for [DecodeBudget.forTotalMemory]; 0 when unknown. */
    fun totalMemory(context: Context): Long = runCatching {
        val info = android.app.ActivityManager.MemoryInfo()
        context.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(info)
        info.totalMem
    }.getOrDefault(0L)

    private fun insertPending(context: Context, name: String, folder: String, takenMs: Long): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, SaveRules.OUTPUT_MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (takenMs > 0) put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return context.contentResolver.insert(collection, values)
            ?: throw SaveFailedException("Saver.insertPending: MediaStore refused $folder$name")
    }

    /** Names in [folder] that a new copy of [original] could collide with (pending rows included). */
    private fun existingNames(context: Context, folder: String, original: String): List<String> {
        val stem = original.substringBeforeLast('.').replace(Regex("""_edit\d*$""", RegexOption.IGNORE_CASE), "")
        val args = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(folder, "${stem}_edit%"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val names = ArrayList<String>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), args, null,
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let(names::add) }
        return names
    }

    /** Output rows per render band during export (a multiple of the encoder's 16-row strip). */
    private const val EXPORT_BAND_ROWS = 32

    /** Bytes read from the start of a WebP to tell lossless from lossy. */
    private const val HEAD_BYTES = 64 * 1024
}

/** A new library row being written; other apps do not see it until [publish]. */
internal interface PendingCopy {
    /** False when the row cannot be opened for writing. */
    fun write(from: File): Boolean

    /** False when the row did not become visible (MediaStore changed no row, or refused). */
    fun publish(takenMs: Long): Boolean
    fun discard()
}

private class MediaStorePending(private val context: Context, val uri: Uri) : PendingCopy {
    override fun write(from: File): Boolean =
        context.contentResolver.openOutputStream(uri, "w")?.use { os -> from.inputStream().use { it.copyTo(os, 256 * 1024) } } != null

    override fun publish(takenMs: Long): Boolean {
        val done = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (takenMs > 0) put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
        }
        // Clearing IS_PENDING makes MediaStore rescan the file, which re-derives DATE_TAKEN from the
        // EXIF that ExifCarry wrote (a later update would be overwritten by that scan).
        return LibraryCopies.published { context.contentResolver.update(uri, done, null, null) }
    }

    override fun discard() {
        context.contentResolver.delete(uri, null, null)
    }
}
