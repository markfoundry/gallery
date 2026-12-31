package com.markfoundry.gallery.ui.backup

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import android.text.StaticLayout
import android.text.TextPaint
import java.io.FileOutputStream
import java.io.IOException

/**
 * The recovery sheet through the system print dialog, as the viewer prints a photo: one page, drawn when the print service asks for it and handed to it through the
 * file descriptor it gives. Nothing is written to the app's folders. The job is named neutrally ([RecoveryText.PRINT_JOB_NAME]): the name is shown in the system's
 * print queue and is the default name of a PDF saved from it. The sheet is dropped when the job ends.
 */
internal object RecoverySheetPrint {
    fun print(context: Context, sheet: RecoverySheet): Boolean {
        val manager = context.getSystemService(PrintManager::class.java) ?: return false
        return try {
            manager.print(RecoveryText.PRINT_JOB_NAME, SheetAdapter(context, sheet), PrintAttributes.Builder().setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME).build())
            true
        } catch (_: IllegalStateException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private class SheetAdapter(private val context: Context, private var sheet: RecoverySheet?) : PrintDocumentAdapter() {
        private var attributes: PrintAttributes? = null

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal,
            callback: LayoutResultCallback,
            extras: Bundle?,
        ) {
            attributes = newAttributes
            if (cancellationSignal.isCanceled) return callback.onLayoutCancelled()
            val info = PrintDocumentInfo.Builder(RecoveryText.PRINT_JOB_NAME).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build()
            callback.onLayoutFinished(info, oldAttributes != newAttributes)
        }

        override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor, cancellationSignal: CancellationSignal, callback: WriteResultCallback) {
            val attrs = attributes
            val sheet = sheet
            if (attrs == null || sheet == null) return callback.onWriteFailed(null)
            val pdf = PrintedPdfDocument(context, attrs)
            try {
                val page = pdf.startPage(0)
                draw(page.canvas, page.info.contentRect, sheet)
                pdf.finishPage(page)
                if (cancellationSignal.isCanceled) return callback.onWriteCancelled()
                FileOutputStream(destination.fileDescriptor).use { pdf.writeTo(it) }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (_: IOException) {
                callback.onWriteFailed(null)
            } finally {
                pdf.close()
            }
        }

        override fun onFinish() {
            sheet = null
        }
    }

    /** The sheet top to bottom in the page's box (points): title, the code large in monospace, where the backup is, the date, then the notes. */
    private fun draw(canvas: Canvas, box: Rect, sheet: RecoverySheet) {
        val body = TextPaint().apply { textSize = BODY_PT }
        val label = TextPaint().apply { textSize = BODY_PT; typeface = Typeface.DEFAULT_BOLD }
        val mono = TextPaint().apply { textSize = BODY_PT; typeface = Typeface.MONOSPACE }
        val title = TextPaint().apply { textSize = TITLE_PT; typeface = Typeface.DEFAULT_BOLD }
        val code = TextPaint().apply { textSize = CODE_PT; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        var top = box.top.toFloat()
        fun block(text: String, paint: TextPaint, after: Float) {
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, box.width()).build()
            canvas.save()
            canvas.translate(box.left.toFloat(), top)
            layout.draw(canvas)
            canvas.restore()
            top += layout.height + after
        }
        block(sheet.title, title, GAP_PT * 2)
        block(RecoveryText.SHEET_CODE_LABEL, label, GAP_PT / 2)
        block(sheet.code, code, GAP_PT * 2)
        block(RecoveryText.SHEET_PLACE_LABEL, label, GAP_PT / 2)
        block(sheet.place.joinToString("\n") { (name, value) -> "$name: $value" }, mono, GAP_PT * 2)
        block("${RecoveryText.SHEET_MADE_ON} ${sheet.madeOn}", body, GAP_PT * 2)
        for (note in sheet.notes) block(note, body, GAP_PT)
    }

    private const val TITLE_PT = 16f
    private const val CODE_PT = 15f
    private const val BODY_PT = 11f
    private const val GAP_PT = 8f
}
