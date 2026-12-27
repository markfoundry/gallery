package com.markfoundry.gallery.ui.settings

/**
 * The sums behind the settings controls that scroll sideways when they do not fit (the segmented control and the strip of
 * Look previews). Units are whole pixels; no Compose here, so the rules are unit tested.
 */
internal object StripLayout {
    /**
     * Where a strip scrolled to [scroll] (pixels from its start) must move so that the item at [start] and [size] shows whole
     * in a window [viewport] wide: the same offset when it already does, the least movement otherwise. An item wider than
     * the window lines up its start. The result stays inside 0..[max], the strip's furthest scroll.
     */
    fun scrollTarget(scroll: Int, viewport: Int, start: Int, size: Int, max: Int): Int {
        val goal = when {
            size >= viewport || start < scroll -> start
            start + size > scroll + viewport -> start + size - viewport
            else -> scroll
        }
        return goal.coerceIn(0, max.coerceAtLeast(0))
    }

    /**
     * Where a child that layout put [xFromLeft] from the left edge of a strip [contentWidth] wide starts when counted from the strip's
     * START edge: the same in left-to-right text, mirrored in right-to-left, where the strip scrolls from the right and a mirrored
     * offset places a thumb from the right. A scroll position and a thumb offset both count from the start.
     */
    fun fromStart(xFromLeft: Int, size: Int, contentWidth: Int, rtl: Boolean): Int = if (rtl) contentWidth - xFromLeft - size else xFromLeft

    /**
     * The width of each Look preview. Null: the equal shares of [availablePx] ([count] previews, [gapPx] apart) are wide enough
     * for the widest label, [widestLabelPx], so the strip keeps filling the card. A number: the previews are that wide (the
     * label's width) and the strip scrolls sideways, so a Look name is read whole at large text, never cut to a stub.
     */
    fun lookTileWidth(availablePx: Int, gapPx: Int, count: Int, widestLabelPx: Int): Int? {
        if (count <= 0) return null
        val share = (availablePx - gapPx * (count - 1)) / count
        return if (widestLabelPx <= share) null else widestLabelPx
    }
}
