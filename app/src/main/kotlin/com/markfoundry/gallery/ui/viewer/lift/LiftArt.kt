package com.markfoundry.gallery.ui.viewer.lift

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import com.markfoundry.gallery.ml.cutout.BitmapPixelSource
import com.markfoundry.gallery.ml.cutout.Contour
import com.markfoundry.gallery.ml.cutout.CutoutRender
import com.markfoundry.gallery.ml.cutout.CutoutResult
import com.markfoundry.gallery.ml.cutout.Matte
import com.markfoundry.gallery.ml.cutout.PixelRect
import com.markfoundry.gallery.ml.cutout.refinedAlpha
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** One outline line of the lifted subject, in the preview's pixels, with its length. */
internal class LiftLoop(val path: Path, val length: Float)

/**
 * What the lift draws, made once per lift off the main thread, in the pixels of the preview ([previewW] x [previewH]) the model worked
 * on: the subject itself ([subject], the cut-out of [box] with its edge colours made clean), its soft [shadow] (half the preview's
 * resolution, [shadowMargin] preview pixels bigger than [box] on every side, [shadowDy] lower) and its outline as vector [loops].
 */
internal class LiftArt(
    val previewW: Int,
    val previewH: Int,
    val box: PixelRect,
    val subject: ImageBitmap,
    val shadow: ImageBitmap,
    val shadowMargin: Int,
    val shadowDy: Int,
    val loops: List<LiftLoop>,
) {
    /** Every loop in one path (even-odd, so a hole is outside): what is clipped away to dim the rest of the photo without drawing the subject. */
    val outline: Path by lazy {
        Path().apply {
            fillType = PathFillType.EvenOdd
            for (loop in loops) addPath(loop.path)
        }
    }
}

internal object LiftArtBuilder {
    /** The shadow's margin and drop as shares of the long side: taste. */
    private const val SHADOW_MARGIN_SHARE = 0.012f
    private const val SHADOW_DROP_SHARE = 0.006f

    /** How dark the shadow is at its centre. Taste. */
    private const val SHADOW_ALPHA = 0.5f

    /** Null when the cut-out holds no pixel at half alpha or more (nothing to lift). Checks [cancelled] between its steps. */
    fun build(preview: BitmapPixelSource, result: CutoutResult, cancelled: () -> Boolean): LiftArt? {
        val w = preview.width
        val h = preview.height
        // The edge made to follow the photo, then drawn the way a file would be (edge colours cleaned, haze under alpha 4 written as nothing).
        val base = refinedAlpha(preview, result, cancelled)
        val box = Contour.visibleBounds(base, w, h) ?: return null
        if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException("Lift cancelled")
        val render = CutoutRender(preview, base, 0f, false, cancelled)
        val bw = box.width
        val bh = box.height
        val pixels = IntArray(bw * bh)
        val row = IntArray(w)
        for (y in 0 until bh) {
            render.readRow(box.top + y, row)
            System.arraycopy(row, box.left, pixels, y * bw, bw)
        }
        val alpha = ByteArray(bw * bh) { base[(box.top + it / bw) * w + box.left + it % bw] }
        val subject = Bitmap.createBitmap(pixels, bw, bh, Bitmap.Config.ARGB_8888)
        val long = max(w, h)
        val loops = Contour.trace(alpha, bw, bh, cancelled = cancelled).map { pts -> loopOf(pts, box.left, box.top) }
        val margin = max(4, (long * SHADOW_MARGIN_SHARE).roundToInt())
        val drop = max(2, (long * SHADOW_DROP_SHARE).roundToInt())
        return LiftArt(w, h, box, subject.asImageBitmap(), shadowOf(alpha, bw, bh, margin, cancelled), margin, drop, loops)
    }

    private fun loopOf(points: FloatArray, dx: Int, dy: Int): LiftLoop {
        val path = Path()
        var length = 0f
        val n = points.size / 2
        for (i in 0 until n) {
            val x = points[2 * i] + dx
            val y = points[2 * i + 1] + dy
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            val j = (i + 1) % n
            length += hypot(points[2 * j] - points[2 * i], points[2 * j + 1] - points[2 * i + 1])
        }
        path.close()
        return LiftLoop(path, length)
    }

    /** The subject's silhouette at half resolution, blurred, as black with alpha: ([bw] + 2 [margin]) / 2 wide. */
    private fun shadowOf(alpha: ByteArray, bw: Int, bh: Int, margin: Int, cancelled: () -> Boolean): ImageBitmap {
        val sw = (bw + 2 * margin + 1) / 2
        val sh = (bh + 2 * margin + 1) / 2
        val small = ByteArray(sw * sh)
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                val sx = x * 2 - margin
                val sy = y * 2 - margin
                var sum = 0
                var n = 0
                for (j in 0..1) for (i in 0..1) {
                    val px = sx + i
                    val py = sy + j
                    if (px in 0 until bw && py in 0 until bh) sum += alpha[py * bw + px].toInt() and 0xFF
                    n++
                }
                small[y * sw + x] = (sum / n).toByte()
            }
        }
        val radius = max(1, margin / 4)
        val blurred = Matte.feather(Matte.feather(small, sw, sh, radius, cancelled), sw, sh, radius, cancelled)
        val argb = IntArray(sw * sh) { ((((blurred[it].toInt() and 0xFF) * SHADOW_ALPHA).roundToInt()) shl 24) }
        return Bitmap.createBitmap(argb, sw, sh, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}
