package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.ui.components.GridGeometry
import com.markfoundry.gallery.ui.components.GridMath
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The preview strip's geometry as plain arithmetic (PreviewStrip.kt). Every item has the same width, so a position in
 * the list is one number: item index plus the share of a [pitch] scrolled past it. The list's sides are padded by
 * [sidePadding], so the item at the list's scroll position is the one in the middle of the strip, under the ring.
 */
internal object StripMath {
    /** Items closer than this to the current page animate the pager there; farther ones snap. */
    const val NEAR = 3

    /** Moving this many items between two frames is a fling: the strip's own thumbnails wait until it slows. */
    const val FAST_ITEMS_PER_FRAME = 3

    /** A LazyRow scroll position: the first item and the pixels scrolled past its start. */
    data class Scroll(val index: Int, val offset: Int)

    fun pitch(itemPx: Int, gapPx: Int): Int = (itemPx + gapPx).coerceAtLeast(1)

    /** Start and end padding that let the first and the last item sit in the middle of a [widthPx] strip. */
    fun sidePadding(widthPx: Int, itemPx: Int): Int = ((widthPx - itemPx) / 2).coerceAtLeast(0)

    /** The item under the ring for the list's scroll position. */
    fun centred(firstIndex: Int, firstOffset: Int, pitchPx: Int, count: Int): Int {
        if (count <= 0) return 0
        val next = if (firstOffset * 2 >= pitchPx) 1 else 0
        return (firstIndex + next).coerceIn(0, count - 1)
    }

    /** The scroll that puts the pager's [position] (page plus offset fraction) under the ring. */
    fun scrollFor(position: Float, pitchPx: Int, count: Int): Scroll {
        if (count <= 0) return Scroll(0, 0)
        val p = position.coerceIn(0f, (count - 1).toFloat())
        val index = floor(p).toInt()
        return Scroll(index, ((p - index) * pitchPx).roundToInt())
    }

    /**
     * The pixels from the list's scroll ([firstIndex], [firstOffset]) to [target] when that is less than one [pitchPx]
     * (a frame of a swipe), else null (a jump). A step only moves the laid-out items; a jump measures the list again.
     */
    fun followStep(target: Scroll, firstIndex: Int, firstOffset: Int, pitchPx: Int): Int? {
        val step = (target.index - firstIndex).toLong() * pitchPx + target.offset - firstOffset
        return step.toInt().takeIf { abs(step) < pitchPx }
    }

    /** The item under a tap at [x] (strip pixels), or null for the empty sides past the first and last item. */
    fun tapped(x: Float, widthPx: Int, itemPx: Int, firstIndex: Int, firstOffset: Int, pitchPx: Int, count: Int): Int? {
        val middle = sidePadding(widthPx, itemPx) + itemPx / 2f
        val at = firstIndex + firstOffset.toFloat() / pitchPx + (x - middle) / pitchPx
        return at.roundToInt().takeIf { it in 0 until count }
    }

    /** A tap on a near item animates the pager there (design: "animate when close"); far ones and reduced motion snap. */
    fun animatesJump(from: Int, to: Int, reduced: Boolean): Boolean = !reduced && abs(to - from) in 1..NEAR

    /**
     * The thumbnail size the grid asks for in this window (`MediaGrid`: `GridMath.thumbBucket` of the larger of the
     * cell's width and height), so the strip finds the grid's thumbnails in memory under the same key instead of
     * decoding its own.
     */
    fun gridBucket(widthPx: Int, columns: Int, gapPx: Int, edgePx: Int, aspect: Float): Int {
        val cell = GridGeometry.cellPx((widthPx - edgePx * 2).coerceAtLeast(1), columns.coerceAtLeast(1), gapPx)
        val tile = (cell / aspect.coerceIn(0.25f, 4f)).roundToInt()
        return GridMath.thumbBucket(max(cell, tile))
    }

    fun flinging(indexDelta: Int): Boolean = abs(indexDelta) >= FAST_ITEMS_PER_FRAME
}

internal object StripText {
    /** The strip's one TalkBack line: "Photo 12 of 340". */
    fun position(index: Int, count: Int, isVideo: Boolean, locale: Locale = Locale.getDefault()): String {
        val n = NumberFormat.getIntegerInstance(locale)
        return "${if (isVideo) "Video" else "Photo"} ${n.format(index + 1)} of ${n.format(count)}"
    }
}

/**
 * Who leads while the strip is dragged (PreviewStrip.kt). From [begin] to [end] the strip leads: the big area
 * [preview]s the centred item from its thumbnail and the pager holds still, so no full-size picture is decoded for the
 * items the finger passes. The pager lands on the centred item after [restMs] on it ([rested]) or when the strip
 * stops ([end]), as the grid's fast scroller rests before it loads.
 */
internal class StripScrub(private val restMs: Long = REST_MS) {
    var driving = false
        private set
    private var centred = -1
    private var since = 0L

    fun begin(page: Int, nowMs: Long) {
        driving = true
        centred = page
        since = nowMs
    }

    fun move(index: Int, nowMs: Long) {
        if (index == centred) return
        centred = index
        since = nowMs
    }

    /** The page to land on now that the strip has rested on one item, or null to hold. */
    fun rested(page: Int, nowMs: Long): Int? = centred.takeIf { driving && it >= 0 && it != page && nowMs - since >= restMs }

    /** The strip stopped (finger up, snap done): the page to land on, or null when the pager is there already. */
    fun end(page: Int): Int? {
        driving = false
        return centred.takeIf { it >= 0 && it != page }
    }

    /** The item the big area shows while the strip leads, until the pager is on it. */
    fun preview(page: Int): Int? = centred.takeIf { driving && it >= 0 && it != page }

    companion object {
        /** As the fast scroller's pause before it loads the page under the thumb. */
        const val REST_MS = 150L
    }
}
