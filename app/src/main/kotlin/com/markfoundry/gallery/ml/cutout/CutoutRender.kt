package com.markfoundry.gallery.ml.cutout

import java.io.OutputStream
import java.util.Arrays
import kotlin.coroutines.cancellation.CancellationException

/**
 * One finished cut-out, ready to draw or write: [width] x [height] rows of straight ARGB made on demand from [source]
 * (the photo at the size wanted), [result] (what the model saw), the edge softness [featherAmount] (0 to 1) and, with
 * [sticker], a white border (the canvas is then [Sticker.outlineRadius] larger on every side). Only the alpha channel
 * (and the border's) is held in memory; the photo is read a row at a time, so the same code serves the 1600 px preview
 * and the 12 MP file. Setting up is the slow part (resize, blur, distance transform) and looks at [cancelled] before it
 * starts and in every loop, throwing a [CancellationException], so a preview that a newer slider value has replaced stops at once.
 */
class CutoutRender(private val source: PixelSource, result: CutoutResult, featherAmount: Float, val sticker: Boolean, cancelled: () -> Boolean = Matte.NEVER) {
    private val sw = source.width
    private val sh = source.height
    private val alpha: ByteArray
    private val border: Int
    private val outline: ByteArray?

    init {
        throwIfCancelled(cancelled)
        alpha = Matte.feather(result.alpha(sw, sh, cancelled), sw, sh, Matte.featherRadius(featherAmount, sw, sh), cancelled)
        border = if (sticker) Sticker.outlineRadius(sw, sh) else 0
        outline = if (sticker) Sticker.outlineAlpha(alpha, sw, sh, border, cancelled) else null
    }

    private val scratch = IntArray(sw)

    val width: Int = sw + 2 * border
    val height: Int = sh + 2 * border

    /** Fills [into] (at least [width] ints) with row [y]. */
    fun readRow(y: Int, into: IntArray) {
        val outline = outline
        if (outline == null) {
            source.readRows(y, 1, into)
            Compositing.applyMatteRow(into, sw, alpha, y * sw)
            return
        }
        Arrays.fill(into, 0, width, 0)
        val sy = y - border
        if (sy in 0 until sh) {
            source.readRows(sy, 1, scratch)
            Compositing.applyMatteRow(scratch, sw, alpha, sy * sw)
            System.arraycopy(scratch, 0, into, border, sw)
        }
        val base = y * width
        for (x in 0 until width) into[x] = Sticker.pixel(into[x], outline[base + x].toInt() and 0xFF)
    }

    /** The whole picture as a PNG on [out] (not closed). [cancelled] is checked per row; true throws a [CancellationException]. */
    fun writePng(out: OutputStream, cancelled: () -> Boolean = { false }) {
        PngWriter.writeRgba(out, width, height) { y, row ->
            if (cancelled()) throw CancellationException("Cut out cancelled")
            readRow(y, row)
        }
    }
}
