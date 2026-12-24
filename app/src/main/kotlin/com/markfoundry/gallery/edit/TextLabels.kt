package com.markfoundry.gallery.edit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Markup text drawn with the platform's fonts (the device's bold sans), for the renderer ([LabelRasterizer]) and the
 * editor's live overlay, so a label looks the same while it is being typed, in the preview and in the saved copy.
 *
 * Layout, in ems of the font size: lines 1.25 apart; a filled label sits on a pill of its colour (padding 0.45 x 0.25,
 * corners 0.35) with black or white text, whichever reads better; a plain label is its colour with a soft shadow so it
 * still shows on a photo of the same colour.
 */
object TextLabels : LabelRasterizer {
    private const val LINE = 1.25f
    private const val FILLED_PAD_X = 0.45f
    private const val FILLED_PAD_Y = 0.25f
    private const val PLAIN_PAD = 0.15f
    private const val CORNER = 0.35f
    private const val SHADOW = 0.08f

    private fun paint(fontPx: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = fontPx
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private fun lines(mark: TextMark): List<String> = mark.text.trimEnd().split('\n').ifEmpty { listOf("") }

    /** Width and height in pixels of [mark]'s label drawn at [fontPx], padding included. */
    fun size(mark: TextMark, fontPx: Float): Pair<Float, Float> {
        val p = paint(fontPx)
        val ls = lines(mark)
        val padX = if (mark.filled) FILLED_PAD_X else PLAIN_PAD
        val padY = if (mark.filled) FILLED_PAD_Y else PLAIN_PAD
        val w = ls.maxOf { p.measureText(it) } + 2 * padX * fontPx
        val h = ls.size * LINE * fontPx + 2 * padY * fontPx
        return w to h
    }

    /** The label as a bitmap, no larger than [maxPixels] (drawn smaller then; the returned font size says how big). */
    fun bitmap(mark: TextMark, fontPx: Float, maxPixels: Int = Int.MAX_VALUE): Pair<Bitmap, Float>? {
        if (mark.text.isBlank() || fontPx <= 0f) return null
        var px = fontPx
        var (w, h) = size(mark, px)
        if (w * h > maxPixels) {
            px *= sqrt(maxPixels / (w * h))
            size(mark, px).let { w = it.first; h = it.second }
        }
        val bw = max(1, ceil(w).toInt())
        val bh = max(1, ceil(h).toInt())
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val p = paint(px)
        val ink = if (mark.filled) {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = mark.color or OPAQUE }
            canvas.drawRoundRect(RectF(0f, 0f, bw.toFloat(), bh.toFloat()), CORNER * px, CORNER * px, bg)
            if (luminance(mark.color) > 0.45) BLACK else WHITE
        } else {
            val shade = if (luminance(mark.color) > 0.45) SHADOW_DARK else SHADOW_LIGHT
            p.setShadowLayer(SHADOW * px, 0f, SHADOW * px / 3, shade)
            mark.color or OPAQUE
        }
        p.color = ink
        val padY = if (mark.filled) FILLED_PAD_Y else PLAIN_PAD
        val fm = p.fontMetrics
        val lineH = LINE * px
        lines(mark).forEachIndexed { i, line ->
            // Centre each line's ascent-to-descent box in its slot.
            val top = padY * px + i * lineH
            val baseline = top + (lineH - (fm.descent - fm.ascent)) / 2 - fm.ascent
            canvas.drawText(line, bw / 2f, baseline, p)
        }
        return bitmap to px
    }

    override fun rasterize(mark: TextMark, fontPx: Float, maxPixels: Int): LabelImage? {
        val (bitmap, px) = bitmap(mark, fontPx, maxPixels) ?: return null
        return try {
            LabelImage(bitmap.toRaster(), px)
        } finally {
            bitmap.recycle()
        }
    }

    /** WCAG relative luminance of an ARGB colour. */
    internal fun luminance(argb: Int): Double {
        fun lin(c: Int): Double {
            val v = c / 255.0
            return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * lin((argb shr 16) and 0xFF) + 0.7152 * lin((argb shr 8) and 0xFF) + 0.0722 * lin(argb and 0xFF)
    }

    private const val OPAQUE = -0x1000000
    private const val WHITE = -0x1
    private const val BLACK = -0x1000000
    private const val SHADOW_DARK = 0x73000000
    private const val SHADOW_LIGHT = 0x73FFFFFF
}
