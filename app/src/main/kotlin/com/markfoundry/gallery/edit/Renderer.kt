package com.markfoundry.gallery.edit

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Receives finished output rows: [count] rows of the plan's width, starting at output row [y0]. */
fun interface BandSink {
    fun rows(pixels: IntArray, y0: Int, count: Int)
}

/**
 * One edit, resolved for one source raster and one output size. Build with [Renderer.plan] or
 * [Renderer.planPreview]; the same plan type drives the on-screen preview and the saved file.
 */
class RenderPlan internal constructor(
    val width: Int,
    val height: Int,
    /** Output pixel index to raster sample position (pixel centres on integers). */
    internal val map: Affine,
    internal val adjust: Adjustments,
    internal val filter: FilterChoice,
    internal val sharpenAmount: Float,
    internal val sharpenRadius: Int,
    internal val vignette: Float,
    /** Oriented continuous pixel (EXIF applied, before the user's geometry) to output pixel index. */
    val toOutput: Affine = Affine.IDENTITY,
    internal val marks: MarkPlan? = null,
)

/**
 * The single renderer for preview and export (design risk 10: one renderer, two sizes).
 *
 * Order: geometry (EXIF orientation, flip, quarter turns, straighten + crop, bilinear sampling), then
 * colour ([ColorPlan]), then sharpen (unsharp mask whose radius scales with the output size, so a
 * preview and the full-size file look alike), then vignette (in 0..1 output coordinates), then markup
 * ([MarkPlan]: ink and text on top, never filtered).
 *
 * Rendering goes in bands of rows. Sharpen reads [RenderPlan.sharpenRadius] rows above and below each band
 * (recomputed, never stored), and every step depends only on the output position, so any band height
 * gives bit-identical pixels to a single pass.
 *
 * Memory: bandRows x width x 4 bytes without sharpen; with it, (bandRows + 2 r) x width x 16 bytes
 * (rows plus window sums) and bandRows x width x 4 for the result. Independent of the height.
 */
object Renderer {
    /**
     * Full-scale or scaled output of [state] for a [frame] read through a raster of [rasterW] x [rasterH]. Text marks
     * are drawn by [labels] (skipped when null).
     */
    fun plan(state: EditState, frame: SourceFrame, rasterW: Int, rasterH: Int, outScale: Double = 1.0, labels: LabelRasterizer? = null): RenderPlan {
        val g = GeometryMath.plan(frame, state.geometry, outScale)
        val kx = rasterW.toDouble() / frame.width
        val ky = rasterH.toDouble() / frame.height
        // Stored continuous point -> raster continuous -> raster sample index (centre = integer).
        val map = Affine.translate(-0.5, -0.5) * Affine.scale(kx, ky) * g.toStored
        val shortSide = min(g.outWidth, g.outHeight)
        val toOutput = GeometryMath.toOutput(frame, g)
        return RenderPlan(
            width = g.outWidth,
            height = g.outHeight,
            map = map,
            adjust = state.adjust,
            filter = state.filter,
            sharpenAmount = state.adjust[AdjustParam.SHARPEN] / 100f * 1.2f,
            sharpenRadius = max(1, (shortSide / SHARPEN_PX_PER_RADIUS).roundToInt()),
            vignette = state.adjust[AdjustParam.VIGNETTE] / 100f,
            toOutput = toOutput,
            marks = MarkPlan.build(state.marks, toOutput, frame.orientedWidth, frame.orientedHeight, labels),
        )
    }

    /** A plan whose output is about the raster's own resolution and no larger than [maxSide]. */
    fun planPreview(state: EditState, frame: SourceFrame, raster: Raster, maxSide: Int, labels: LabelRasterizer? = null): RenderPlan {
        val k = min(raster.width.toDouble() / frame.width, raster.height.toDouble() / frame.height)
        val (w, h) = GeometryMath.outputSize(frame, state.geometry)
        val scale = min(k, maxSide.toDouble() / max(w, h))
        return plan(state, frame, raster.width, raster.height, scale, labels)
    }

    fun render(src: Raster, plan: RenderPlan, bandRows: Int = 64): IntRaster {
        val out = IntRaster(plan.width, plan.height)
        renderBands(src, plan, bandRows) { pixels, y0, count ->
            System.arraycopy(pixels, 0, out.pixels, y0 * plan.width, count * plan.width)
        }
        return out
    }

    fun renderBands(src: Raster, plan: RenderPlan, bandRows: Int, sink: BandSink) {
        require(bandRows > 0) { "Renderer.renderBands: bandRows must be positive" }
        val w = plan.width
        val color = ColorPlan(plan.adjust, plan.filter)
        val sharpen = plan.sharpenAmount > 0f
        // Without sharpen there is no halo: lo == y0 and the work rows are the output rows.
        val r = if (sharpen) plan.sharpenRadius else 0
        val workRows = min(plan.height, bandRows + 2 * r)
        val work = IntArray(w * workRows)
        val out = if (sharpen) IntArray(w * min(plan.height, bandRows)) else work
        val sums = if (sharpen) IntArray(w * workRows * 3) else IntArray(0)
        val marks = plan.marks
        val cov = marks?.scratch(w, min(plan.height, bandRows)) ?: FloatArray(0)
        var y0 = 0
        while (y0 < plan.height) {
            val y1 = min(plan.height, y0 + bandRows)
            val lo = max(0, y0 - r)
            val hi = min(plan.height, y1 + r)
            for (y in lo until hi) sampleRow(src, plan.map, color, y, w, work, (y - lo) * w)
            if (sharpen) Sharpen.rows(work, lo, hi, y0, y1, w, plan.height, r, plan.sharpenAmount, sums, out)
            if (plan.vignette > 0f) vignette(out, y0, y1, w, plan.height, plan.vignette)
            marks?.render(out, y0, y1, w, plan.height, cov)
            sink.rows(out, y0, y1 - y0)
            y0 = y1
        }
    }

    /** One output row: map every pixel to the source, sample, colour. */
    private fun sampleRow(src: Raster, m: Affine, color: ColorPlan, y: Int, w: Int, dst: IntArray, offset: Int) {
        val fy = y.toDouble()
        var u = m.b * fy + m.c
        var v = m.e * fy + m.f
        for (x in 0 until w) {
            dst[offset + x] = color.apply(bilinear(src, u, v))
            u += m.a
            v += m.d
        }
        // Running sums drift by ~1e-12 per pixel: negligible, and identical for every band split.
    }

    internal fun bilinear(src: Raster, u: Double, v: Double): Int {
        val maxX = src.width - 1
        val maxY = src.height - 1
        val uc = if (u < 0) 0.0 else if (u > maxX) maxX.toDouble() else u
        val vc = if (v < 0) 0.0 else if (v > maxY) maxY.toDouble() else v
        val x0 = uc.toInt()
        val y0 = vc.toInt()
        val fx = uc - x0
        val fy = vc - y0
        if (fx < EXACT && fy < EXACT) return src.argb(x0, y0) or OPAQUE
        val x1 = min(x0 + 1, maxX)
        val y1 = min(y0 + 1, maxY)
        val p00 = src.argb(x0, y0)
        val p10 = src.argb(x1, y0)
        val p01 = src.argb(x0, y1)
        val p11 = src.argb(x1, y1)
        val w00 = (1 - fx) * (1 - fy)
        val w10 = fx * (1 - fy)
        val w01 = (1 - fx) * fy
        val w11 = fx * fy
        fun ch(shift: Int): Int {
            val s = ((p00 shr shift) and 0xFF) * w00 + ((p10 shr shift) and 0xFF) * w10 +
                ((p01 shr shift) and 0xFF) * w01 + ((p11 shr shift) and 0xFF) * w11
            return Pixels.clamp8((s + 0.5).toInt())
        }
        return Pixels.rgb(ch(16), ch(8), ch(0))
    }

    private fun vignette(px: IntArray, y0: Int, y1: Int, w: Int, h: Int, amount: Float) {
        for (y in y0 until y1) {
            val ny = (y + 0.5f) / h * 2 - 1
            val row = (y - y0) * w
            for (x in 0 until w) {
                val nx = (x + 0.5f) / w * 2 - 1
                val d = (nx * nx + ny * ny) / 2
                val t = ((d - 0.2f) / 0.8f).coerceIn(0f, 1f)
                val f = 1 - amount * 0.7f * t * t * (3 - 2 * t)
                val p = px[row + x]
                px[row + x] = Pixels.rgb(
                    Pixels.clamp8((Pixels.r(p) * f + 0.5f).toInt()),
                    Pixels.clamp8((Pixels.g(p) * f + 0.5f).toInt()),
                    Pixels.clamp8((Pixels.b(p) * f + 0.5f).toInt()),
                )
            }
        }
    }

    /** Output pixels (short side) per pixel of sharpen radius: 1 px on a preview, 3 on a 12 MP file. */
    const val SHARPEN_PX_PER_RADIUS = 1200.0
    private const val EXACT = 1e-9
    private const val OPAQUE = -0x1000000
}

/** Unsharp mask with a (2r+1)^2 box blur on integer sums (deterministic for any band split). */
internal object Sharpen {
    /**
     * [work] holds coloured rows [lo, hi) of a [w] x [h] output; writes sharpened rows [y0, y1) to [out]
     * (row y0 at index 0). Rows outside the image are the edge rows repeated. [hs] is scratch for the
     * horizontal window sums, at least (hi - lo) x w x 3.
     */
    fun rows(work: IntArray, lo: Int, hi: Int, y0: Int, y1: Int, w: Int, h: Int, r: Int, amount: Float, hs: IntArray, out: IntArray) {
        val n = hi - lo
        for (row in 0 until n) {
            val base = row * w
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val p = work[base + k.coerceIn(0, w - 1)]
                sr += Pixels.r(p); sg += Pixels.g(p); sb += Pixels.b(p)
            }
            for (x in 0 until w) {
                val i = (base + x) * 3
                hs[i] = sr; hs[i + 1] = sg; hs[i + 2] = sb
                val add = work[base + (x + r + 1).coerceAtMost(w - 1)]
                val sub = work[base + (x - r).coerceAtLeast(0)]
                sr += Pixels.r(add) - Pixels.r(sub)
                sg += Pixels.g(add) - Pixels.g(sub)
                sb += Pixels.b(add) - Pixels.b(sub)
            }
        }
        val area = ((2 * r + 1) * (2 * r + 1)).toFloat()
        for (y in y0 until y1) {
            for (x in 0 until w) {
                var sr = 0; var sg = 0; var sb = 0
                for (k in -r..r) {
                    val row = (y + k).coerceIn(0, h - 1) - lo
                    val i = (row * w + x) * 3
                    sr += hs[i]; sg += hs[i + 1]; sb += hs[i + 2]
                }
                val p = work[(y - lo) * w + x]
                out[(y - y0) * w + x] = Pixels.rgb(
                    unsharp(Pixels.r(p), sr / area, amount),
                    unsharp(Pixels.g(p), sg / area, amount),
                    unsharp(Pixels.b(p), sb / area, amount),
                )
            }
        }
    }

    private fun unsharp(v: Int, blur: Float, amount: Float): Int = Pixels.clamp8((v + (v - blur) * amount + 0.5f).toInt())
}
