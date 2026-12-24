package com.markfoundry.gallery.ui.viewer

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.RectF
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import java.io.FileOutputStream
import kotlin.math.max
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What a write did, so the viewer can say it in one snackbar (design 5.46). */
internal enum class WriteResult { DONE, COPIED, CANCELLED, FAILED }

/**
 * The viewer's own writes: rotate, copy and move to a folder. Same pattern as `MediaActions` (design rule): with media
 * management access the change is made directly; without it, or when the system refuses, the system's own write
 * dialog asks, and "Deny" is a silent cancel. Kept in the viewer until `MediaActions` takes these (see the report).
 */
@Stable
internal class ViewerWrites(private val context: Context, private val launch: (IntentSender) -> Unit) {
    private var waiting: CompletableDeferred<Boolean>? = null

    internal fun onResult(ok: Boolean) {
        waiting?.complete(ok)
        waiting = null
    }

    /**
     * Rotates by a quarter turn ([degrees] = 90 right, -90 left). A JPEG keeps its pixels: only the EXIF orientation of
     * the original changes (lossless). Anything else is saved as a rotated JPEG copy next to it.
     */
    suspend fun rotate(item: MediaItem, degrees: Int): WriteResult =
        if (item.mime == "image/jpeg") {
            withWriteAccess(item) { withContext(Dispatchers.IO) { rotateExif(item, degrees) } }
        } else {
            if (withContext(Dispatchers.IO) { rotatedCopy(item, degrees) }) WriteResult.COPIED else WriteResult.FAILED
        }

    /** Copies the file into [folder] (a relative path such as "Pictures/Trips/"). */
    suspend fun copyTo(item: MediaItem, folder: String): WriteResult = withContext(Dispatchers.IO) {
        val collection = if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val ok = MotionFiles.insertCopy(context, collection, item.name, item.mime, folder, folder) { out ->
            context.contentResolver.openInputStream(item.uri)?.use { input -> out.outputStream().use { input.copyTo(it) } } != null
        }
        if (ok) WriteResult.DONE else WriteResult.FAILED
    }

    /** Moves the file into [folder]; the system refuses folders that do not suit the media type. */
    suspend fun moveTo(item: MediaItem, folder: String): WriteResult = withWriteAccess(item) {
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, folder) }
            context.contentResolver.update(item.uri, values, null, null) > 0
        }
    }

    /** Runs [write] directly when allowed, else after the system's write dialog. A SecurityException means "ask". */
    private suspend fun withWriteAccess(item: MediaItem, write: suspend () -> Boolean): WriteResult {
        if (MediaManage.isGranted(context)) {
            val direct = runCatching { write() }
            if (direct.getOrNull() == true) return WriteResult.DONE
            if (direct.exceptionOrNull() !is SecurityException) return WriteResult.FAILED
        }
        val request = runCatching { MediaStore.createWriteRequest(context.contentResolver, listOf(item.uri)) }.getOrNull()
            ?: return WriteResult.FAILED
        val answer = CompletableDeferred<Boolean>()
        waiting?.complete(false)
        waiting = answer
        launch(request.intentSender)
        if (!answer.await()) return WriteResult.CANCELLED
        return if (runCatching { write() }.getOrDefault(false)) WriteResult.DONE else WriteResult.FAILED
    }

    private fun rotateExif(item: MediaItem, degrees: Int): Boolean =
        context.contentResolver.openFileDescriptor(item.uri, "rw")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            exif.rotate(degrees)
            exif.saveAttributes()
            true
        } ?: false

    private fun rotatedCopy(item: MediaItem, degrees: Int): Boolean = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, item.uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val long = max(info.size.width, info.size.height)
            if (long > MAX_COPY_PX) decoder.setTargetSampleSize((long + MAX_COPY_PX - 1) / MAX_COPY_PX)
        }
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        val name = "${item.name.substringBeforeLast('.')}_rotated.jpg"
        MotionFiles.insertCopy(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, "image/jpeg", item.relativePath, "Pictures/") { out ->
            FileOutputStream(out).use { turned.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        }
    }.getOrDefault(false)

    private companion object {
        const val MAX_COPY_PX = 8192
    }
}

@Composable
internal fun rememberViewerWrites(): ViewerWrites {
    val context = LocalContext.current
    val holder = remember { arrayOfNulls<ViewerWrites>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        holder[0]?.onResult(it.resultCode == Activity.RESULT_OK)
    }
    return remember(context) {
        ViewerWrites(context) { launcher.launch(IntentSenderRequest.Builder(it).build()) }.also { holder[0] = it }
    }
}

/** "Print" (design 5.7 and 5.10) through the system print dialog: the photo fitted on one page. No dependency needed. */
internal object ViewerPrint {
    fun print(context: Context, item: MediaItem): Boolean {
        val manager = context.getSystemService(PrintManager::class.java) ?: return false
        return runCatching {
            manager.print(item.name, PhotoAdapter(context, item), PrintAttributes.Builder().setColorMode(PrintAttributes.COLOR_MODE_COLOR).build())
            true
        }.getOrDefault(false)
    }

    private class PhotoAdapter(private val context: Context, private val item: MediaItem) : PrintDocumentAdapter() {
        private var attributes: PrintAttributes? = null

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal,
            callback: LayoutResultCallback,
            extras: Bundle?,
        ) {
            attributes = newAttributes
            if (cancellationSignal.isCanceled) {
                callback.onLayoutCancelled()
                return
            }
            val info = PrintDocumentInfo.Builder(item.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_PHOTO).setPageCount(1).build()
            callback.onLayoutFinished(info, oldAttributes != newAttributes)
        }

        override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, cancellationSignal: CancellationSignal, callback: WriteResultCallback) {
            val attrs = attributes ?: return callback.onWriteFailed(null)
            val pdf = PrintedPdfDocument(context, attrs)
            try {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, item.uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val long = max(info.size.width, info.size.height)
                    if (long > PRINT_PX) decoder.setTargetSampleSize((long + PRINT_PX - 1) / PRINT_PX)
                }
                val page = pdf.startPage(0)
                val box = page.info.contentRect
                val scale = minOf(box.width().toFloat() / bitmap.width, box.height().toFloat() / bitmap.height)
                val w = bitmap.width * scale
                val h = bitmap.height * scale
                val left = box.left + (box.width() - w) / 2f
                val top = box.top + (box.height() - h) / 2f
                page.canvas.drawBitmap(bitmap, null, RectF(left, top, left + w, top + h), null)
                pdf.finishPage(page)
                if (cancellationSignal.isCanceled) return callback.onWriteCancelled()
                FileOutputStream(destination.fileDescriptor).use { pdf.writeTo(it) }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback.onWriteFailed(e.message)
            } finally {
                pdf.close()
            }
        }
    }

    private const val PRINT_PX = 3000
}
