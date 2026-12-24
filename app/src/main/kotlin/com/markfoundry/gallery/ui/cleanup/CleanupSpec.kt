package com.markfoundry.gallery.ui.cleanup

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.domain.CleanupKind

/**
 * Sizes design 5.34 to 5.36 gives the Cleanup screens that are not on the shared scales (`Spacing`, `Corners`,
 * `WellSize`), in dp, named once here so the screens use names instead of numbers.
 */
internal object CleanupSpec {
    /** Overview rows are 72 dp; their colour key is an 8 x 40 dp bar with 4 dp corners; two 44 dp previews, 3 dp apart. */
    const val OVERVIEW_ROW = 72f
    const val KEY_WIDTH = 8f
    const val KEY_HEIGHT = 40f
    const val PREVIEW = 44f

    /** The summary card's proportional bar: 14 dp high, segments 2 dp apart. */
    const val BAR_HEIGHT = 14f
    const val BAR_GAP = 2f

    /** The small wavy progress under a row that is still being checked. */
    const val CHECKING_WIDTH = 160f

    /** Set tiles are 132 dp squares with 12 dp corners (Corners.s). */
    const val SET_TILE = 132f

    /** Large files rows are 88 dp with a 72 dp thumbnail. */
    const val LARGE_ROW = 88f
    const val ROW_THUMB = 72f

    /** Selection on a photo (design 2.9): 3 dp ring, 22 dp check, 20 dp empty ring with a 2 dp stroke; pills 5 dp in. */
    const val RING = 3f
    const val CHECK = 22f
    const val EMPTY_RING = 20f
    const val EMPTY_STROKE = 2f
    const val PILL_INSET = 5f

    /** A refused tap shakes the tile this far each way. */
    const val SHAKE = 8f

    /** The compare view zooms to this on a double tap. */
    const val ZOOM = 2.5f

    val overviewRow: Dp get() = OVERVIEW_ROW.dp
    val keyWidth: Dp get() = KEY_WIDTH.dp
    val keyHeight: Dp get() = KEY_HEIGHT.dp
    val preview: Dp get() = PREVIEW.dp
    val barHeight: Dp get() = BAR_HEIGHT.dp
    val barGap: Dp get() = BAR_GAP.dp
    val checkingWidth: Dp get() = CHECKING_WIDTH.dp
    val setTile: Dp get() = SET_TILE.dp
    val largeRow: Dp get() = LARGE_ROW.dp
    val rowThumb: Dp get() = ROW_THUMB.dp
    val ring: Dp get() = RING.dp
    val check: Dp get() = CHECK.dp
    val emptyRing: Dp get() = EMPTY_RING.dp
    val emptyStroke: Dp get() = EMPTY_STROKE.dp
    val pillInset: Dp get() = PILL_INSET.dp
    val shake: Dp get() = SHAKE.dp

    /**
     * The five category colours (5.34: "primary, amber #D08A2E, tertiary, violet #6D74C9, outline; these five are the
     * only category colours in the app"). Each always sits next to its category's name.
     */
    fun colorOf(kind: CleanupKind, scheme: ColorScheme): Color = when (kind) {
        CleanupKind.DUPLICATES -> scheme.primary
        CleanupKind.SIMILAR -> Amber
        CleanupKind.SCREENSHOTS -> scheme.tertiary
        CleanupKind.LARGE -> Violet
        CleanupKind.BLURRY -> scheme.outline
    }

    private val Amber = Color(0xFFD08A2E)
    private val Violet = Color(0xFF6D74C9)
}
