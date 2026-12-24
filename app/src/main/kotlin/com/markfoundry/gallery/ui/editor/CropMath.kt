package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.edit.Aspect
import com.markfoundry.gallery.edit.Geometry
import com.markfoundry.gallery.edit.GeometryMath
import com.markfoundry.gallery.edit.NormRect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** An axis-aligned rectangle in screen pixels. */
data class Box(val l: Double, val t: Double, val r: Double, val b: Double) {
    val width: Double get() = r - l
    val height: Double get() = b - t
    val cx: Double get() = (l + r) / 2
    val cy: Double get() = (t + b) / 2

    fun corners(): List<Pair<Double, Double>> = listOf(l to t, r to t, r to b, l to b)

    fun lerp(to: Box, f: Double) = Box(l + (to.l - l) * f, t + (to.t - t) * f, r + (to.r - r) * f, b + (to.b - b) * f)

    companion object {
        fun centred(cx: Double, cy: Double, w: Double, h: Double) = Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }
}

/**
 * What the crop tool draws (5.12). The upright picture (flip and quarter turns applied; [u] in full-resolution pixels)
 * appears on screen at `O + K R(theta) u`, and the crop frame is [frame]. At rest the frame is the edit's crop fitted
 * into the canvas and the picture is turned by the straighten angle about the crop centre and zoomed by the engine's
 * cover scale, so what sits inside the frame is exactly what the saved copy shows.
 */
data class CropPose(val frame: Box, val k: Double, val ox: Double, val oy: Double, val theta: Double) {
    private val c = cos(theta)
    private val s = sin(theta)

    fun toScreen(ux: Double, uy: Double): Pair<Double, Double> = (ox + k * (c * ux - s * uy)) to (oy + k * (s * ux + c * uy))

    fun toUpright(px: Double, py: Double): Pair<Double, Double> {
        val dx = (px - ox) / k
        val dy = (py - oy) / k
        return (c * dx + s * dy) to (-s * dx + c * dy)
    }

    /** Between two poses with the same angle (a settle after a gesture), [f] from 0 (this) to 1 ([to]). */
    fun lerp(to: CropPose, f: Double) = CropPose(
        frame.lerp(to.frame, f), k + (to.k - k) * f, ox + (to.ox - ox) * f, oy + (to.oy - oy) * f, theta + (to.theta - theta) * f,
    )
}

enum class CropHandle(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
    TOP_LEFT(true, true, false, false), TOP(false, true, false, false), TOP_RIGHT(false, true, true, false),
    RIGHT(false, false, true, false), BOTTOM_RIGHT(false, false, true, true), BOTTOM(false, false, false, true),
    BOTTOM_LEFT(true, false, false, true), LEFT(true, false, false, false),
    ;

    val isCorner: Boolean get() = (left || right) && (top || bottom)
}

object CropMath {
    /** Smallest crop in pixels of the original (5.12). */
    const val MIN_CROP_PX = 64

    /** The pose for [g] at rest in a [w] x [h] canvas, the frame fitted inside [margin]. */
    fun rest(g: Geometry, uw: Int, uh: Int, w: Double, h: Double, margin: Double): CropPose {
        val cw = g.crop.width.toDouble() * uw
        val ch = g.crop.height.toDouble() * uh
        val cx = (g.crop.left + g.crop.right) / 2.0 * uw
        val cy = (g.crop.top + g.crop.bottom) / 2.0 * uh
        val theta = Math.toRadians(g.straighten.toDouble())
        val cover = GeometryMath.coverScale(cw, ch, cx, cy, uw.toDouble(), uh.toDouble(), theta)
        val fit = max(1e-6, min((w - 2 * margin) / cw, (h - 2 * margin) / ch))
        val frame = Box.centred(w / 2, h / 2, cw * fit, ch * fit)
        val k = fit * cover
        val ct = cos(theta)
        val st = sin(theta)
        // O = C - K R(theta) c: the crop centre lands on the canvas centre.
        return CropPose(frame, k, w / 2 - k * (ct * cx - st * cy), h / 2 - k * (st * cx + ct * cy), theta)
    }

    /** The crop the frame of [p] shows, at least [MIN_CROP_PX] on each side. */
    fun cropOf(p: CropPose, uw: Int, uh: Int): NormRect {
        val (cx, cy) = p.toUpright(p.frame.cx, p.frame.cy)
        val cw = p.frame.width / p.k
        val ch = p.frame.height / p.k
        val raw = NormRect(((cx - cw / 2) / uw).toFloat(), ((cy - ch / 2) / uh).toFloat(), ((cx + cw / 2) / uw).toFloat(), ((cy + ch / 2) / uh).toFloat())
        return GeometryMath.atLeastPixels(raw, uw, uh, MIN_CROP_PX)
    }

    /**
     * True when every frame corner shows picture, the frame is on the [w] x [h] canvas, and the crop it stands for fits
     * the photo unturned too (the edit stores the crop in the upright frame, which would otherwise trim a long thin crop
     * near an edge at a steep straighten).
     */
    fun covered(p: CropPose, uw: Int, uh: Int, w: Double, h: Double): Boolean {
        val f = p.frame
        if (f.l < -SLACK_PX || f.t < -SLACK_PX || f.r > w + SLACK_PX || f.b > h + SLACK_PX) return false
        val su = SLACK_PX / p.k
        val (cx, cy) = p.toUpright(f.cx, f.cy)
        val hw = f.width / p.k / 2
        val hh = f.height / p.k / 2
        if (cx - hw < -su || cy - hh < -su || cx + hw > uw + su || cy + hh > uh + su) return false
        return f.corners().all { (x, y) ->
            val (ux, uy) = p.toUpright(x, y)
            ux >= -su && uy >= -su && ux <= uw + su && uy <= uh + su
        }
    }

    /** Width / height the frame must keep, or null for Free. */
    fun lockedRatio(aspect: Aspect, uw: Int, uh: Int): Double? = when (aspect) {
        Aspect.FREE -> null
        Aspect.ORIGINAL -> uw.toDouble() / uh
        else -> aspect.ratio!!.toDouble()
    }

    /** The handle within [touch] pixels of ([x], [y]) on [frame], corners first; null inside or outside. */
    fun handleAt(frame: Box, x: Double, y: Double, touch: Double): CropHandle? {
        val nearL = abs(x - frame.l) <= touch
        val nearR = abs(x - frame.r) <= touch
        val nearT = abs(y - frame.t) <= touch
        val nearB = abs(y - frame.b) <= touch
        val inX = x >= frame.l - touch && x <= frame.r + touch
        val inY = y >= frame.t - touch && y <= frame.b + touch
        if (!inX || !inY) return null
        // On a small frame both edges are in reach: pick the closer one.
        val left = nearL && (!nearR || abs(x - frame.l) <= abs(x - frame.r))
        val right = nearR && !left
        val top = nearT && (!nearB || abs(y - frame.t) <= abs(y - frame.b))
        val bottom = nearB && !top
        return CropHandle.entries.firstOrNull { it.left == left && it.right == right && it.top == top && it.bottom == bottom }
    }

    /**
     * The frame after dragging [handle] by ([dx], [dy]) from [start]: the picture stays, the opposite side stays,
     * [ratio] (if any) is kept, the frame keeps at least [minPx] screen pixels and never leaves the picture or the canvas.
     */
    fun dragHandle(start: CropPose, handle: CropHandle, dx: Double, dy: Double, ratio: Double?, minPx: Double, uw: Int, uh: Int, w: Double, h: Double): CropPose {
        val min = max(minPx, MIN_CROP_PX * start.k)
        fun at(fx: Double, fy: Double): CropPose = start.copy(frame = resized(start.frame, handle, dx * fx, dy * fy, ratio, min))
        val ok = { p: CropPose -> covered(p, uw, uh, w, h) }
        if (ratio != null) return at(1.0, 1.0).takeIf(ok) ?: bisect(ok) { t -> at(t, t) }.let { at(it, it) }
        // Free: slide along a blocked edge instead of stopping both directions.
        val tx = if (ok(at(1.0, 0.0))) 1.0 else bisect(ok) { at(it, 0.0) }
        val ty = if (ok(at(tx, 1.0))) 1.0 else bisect(ok) { at(tx, it) }
        return at(tx, ty)
    }

    /** The picture moved by ([dx], [dy]) under a fixed frame, stopping where the frame would show empty space. */
    fun move(start: CropPose, dx: Double, dy: Double, uw: Int, uh: Int, w: Double, h: Double): CropPose {
        fun at(fx: Double, fy: Double) = start.copy(ox = start.ox + dx * fx, oy = start.oy + dy * fy)
        val ok = { p: CropPose -> covered(p, uw, uh, w, h) }
        val tx = if (ok(at(1.0, 0.0))) 1.0 else bisect(ok) { at(it, 0.0) }
        val ty = if (ok(at(tx, 1.0))) 1.0 else bisect(ok) { at(tx, it) }
        return at(tx, ty)
    }

    /**
     * The picture zoomed by [zoom] about the frame centre (pinch). Zooming in stops when the crop would be smaller than
     * [MIN_CROP_PX]; zooming out stops when the frame would show empty space.
     */
    fun zoom(start: CropPose, zoom: Double, uw: Int, uh: Int, w: Double, h: Double): CropPose {
        val f = start.frame
        val maxK = min(f.width, f.height) / MIN_CROP_PX
        fun at(z: Double): CropPose {
            val zz = min(z, maxK / start.k).coerceAtLeast(1e-3)
            return start.copy(k = start.k * zz, ox = f.cx + zz * (start.ox - f.cx), oy = f.cy + zz * (start.oy - f.cy))
        }
        val ok = { p: CropPose -> covered(p, uw, uh, w, h) }
        if (zoom >= 1.0 || ok(at(zoom))) return at(zoom)
        // Zooming out: find the smallest scale that still covers.
        val t = bisect(ok) { at(1.0 + (zoom - 1.0) * it) }
        return at(1.0 + (zoom - 1.0) * t)
    }

    private fun resized(f: Box, handle: CropHandle, dx: Double, dy: Double, ratio: Double?, min: Double): Box {
        var l = f.l; var t = f.t; var r = f.r; var b = f.b
        if (handle.left) l = min(l + dx, r - min)
        if (handle.right) r = max(r + dx, l + min)
        if (handle.top) t = min(t + dy, b - min)
        if (handle.bottom) b = max(b + dy, t + min)
        if (ratio == null) return Box(l, t, r, b)
        var nw = r - l
        var nh = b - t
        when {
            handle.isCorner -> {
                // Follow whichever side moved more, relative to its length.
                if (abs(nw - f.width) / f.width >= abs(nh - f.height) / f.height) nh = nw / ratio else nw = nh * ratio
            }
            handle.left || handle.right -> nh = nw / ratio
            else -> nw = nh * ratio
        }
        if (nw < min) { nw = min; nh = nw / ratio }
        if (nh < min) { nh = min; nw = nh * ratio }
        // Anchor the side (or corner) opposite the handle; an edge handle keeps the other axis centred.
        val nl = when { handle.left -> f.r - nw; handle.right -> f.l; else -> f.cx - nw / 2 }
        val nt = when { handle.top -> f.b - nh; handle.bottom -> f.t; else -> f.cy - nh / 2 }
        return Box(nl, nt, nl + nw, nt + nh)
    }

    /** The largest t in [0, 1] for which [ok] holds for [pose] (t = 0 is the gesture's start, which holds). */
    private inline fun bisect(ok: (CropPose) -> Boolean, pose: (Double) -> CropPose): Double {
        var lo = 0.0
        var hi = 1.0
        repeat(BISECT_STEPS) {
            val mid = (lo + hi) / 2
            if (ok(pose(mid))) lo = mid else hi = mid
        }
        return lo
    }

    private const val BISECT_STEPS = 24
    private const val SLACK_PX = 0.5
}
