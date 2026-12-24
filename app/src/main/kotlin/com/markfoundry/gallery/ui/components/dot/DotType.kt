package com.markfoundry.gallery.ui.components.dot

import androidx.compose.ui.unit.Density
import kotlin.math.min

/**
 * A dot pitch in sp (DESIGN-DOT 3.2): the distance between dot centres, so the phone's font scale and the app's text
 * size apply. The combined scale is capped at [MAX_SCALE]; above it (or with bold text) dot text falls back to mono
 * text instead (risk 2), see [DotText].
 */
@JvmInline
value class DotPitch(val sp: Float) {
    /** The pitch in pixels at [density] (font scale capped). */
    fun px(density: Density): Float = sp * density.density * min(density.fontScale, MAX_SCALE)

    /** Cap height in pixels: seven rows. */
    fun heightPx(density: Density): Float = px(density) * DotFont.ROWS

    companion object {
        const val MAX_SCALE = 1.5f
    }
}

/** The dot type tokens of DESIGN-DOT 3.2. */
object DotType {
    /** 42 sp caps: the Cleanup total, vault counters, the onboarding number. Replaces displaySmall. */
    val hero = DotPitch(6f)
    /** 28 sp caps: tab titles (PHOTOS, LIBRARY), the selection count. Replaces headlineMedium. */
    val title = DotPitch(4f)
    /** 21 sp caps: date headers, section titles (ALBUMS), empty-state titles. */
    val header = DotPitch(3f)
    /** 17.5 sp caps: the scroller bubble, counts in list rows, the look preview. */
    val small = DotPitch(2.5f)
    /** Below this the dots are too small to read: a string that does not fit even here becomes text. */
    val min = DotPitch(2f)
    /** Unlit "ghost" dots are drawn only at this pitch or more. */
    val ghostMin = DotPitch(5f)

    /** Dot text is for short display strings only (DESIGN-DOT 3.2). */
    const val MAX_CHARS = 16
}
