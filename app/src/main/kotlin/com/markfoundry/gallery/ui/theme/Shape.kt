package com.markfoundry.gallery.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The corner scale of design 2.5, in dp. Tile corners are a Look token ([LookTokens.tileCorner]), not this. */
object Corners {
    val none: Dp = 0.dp
    /** Inner corners where segmented list items meet. */
    val xs: Dp = 5.dp
    /** Classic tiles, text fields. Small thumbnails in lists use [thumb]. */
    val s: Dp = 12.dp
    val thumb: Dp = 10.dp
    /** Chips, a selected tile, menus, snackbars. Icon wells use [well]. */
    val m: Dp = 16.dp
    val well: Dp = 14.dp
    /** Cards, album covers, banners, the outer corners of a list group. */
    val l: Dp = 20.dp
    /** Bottom sheets (top corners), dialogs. */
    val xl: Dp = 28.dp
}

/** Ready-made shapes for [Corners]; `full` is the pill of bars, buttons, the search bar, avatars and badges. */
object GalleryShape {
    val none: Shape = RectangleShape
    val xs = RoundedCornerShape(Corners.xs)
    val s = RoundedCornerShape(Corners.s)
    val m = RoundedCornerShape(Corners.m)
    val l = RoundedCornerShape(Corners.l)
    val xl = RoundedCornerShape(Corners.xl)
    val full: Shape = CircleShape
    val sheet = RoundedCornerShape(topStart = Corners.xl, topEnd = Corners.xl)
}

/**
 * Material's shape roles mapped onto the scale: menus, snackbars, tooltips and chips 16, cards 20, FABs 16, sheets and
 * dialogs 28. Text fields take extraSmall too, so they get 16 rather than the design's 12 (one role serves both).
 */
val GalleryShapes = Shapes(
    extraSmall = GalleryShape.m,
    small = GalleryShape.m,
    medium = GalleryShape.l,
    large = GalleryShape.m,
    extraLarge = GalleryShape.xl,
)

/**
 * The Dot style's shapes (DESIGN-DOT 3.3): one rule, round. Menus, chips and fields 14, cards 20, sheets and dialogs
 * 28; buttons are already full capsules. Containers are drawn as outlines by the Dot variants; photos stay square.
 */
val DotShapes = Shapes(
    extraSmall = RoundedCornerShape(DotCorners.small),
    small = RoundedCornerShape(DotCorners.small),
    medium = RoundedCornerShape(DotCorners.medium),
    large = RoundedCornerShape(DotCorners.large),
    extraLarge = RoundedCornerShape(DotCorners.large),
)

/** The corner steps of [DotShapes]; 28 dp is also every outlined container's corner. */
object DotCorners {
    val small: Dp = 14.dp
    val medium: Dp = 20.dp
    val large: Dp = 28.dp
}
