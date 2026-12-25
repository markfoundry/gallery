package com.markfoundry.gallery.ui.viewer

import android.content.Context
import android.graphics.ImageDecoder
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
import com.markfoundry.gallery.data.MediaItem
import java.io.FileOutputStream
import kotlin.math.max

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
            } catch (e: OutOfMemoryError) {
                // formats: a photo too large to decode for printing fails the print, not the app.
                callback.onWriteFailed(e.message)
            } finally {
                pdf.close()
            }
        }
    }

    private const val PRINT_PX = 3000
}
