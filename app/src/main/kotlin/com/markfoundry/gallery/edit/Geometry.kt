package com.markfoundry.gallery.edit

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** A 2D affine map (x, y) -> (a x + b y + c, d x + e y + f), in doubles so integer steps stay exact. */
data class Affine(val a: Double, val b: Double, val c: Double, val d: Double, val e: Double, val f: Double) {
    fun x(x: Double, y: Double) = a * x + b * y + c
    fun y(x: Double, y: Double) = d * x + e * y + f

    /** This after [o]: (this * o)(p) = this(o(p)). */
    operator fun times(o: Affine) = Affine(
        a * o.a + b * o.d, a * o.b + b * o.e, a * o.c + b * o.f + c,
        d * o.a + e * o.d, d * o.b + e * o.e, d * o.c + e * o.f + f,
    )

    fun inverse(): Affine {
        val det = a * e - b * d
        require(det != 0.0) { "Affine.inverse: singular" }
        val ia = e / det
        val ib = -b / det
        val id = -d / det
        val ie = a / det
        return Affine(ia, ib, -(ia * c + ib * f), id, ie, -(id * c + ie * f))
    }

    companion object {
        val IDENTITY = Affine(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        fun translate(x: Double, y: Double) = Affine(1.0, 0.0, x, 0.0, 1.0, y)
        fun scale(x: Double, y: Double) = Affine(x, 0.0, 0.0, 0.0, y, 0.0)

        /** Clockwise on screen (y points down) by [radians]. Exact for 0. */
        fun rotate(radians: Double): Affine {
            if (radians == 0.0) return IDENTITY
            val c = cos(radians)
            val s = sin(radians)
            return Affine(c, -s, 0.0, s, c, 0.0)
        }
    }
}

/** The stored image the renderer reads: its size as stored and its EXIF orientation (1..8). */
data class SourceFrame(val width: Int, val height: Int, val orientation: Int = 1) {
    init {
        require(width > 0 && height > 0) { "SourceFrame: empty size" }
    }

    val transposed: Boolean get() = orientation in 5..8
    val orientedWidth: Int get() = if (transposed) height else width
    val orientedHeight: Int get() = if (transposed) width else height
}

/** Where every output pixel comes from, for one edit at one output scale. */
class GeometryPlan(
    val outWidth: Int,
    val outHeight: Int,
    /** Output pixel index (x, y) to a continuous point of the stored image (pixel centres at +0.5). */
    val toStored: Affine,
    /** The straighten zoom that keeps the corners filled (1 when not straightened). */
    val coverScale: Double,
)

object GeometryMath {
    /** Stored to oriented coordinates for an EXIF orientation, in continuous pixel units. */
    fun exif(w: Int, h: Int, orientation: Int): Affine {
        val W = w.toDouble()
        val H = h.toDouble()
        return when (orientation) {
            2 -> Affine(-1.0, 0.0, W, 0.0, 1.0, 0.0)
            3 -> Affine(-1.0, 0.0, W, 0.0, -1.0, H)
            4 -> Affine(1.0, 0.0, 0.0, 0.0, -1.0, H)
            5 -> Affine(0.0, 1.0, 0.0, 1.0, 0.0, 0.0)
            6 -> Affine(0.0, -1.0, H, 1.0, 0.0, 0.0)
            7 -> Affine(0.0, -1.0, H, -1.0, 0.0, W)
            8 -> Affine(0.0, 1.0, 0.0, -1.0, 0.0, W)
            else -> Affine.IDENTITY
        }
    }

    /** Oriented to upright: mirror (if [flipH]) then [quarterTurns] clockwise. Returns the map and the upright size. */
    fun upright(ow: Int, oh: Int, flipH: Boolean, quarterTurns: Int): Triple<Affine, Int, Int> {
        var m = if (flipH) Affine(-1.0, 0.0, ow.toDouble(), 0.0, 1.0, 0.0) else Affine.IDENTITY
        var w = ow
        var h = oh
        repeat(((quarterTurns % 4) + 4) % 4) {
            // A clockwise quarter turn of a w x h frame: (x, y) -> (h - y, x), size becomes h x w.
            m = Affine(0.0, -1.0, h.toDouble(), 1.0, 0.0, 0.0) * m
            val t = w; w = h; h = t
        }
        return Triple(m, w, h)
    }

    /**
     * The smallest zoom (at least 1) such that a crop of [cropW] x [cropH] centred at ([cx], [cy]), with
     * the picture turned by [radians] about that centre, stays inside the [frameW] x [frameH] picture.
     */
    fun coverScale(cropW: Double, cropH: Double, cx: Double, cy: Double, frameW: Double, frameH: Double, radians: Double): Double {
        if (radians == 0.0) return 1.0
        val inv = Affine.rotate(-radians)
        var s = 1.0
        for (sx in doubleArrayOf(-0.5, 0.5)) for (sy in doubleArrayOf(-0.5, 0.5)) {
            val dx = sx * cropW
            val dy = sy * cropH
            val ex = inv.x(dx, dy)
            val ey = inv.y(dx, dy)
            if (ex > 0) s = max(s, ex / (frameW - cx)) else if (ex < 0) s = max(s, -ex / cx)
            if (ey > 0) s = max(s, ey / (frameH - cy)) else if (ey < 0) s = max(s, -ey / cy)
        }
        return s
    }

    /** Size of the upright frame for [frame] and [g]. */
    fun uprightSize(frame: SourceFrame, g: Geometry): Pair<Int, Int> {
        val (_, w, h) = upright(frame.orientedWidth, frame.orientedHeight, g.flipH, g.quarterTurns)
        return w to h
    }

    /** Output size in pixels of [g] at [outScale] (1 = full resolution). */
    fun outputSize(frame: SourceFrame, g: Geometry, outScale: Double = 1.0): Pair<Int, Int> {
        val (uw, uh) = uprightSize(frame, g)
        return max(1, (g.crop.width * uw * outScale).roundToInt()) to max(1, (g.crop.height * uh * outScale).roundToInt())
    }

    fun plan(frame: SourceFrame, g: Geometry, outScale: Double = 1.0): GeometryPlan {
        val toOriented = exif(frame.width, frame.height, frame.orientation)
        val (toUpright, uw, uh) = upright(frame.orientedWidth, frame.orientedHeight, g.flipH, g.quarterTurns)
        val crop = g.crop
        val cropW = crop.width.toDouble() * uw
        val cropH = crop.height.toDouble() * uh
        val cx = (crop.left.toDouble() + crop.right.toDouble()) / 2 * uw
        val cy = (crop.top.toDouble() + crop.bottom.toDouble()) / 2 * uh
        val (outW, outH) = outputSize(frame, g, outScale)
        val radians = Math.toRadians(g.straighten.toDouble())
        val s = coverScale(cropW, cropH, cx, cy, uw.toDouble(), uh.toDouble(), radians)
        val sx = cropW / outW
        val sy = cropH / outH
        // Output index -> crop-centred offset (pixel centres), un-straighten and un-zoom, then back to the upright frame.
        val toCrop = Affine(sx, 0.0, 0.5 * sx - cropW / 2, 0.0, sy, 0.5 * sy - cropH / 2)
        val unStraighten = Affine.translate(cx, cy) * Affine.scale(1 / s, 1 / s) * Affine.rotate(-radians)
        val storedFromUpright = (toUpright * toOriented).inverse()
        return GeometryPlan(outW, outH, storedFromUpright * unStraighten * toCrop, s)
    }

    /**
     * The crop for an aspect chip: the largest rect of that shape inside the picture, centred where the
     * current crop is (moved in if it would stick out). Free keeps [current]; Original is the whole frame.
     */
    fun aspectCrop(aspect: Aspect, uw: Int, uh: Int, current: NormRect): NormRect {
        val ratio = when (aspect) {
            Aspect.FREE -> return current
            Aspect.ORIGINAL -> return NormRect.FULL
            else -> aspect.ratio!!.toDouble()
        }
        val k = ratio * uh / uw
        val (nw, nh) = if (k <= 1) k to 1.0 else 1.0 to 1 / k
        val cx = ((current.left + current.right) / 2.0).coerceIn(nw / 2, 1 - nw / 2)
        val cy = ((current.top + current.bottom) / 2.0).coerceIn(nh / 2, 1 - nh / 2)
        return NormRect((cx - nw / 2).toFloat(), (cy - nh / 2).toFloat(), (cx + nw / 2).toFloat(), (cy + nh / 2).toFloat())
    }

    /** Grows [rect] about its centre until it is at least [minPx] x [minPx] in a [uw] x [uh] frame (5.12: 64 px). */
    fun atLeastPixels(rect: NormRect, uw: Int, uh: Int, minPx: Int = 64): NormRect {
        val minW = (minPx.toFloat() / uw).coerceAtMost(1f)
        val minH = (minPx.toFloat() / uh).coerceAtMost(1f)
        if (rect.width >= minW && rect.height >= minH) return rect
        val w = max(rect.width, minW)
        val h = max(rect.height, minH)
        val cx = ((rect.left + rect.right) / 2).coerceIn(w / 2, 1 - w / 2)
        val cy = ((rect.top + rect.bottom) / 2).coerceIn(h / 2, 1 - h / 2)
        return NormRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }

    /** Oriented continuous pixels (EXIF applied, nothing else) to output pixel indices of [plan]. */
    fun toOutput(frame: SourceFrame, plan: GeometryPlan): Affine =
        (exif(frame.width, frame.height, frame.orientation) * plan.toStored).inverse()

    /** True when every corner of [plan]'s output maps inside the stored image (no empty corners). */
    fun cornersInside(plan: GeometryPlan, frame: SourceFrame, slack: Double = 1e-6): Boolean {
        val w = plan.outWidth.toDouble()
        val h = plan.outHeight.toDouble()
        // Index -0.5 and size-0.5 are the outer edges of the corner pixels.
        for ((x, y) in listOf(-0.5 to -0.5, w - 0.5 to -0.5, -0.5 to h - 0.5, w - 0.5 to h - 0.5)) {
            val u = plan.toStored.x(x, y)
            val v = plan.toStored.y(x, y)
            if (u < -slack || v < -slack || u > frame.width + slack || v > frame.height + slack) return false
        }
        return true
    }
}
