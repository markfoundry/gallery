package com.markfoundry.gallery.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The viewer's preview strip (12-25, owner: "preview strip for photos while going through them"). */
object StripSizes {
    /** Item height; square items are as wide. With the padding the strip is 72 dp tall, over the 48 dp target. */
    val item: Dp = 56.dp
    /** 4:5 items (Looks whose tiles are tall or uncropped). */
    val itemTall: Dp = 45.dp
    val gap: Dp = 6.dp
    val padding: Dp = 8.dp
    /** The whole strip: an item and its padding above and below. */
    val strip: Dp = item + padding * 2
    /** The ring around the middle item: its stroke, and how far its centre line sits outside the item. */
    val ring: Dp = 2.dp
    val ringOutset: Dp = 2.dp
    /** The dark disc behind the play mark on video items (the mark is the badge's, `BadgeSizes.playGlyph`). */
    val glyphDisc: Dp = 18.dp
    val glyphInset: Dp = 3.dp
}
