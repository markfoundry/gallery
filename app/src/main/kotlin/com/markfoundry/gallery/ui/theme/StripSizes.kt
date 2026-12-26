package com.markfoundry.gallery.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The viewer's preview strip (12-25, owner: "preview strip for photos while going through them"). */
object StripSizes {
    /**
     * Item height; square items are as wide. Compact on purpose (owner, 12-26: "more compact, small-ish, so it can show
     * more photos"): 40 dp and a 4 dp gap give a 44 dp pitch, about 9 items across a 411 dp phone where 56 dp and 6 dp
     * gave 6. With the padding the strip is 52 dp tall, still over the 48 dp target; a tap is resolved by its position
     * (`StripMath.tapped`), so the item's own width is not the target.
     */
    val item: Dp = 40.dp
    /** 4:5 items (Looks whose tiles are tall or uncropped). */
    val itemTall: Dp = 32.dp
    val gap: Dp = 4.dp
    val padding: Dp = 6.dp
    /** The whole strip: an item and its padding above and below. */
    val strip: Dp = item + padding * 2
    /** The ring around the middle item: its stroke, and how far its centre line sits outside the item. */
    val ring: Dp = 2.dp
    val ringOutset: Dp = 2.dp
    /** The dark disc behind the play mark on video items (the mark is the badge's, `BadgeSizes.playGlyph`). */
    val glyphDisc: Dp = 16.dp
    val glyphInset: Dp = 2.dp
}
