package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.edit.Affine
import kotlin.math.max
import kotlin.math.min

/**
 * Where the rendered photo sits in the editor canvas (5.11): fitted and centred in a [w] x [h] canvas, then zoomed
 * by [zoom] about the canvas centre and moved by ([panX], [panY]). Image coordinates are continuous pixels of the
 * rendered bitmap, which is the edit's output at preview size.
 */
data class CanvasView(
    val w: Float,
    val h: Float,
    val imageW: Int,
    val imageH: Int,
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    val fit: Float get() = if (imageW <= 0 || imageH <= 0) 1f else min(w / imageW, h / imageH)

    /** Screen pixels per image pixel. */
    val scale: Float get() = fit * zoom

    fun toScreen(ix: Float, iy: Float): Pair<Float, Float> =
        (w / 2 + panX + (ix - imageW / 2f) * scale) to (h / 2 + panY + (iy - imageH / 2f) * scale)

    fun toImage(sx: Float, sy: Float): Pair<Float, Float> =
        ((sx - w / 2 - panX) / scale + imageW / 2f) to ((sy - h / 2 - panY) / scale + imageH / 2f)

    /** The fitted image's bounds on screen, zoom and pan included. */
    fun imageBounds(): FloatArray {
        val (l, t) = toScreen(0f, 0f)
        val (r, b) = toScreen(imageW.toFloat(), imageH.toFloat())
        return floatArrayOf(l, t, r, b)
    }

    /**
     * The view after a pinch of [zoomBy] about ([cx], [cy]) plus a move of ([dx], [dy]): the point under the fingers
     * stays under them. Zoom stays in 1..[MAX_ZOOM]; the image never leaves an empty band where it could fill the canvas.
     */
    fun transformed(cx: Float, cy: Float, zoomBy: Float, dx: Float, dy: Float): CanvasView {
        val z = (zoom * zoomBy).coerceIn(1f, MAX_ZOOM)
        val k = z / zoom
        // Keep (cx, cy) fixed: p' = c + k (p - c), in pan terms about the canvas centre.
        val px = (cx - w / 2) - k * (cx - w / 2 - panX) + dx
        val py = (cy - h / 2) - k * (cy - h / 2 - panY) + dy
        return copy(zoom = z, panX = px, panY = py).clamped()
    }

    /** Pan limited so a zoomed image keeps covering the canvas on each axis where it is larger than it. */
    fun clamped(): CanvasView {
        val sw = imageW * scale
        val sh = imageH * scale
        val mx = max(0f, (sw - w) / 2)
        val my = max(0f, (sh - h) / 2)
        return copy(panX = panX.coerceIn(-mx, mx), panY = panY.coerceIn(-my, my))
    }

    val isZoomed: Boolean get() = zoom > 1.001f

    companion object {
        const val MAX_ZOOM = 8f
    }
}

/**
 * Screen to picture for markup: the canvas view, then the bitmap's own pixels (output pixel centres are integers),
 * then the renderer's oriented-to-output map backwards, then 0..1 of the oriented image ([ow] x [oh]).
 */
class MarkMapping(private val view: CanvasView, val toOutput: Affine, val ow: Int, val oh: Int, outW: Int) {
    private val forward = toOutput
    private val inverse = toOutput.inverse()

    /** The oriented image's short side in pixels: mark sizes are fractions of it. */
    val shortSide: Int get() = minOf(ow, oh)

    /** Bitmap pixels per output pixel (1 unless the shown bitmap is a smaller proxy of the same plan). */
    private val k = view.imageW.toDouble() / outW

    fun toNormalized(sx: Float, sy: Float): Pair<Float, Float> {
        val (ix, iy) = view.toImage(sx, sy)
        val ox = ix / k - 0.5
        val oy = iy / k - 0.5
        return (inverse.x(ox, oy) / ow).toFloat() to (inverse.y(ox, oy) / oh).toFloat()
    }

    fun toScreen(nx: Float, ny: Float): Pair<Float, Float> {
        val x = nx.toDouble() * ow
        val y = ny.toDouble() * oh
        return view.toScreen(((forward.x(x, y) + 0.5) * k).toFloat(), ((forward.y(x, y) + 0.5) * k).toFloat())
    }

    /** Screen pixels per oriented pixel. */
    val screenPerOriented: Float
        get() = (kotlin.math.sqrt(kotlin.math.abs(forward.a * forward.e - forward.b * forward.d)) * k * view.scale).toFloat()

    /** Oriented pixel coordinates of a screen point (hit tests). */
    fun toOriented(sx: Float, sy: Float): Pair<Float, Float> = toNormalized(sx, sy).let { (x, y) -> x * ow to y * oh }
}
