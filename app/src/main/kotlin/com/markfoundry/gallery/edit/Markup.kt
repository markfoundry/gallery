package com.markfoundry.gallery.edit

import java.util.Base64
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Markup tools that leave ink (5.15). Text is a [TextMark]; the eraser removes marks with [EditOp.Erase]. */
enum class InkTool { PEN, HIGHLIGHTER }

/**
 * Something drawn on top of the photo. Marks are attached to the picture, not to the screen: positions are in 0..1 of
 * the EXIF-oriented image (before the user's flip, turns, straighten and crop), so a mark stays on the thing it was
 * drawn on when the photo is cropped or rotated later. Sizes are fractions of that image's short side, so the preview
 * and the full-size file look the same ([Markup.UNIT] is the "px" the width slider counts).
 */
sealed interface Mark {
    val id: Int
}

/**
 * A freehand line. [points] are x, y pairs; [pressure] (optional, one per point) multiplies the width (stylus).
 * Points are snapped to the [PointCodec] grid on construction, so a stroke survives JSON unchanged.
 */
class Stroke(
    override val id: Int,
    val tool: InkTool,
    color: Int,
    width: Float,
    points: FloatArray,
    pressure: FloatArray? = null,
) : Mark {
    val color: Int = color or OPAQUE
    val width: Float = width.coerceIn(Markup.MIN_WIDTH, Markup.MAX_WIDTH)
    val points: FloatArray = PointCodec.quantize(points)
    val pressure: FloatArray? = pressure?.takeIf { it.size * 2 == points.size }?.let(PointCodec::quantizePressure)

    init {
        require(points.size >= 2 && points.size % 2 == 0) { "Stroke: need x, y pairs, got ${points.size} values" }
    }

    val pointCount: Int get() = points.size / 2

    override fun equals(other: Any?) = other is Stroke && other.id == id && other.tool == tool && other.color == color &&
        other.width == width && other.points.contentEquals(points) && other.pressure.contentEquals(pressure)

    override fun hashCode(): Int = ((id * 31 + tool.hashCode()) * 31 + color) * 31 + points.contentHashCode()

    override fun toString() = "Stroke(id=$id, $tool, ${pointCount} points)"

    private companion object {
        const val OPAQUE = -0x1000000
    }
}

/**
 * A text label centred at ([x], [y]). [size] is the font size as a fraction of the short side; [angle] (degrees,
 * clockwise) turns it in the oriented image, chosen when it is placed so it reads level in that view
 * ([Markup.levelAngle]). [filled] draws it on a pill of [color] instead of in [color].
 */
data class TextMark(
    override val id: Int,
    val text: String,
    val x: Float,
    val y: Float,
    val size: Float = Markup.DEFAULT_TEXT_SIZE,
    val color: Int = -1,
    val filled: Boolean = false,
    val angle: Float = 0f,
) : Mark

/** One label drawn by a [LabelRasterizer]: ARGB pixels (not premultiplied), text centred, drawn at [fontPx]. */
class LabelImage(val raster: IntRaster, val fontPx: Float)

/**
 * Draws text labels for the renderer. The engine stays free of Android, so the app passes the platform's text
 * drawing in (`TextLabels`) and tests pass a fake. Returns null when there is nothing to draw. [maxPixels] caps the
 * label's size (the renderer scales a smaller label up), which keeps a big label on a 50 MP photo in budget.
 */
fun interface LabelRasterizer {
    fun rasterize(mark: TextMark, fontPx: Float, maxPixels: Int): LabelImage?
}

object Markup {
    /** The width slider's "px": a thousandth of the photo's short side. */
    const val UNIT = 1f / 1000f
    const val MIN_WIDTH = 1 * UNIT
    const val MAX_WIDTH = 60 * UNIT
    const val DEFAULT_TEXT_SIZE = 0.06f
    const val MIN_TEXT_SIZE = 0.015f
    const val MAX_TEXT_SIZE = 0.4f

    /** Highlighter ink is 40% opaque (5.15). */
    const val HIGHLIGHTER_ALPHA = 0.4f

    /** The next free mark id after everything [ops] ever created (undone ops included, so ids never repeat). */
    fun nextId(ops: List<EditOp>): Int = 1 + (ops.maxOfOrNull { op ->
        when (op) {
            is EditOp.Draw -> op.stroke.id
            is EditOp.PutText -> op.text.id
            else -> 0
        }
    } ?: 0)

    /**
     * The angle a [TextMark] needs to read level on screen in a view whose oriented-to-output map is [toOutput].
     * The renderer never mirrors glyphs, so the answer is the same with or without a flip.
     */
    fun levelAngle(toOutput: Affine): Float {
        val det = toOutput.a * toOutput.e - toOutput.b * toOutput.d
        return if (det >= 0) {
            -Math.toDegrees(atan2(toOutput.d, toOutput.a)).toFloat()
        } else {
            Math.toDegrees(atan2(-toOutput.d, -toOutput.a)).toFloat()
        }
    }

    /**
     * Label pixel offset (from the label's centre) to output pixels, for a label drawn at [fontPx] whose mark is
     * [size] of the short side. A flipped photo flips where the label sits, never the glyphs.
     */
    internal fun labelLinear(toOutput: Affine, angleDeg: Float, outPerLabelPx: Double): Affine {
        val lin = Affine(toOutput.a, toOutput.b, 0.0, toOutput.d, toOutput.e, 0.0)
        val k = 1 / sqrt(abs(lin.a * lin.e - lin.b * lin.d))
        val rot = Affine.rotate(Math.toRadians(angleDeg.toDouble()))
        val unflip = if (lin.a * lin.e - lin.b * lin.d < 0) Affine(-1.0, 0.0, 0.0, 0.0, 1.0, 0.0) else Affine.IDENTITY
        // Normalise the view's scale out of the linear part: the label is already drawn at its output size.
        return Affine.scale(k * outPerLabelPx, k * outPerLabelPx) * lin * rot * unflip
    }

    /**
     * The topmost mark within [radiusPx] of oriented pixel ([x], [y]) in a [ow] x [oh] image, or null. Text hits its
     * box: [textHalf] gives a label's half width and height in oriented pixels (null skips it).
     */
    fun hit(marks: List<Mark>, x: Float, y: Float, ow: Int, oh: Int, radiusPx: Float, textHalf: (TextMark) -> Pair<Float, Float>?): Int? {
        val short = min(ow, oh).toFloat()
        for (m in marks.asReversed()) {
            when (m) {
                is Stroke -> if (Ink.distance(m, x, y, ow, oh) <= m.width * short / 2 + radiusPx) return m.id
                is TextMark -> {
                    val (hw, hh) = textHalf(m) ?: continue
                    val dx = x - m.x * ow
                    val dy = y - m.y * oh
                    val r = Math.toRadians(-m.angle.toDouble())
                    val lx = dx * cos(r) - dy * sin(r)
                    val ly = dx * sin(r) + dy * cos(r)
                    if (abs(lx) <= hw + radiusPx && abs(ly) <= hh + radiusPx) return m.id
                }
            }
        }
        return null
    }
}

/** Stroke geometry helpers (oriented pixel units). */
object Ink {
    /** Distance from oriented pixel ([x], [y]) to the centre line of [s] in a [ow] x [oh] image. */
    fun distance(s: Stroke, x: Float, y: Float, ow: Int, oh: Int): Float {
        val p = s.points
        if (s.pointCount == 1) return hypot(x - p[0] * ow, y - p[1] * oh)
        var best = Float.MAX_VALUE
        for (i in 0 until s.pointCount - 1) {
            val d = segmentDistance(x, y, p[2 * i] * ow, p[2 * i + 1] * oh, p[2 * i + 2] * ow, p[2 * i + 3] * oh)
            if (d < best) best = d
        }
        return best
    }

    internal fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /**
     * Ramer-Douglas-Peucker in oriented pixels: drops points closer than [tolerancePx] to the line through their
     * neighbours, so a long stroke stores a few dozen points instead of one per input event. Pressure follows its points.
     */
    fun simplify(points: FloatArray, pressure: FloatArray?, ow: Int, oh: Int, tolerancePx: Float): Pair<FloatArray, FloatArray?> {
        val n = points.size / 2
        if (n <= 2) return points to pressure
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to n - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var worst = -1f
            var at = -1
            for (i in a + 1 until b) {
                val d = segmentDistance(
                    points[2 * i] * ow, points[2 * i + 1] * oh,
                    points[2 * a] * ow, points[2 * a + 1] * oh, points[2 * b] * ow, points[2 * b + 1] * oh,
                )
                // Pressure changes matter too: keep a point whose width differs a lot from the straight-line guess.
                val wobble = if (pressure == null) 0f else abs(pressure[i] - (pressure[a] + (pressure[b] - pressure[a]) * (i - a).toFloat() / (b - a))) * 4 * tolerancePx
                val score = max(d, wobble)
                if (score > worst) { worst = score; at = i }
            }
            if (at >= 0 && worst > tolerancePx) {
                keep[at] = true
                stack.addLast(a to at)
                stack.addLast(at to b)
            }
        }
        val idx = (0 until n).filter { keep[it] }
        val pts = FloatArray(idx.size * 2) { k -> points[2 * idx[k / 2] + k % 2] }
        return pts to pressure?.let { pr -> FloatArray(idx.size) { pr[idx[it]] } }
    }

    private fun hypot(x: Float, y: Float) = sqrt(x * x + y * y)
}

/**
 * Compact, exact storage for stroke points: each coordinate is snapped to 65,536 steps over -0.25..1.25 (a stroke may
 * leave the picture and come back), about 0.2 px on a 50 MP photo, and stored as base64 of 16-bit values. Pressure
 * uses 256 steps of 0.01.
 */
object PointCodec {
    private const val LO = -0.25f
    private const val SPAN = 1.5f
    private const val STEPS = 65535
    private const val PRESSURE_STEP = 0.01f

    private fun q(v: Float): Int = ((v.coerceIn(LO, LO + SPAN) - LO) / SPAN * STEPS).roundToInt()
    private fun dq(q: Int): Float = q.toFloat() / STEPS * SPAN + LO

    fun quantize(points: FloatArray): FloatArray = FloatArray(points.size) { dq(q(points[it])) }

    fun quantizePressure(p: FloatArray): FloatArray = FloatArray(p.size) { (p[it] / PRESSURE_STEP).roundToInt().coerceIn(1, 255) * PRESSURE_STEP }

    fun encode(points: FloatArray): String {
        val bytes = ByteArray(points.size * 2)
        for (i in points.indices) {
            val v = q(points[i])
            bytes[2 * i] = (v shr 8).toByte()
            bytes[2 * i + 1] = v.toByte()
        }
        return Base64.getEncoder().encodeToString(bytes)
    }

    /** Null for anything that is not a whole number of x, y pairs. */
    fun decode(text: String): FloatArray? {
        val bytes = try {
            Base64.getDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty() || bytes.size % 4 != 0) return null
        return FloatArray(bytes.size / 2) { i -> dq(((bytes[2 * i].toInt() and 0xFF) shl 8) or (bytes[2 * i + 1].toInt() and 0xFF)) }
    }

    fun encodePressure(p: FloatArray): String =
        Base64.getEncoder().encodeToString(ByteArray(p.size) { (p[it] / PRESSURE_STEP).roundToInt().coerceIn(1, 255).toByte() })

    fun decodePressure(text: String): FloatArray? = try {
        Base64.getDecoder().decode(text).let { b -> FloatArray(b.size) { (b[it].toInt() and 0xFF) * PRESSURE_STEP } }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * The marks of one render, in output pixels. Drawn after colour, sharpen and vignette (markup sits on top and is never
 * filtered), one band at a time: every pixel depends only on its own position, so any band height gives the same
 * pixels, and work is limited to the parts of each mark that cross the band.
 *
 * Ink is a chain of anti-aliased capsules; each stroke's coverage is the maximum over its segments (so a highlighter
 * crossing itself does not get darker), then blended once at the stroke's opacity. Labels are sampled bilinearly
 * from their own small raster (premultiplied), so they rotate with the photo without being re-drawn.
 */
internal class MarkPlan private constructor(private val items: List<Item>) {
    private sealed class Item(val x0: Float, val y0: Float, val x1: Float, val y1: Float)

    private class InkItem(
        val xs: FloatArray, val ys: FloatArray, val rs: FloatArray, val color: Int, val alpha: Float, val butt: Boolean,
        x0: Float, y0: Float, x1: Float, y1: Float,
    ) : Item(x0, y0, x1, y1)

    private class LabelItem(
        val px: IntArray, val lw: Int, val lh: Int, val toLabel: Affine,
        x0: Float, y0: Float, x1: Float, y1: Float,
    ) : Item(x0, y0, x1, y1)

    val isEmpty: Boolean get() = items.isEmpty()

    /** Coverage scratch for [render]: one float per pixel of a band. */
    fun scratch(width: Int, bandRows: Int): FloatArray = if (items.any { it is InkItem }) FloatArray(width * bandRows) else FloatArray(0)

    /** Draws onto output rows [y0, y1) of a [w] x [h] output held in [px] (row y0 at index 0). */
    fun render(px: IntArray, y0: Int, y1: Int, w: Int, h: Int, cov: FloatArray) {
        for (item in items) {
            if (item.y1 < y0 || item.y0 >= y1 || item.x1 < 0 || item.x0 >= w) continue
            val rx0 = max(0, floor(item.x0).toInt())
            val rx1 = min(w - 1, ceil(item.x1).toInt())
            val ry0 = max(y0, floor(item.y0).toInt())
            val ry1 = min(min(y1, h) - 1, ceil(item.y1).toInt())
            if (rx0 > rx1 || ry0 > ry1) continue
            when (item) {
                is InkItem -> ink(item, px, y0, w, rx0, rx1, ry0, ry1, cov)
                is LabelItem -> label(item, px, y0, w, rx0, rx1, ry0, ry1)
            }
        }
    }

    private fun ink(s: InkItem, px: IntArray, y0: Int, w: Int, rx0: Int, rx1: Int, ry0: Int, ry1: Int, cov: FloatArray) {
        for (y in ry0..ry1) java.util.Arrays.fill(cov, (y - y0) * w + rx0, (y - y0) * w + rx1 + 1, 0f)
        val n = s.xs.size
        if (n == 1) {
            capsule(s, 0, 0, false, false, y0, w, rx0, rx1, ry0, ry1, cov)
        } else {
            for (i in 0 until n - 1) capsule(s, i, i + 1, s.butt && i == 0, s.butt && i == n - 2, y0, w, rx0, rx1, ry0, ry1, cov)
        }
        val cr = Pixels.r(s.color)
        val cg = Pixels.g(s.color)
        val cb = Pixels.b(s.color)
        for (y in ry0..ry1) {
            val row = (y - y0) * w
            for (x in rx0..rx1) {
                val c = cov[row + x]
                if (c <= 0f) continue
                val a = c * s.alpha
                val p = px[row + x]
                px[row + x] = Pixels.rgb(mix(Pixels.r(p), cr, a), mix(Pixels.g(p), cg, a), mix(Pixels.b(p), cb, a))
            }
        }
    }

    /** Max-accumulates the coverage of the capsule from point [i] to [j] (a dot when i == j) into [cov]. */
    private fun capsule(s: InkItem, i: Int, j: Int, buttStart: Boolean, buttEnd: Boolean, y0: Int, w: Int, rx0: Int, rx1: Int, ry0: Int, ry1: Int, cov: FloatArray) {
        val ax = s.xs[i]; val ay = s.ys[i]; val ar = s.rs[i]
        val bx = s.xs[j]; val by = s.ys[j]; val br = s.rs[j]
        val pad = max(ar, br) + 1f
        val sx0 = max(rx0, floor(min(ax, bx) - pad).toInt())
        val sx1 = min(rx1, ceil(max(ax, bx) + pad).toInt())
        val sy0 = max(ry0, floor(min(ay, by) - pad).toInt())
        val sy1 = min(ry1, ceil(max(ay, by) + pad).toInt())
        if (sx0 > sx1 || sy0 > sy1) return
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val len = sqrt(len2)
        for (y in sy0..sy1) {
            val row = (y - y0) * w
            val py = y - ay
            for (x in sx0..sx1) {
                val pxr = x - ax
                val raw = if (len2 <= 1e-6f) 0f else (pxr * dx + py * dy) / len2
                val t = raw.coerceIn(0f, 1f)
                val cx = pxr - t * dx
                val cy = py - t * dy
                var d = sqrt(cx * cx + cy * cy)
                var cap = 1f
                if ((buttStart && raw < 0f) || (buttEnd && raw > 1f)) {
                    // Flat end: measure across the line, and fade out half a pixel past the end point.
                    d = if (len <= 1e-3f) d else abs(pxr * dy - py * dx) / len
                    val past = if (raw < 0f) -raw * len else (raw - 1f) * len
                    cap = (0.5f - past).coerceIn(0f, 1f)
                }
                val r = ar + (br - ar) * t
                val c = (r + 0.5f - d).coerceIn(0f, 1f) * cap
                if (c > cov[row + x]) cov[row + x] = c
            }
        }
    }

    private fun label(l: LabelItem, px: IntArray, y0: Int, w: Int, rx0: Int, rx1: Int, ry0: Int, ry1: Int) {
        val m = l.toLabel
        for (y in ry0..ry1) {
            val row = (y - y0) * w
            for (x in rx0..rx1) {
                // Label continuous coordinates have pixel centres at +0.5.
                val u = m.x(x.toDouble(), y.toDouble()) - 0.5
                val v = m.y(x.toDouble(), y.toDouble()) - 0.5
                if (u <= -1 || v <= -1 || u >= l.lw || v >= l.lh) continue
                val s = sample(l, u, v)
                val a = s ushr 24
                if (a == 0) continue
                val p = px[row + x]
                val inv = 255 - a
                px[row + x] = Pixels.rgb(
                    Pixels.clamp8(Pixels.r(s) + (Pixels.r(p) * inv + 127) / 255),
                    Pixels.clamp8(Pixels.g(s) + (Pixels.g(p) * inv + 127) / 255),
                    Pixels.clamp8(Pixels.b(s) + (Pixels.b(p) * inv + 127) / 255),
                )
            }
        }
    }

    /** Bilinear on premultiplied ARGB, transparent outside the label. */
    private fun sample(l: LabelItem, u: Double, v: Double): Int {
        val x0 = floor(u).toInt()
        val y0 = floor(v).toInt()
        val fx = u - x0
        val fy = v - y0
        fun at(x: Int, y: Int): Int = if (x < 0 || y < 0 || x >= l.lw || y >= l.lh) 0 else l.px[y * l.lw + x]
        val p00 = at(x0, y0)
        val p10 = at(x0 + 1, y0)
        val p01 = at(x0, y0 + 1)
        val p11 = at(x0 + 1, y0 + 1)
        fun ch(shift: Int): Int {
            val s = ((p00 ushr shift) and 0xFF) * (1 - fx) * (1 - fy) + ((p10 ushr shift) and 0xFF) * fx * (1 - fy) +
                ((p01 ushr shift) and 0xFF) * (1 - fx) * fy + ((p11 ushr shift) and 0xFF) * fx * fy
            return Pixels.clamp8((s + 0.5).toInt())
        }
        return Pixels.argb(ch(24), ch(16), ch(8), ch(0))
    }

    private fun mix(a: Int, b: Int, t: Float): Int = Pixels.clamp8((a + (b - a) * t + 0.5f).toInt())

    companion object {
        /** All labels of one render share this many pixels (8 MB), so text cannot break the save's memory bound. */
        const val LABEL_PIXEL_BUDGET = 2_000_000

        /**
         * [toOutput] maps oriented continuous pixels to output pixel indices for an [ow] x [oh] oriented image. Text is
         * skipped when [labels] is null.
         */
        fun build(marks: List<Mark>, toOutput: Affine, ow: Int, oh: Int, labels: LabelRasterizer?): MarkPlan? {
            if (marks.isEmpty()) return null
            val short = min(ow, oh).toDouble()
            val scale = sqrt(abs(toOutput.a * toOutput.e - toOutput.b * toOutput.d))
            val texts = marks.count { it is TextMark }
            val items = ArrayList<Item>(marks.size)
            for (m in marks) {
                when (m) {
                    is Stroke -> items += ink(m, toOutput, ow, oh, (m.width * short * scale / 2).toFloat())
                    is TextMark -> if (labels != null && m.text.isNotBlank()) {
                        label(m, toOutput, ow, oh, (m.size * short * scale).toFloat(), labels, LABEL_PIXEL_BUDGET / texts)?.let(items::add)
                    }
                }
            }
            return MarkPlan(items).takeUnless { it.isEmpty }
        }

        private fun ink(s: Stroke, m: Affine, ow: Int, oh: Int, radius: Float): InkItem {
            val n = s.pointCount
            val xs = FloatArray(n)
            val ys = FloatArray(n)
            val rs = FloatArray(n)
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (i in 0 until n) {
                val ox = s.points[2 * i].toDouble() * ow
                val oy = s.points[2 * i + 1].toDouble() * oh
                xs[i] = m.x(ox, oy).toFloat()
                ys[i] = m.y(ox, oy).toFloat()
                // Never thinner than a hairline, so a fine pen on a small preview still shows.
                rs[i] = max(0.35f, radius * (s.pressure?.get(i) ?: 1f))
                x0 = min(x0, xs[i] - rs[i] - 1); x1 = max(x1, xs[i] + rs[i] + 1)
                y0 = min(y0, ys[i] - rs[i] - 1); y1 = max(y1, ys[i] + rs[i] + 1)
            }
            val alpha = if (s.tool == InkTool.HIGHLIGHTER) Markup.HIGHLIGHTER_ALPHA else 1f
            return InkItem(xs, ys, rs, s.color, alpha, s.tool == InkTool.HIGHLIGHTER, x0, y0, x1, y1)
        }

        private fun label(t: TextMark, m: Affine, ow: Int, oh: Int, fontPx: Float, labels: LabelRasterizer, maxPixels: Int): LabelItem? {
            if (fontPx < 0.5f) return null
            val img = labels.rasterize(t, fontPx, maxPixels) ?: return null
            val r = img.raster
            // In place: the label's own pixels are the only copy held.
            val px = r.pixels
            for (i in 0 until r.width * r.height) px[i] = premultiply(px[i])
            val cx = m.x(t.x.toDouble() * ow, t.y.toDouble() * oh)
            val cy = m.y(t.x.toDouble() * ow, t.y.toDouble() * oh)
            // Label pixel (centre-relative) -> output pixel.
            val lin = Markup.labelLinear(m, t.angle, fontPx.toDouble() / img.fontPx)
            val forward = Affine.translate(cx, cy) * lin * Affine.translate(-r.width / 2.0, -r.height / 2.0)
            var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
            for ((u, v) in listOf(0.0 to 0.0, r.width.toDouble() to 0.0, 0.0 to r.height.toDouble(), r.width.toDouble() to r.height.toDouble())) {
                val x = forward.x(u, v); val y = forward.y(u, v)
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
            }
            return LabelItem(px, r.width, r.height, forward.inverse(), x0.toFloat() - 1, y0.toFloat() - 1, x1.toFloat() + 1, y1.toFloat() + 1)
        }

        private fun premultiply(p: Int): Int {
            val a = Pixels.a(p)
            if (a == 255) return p
            if (a == 0) return 0
            return Pixels.argb(a, (Pixels.r(p) * a + 127) / 255, (Pixels.g(p) * a + 127) / 255, (Pixels.b(p) * a + 127) / 255)
        }
    }
}
