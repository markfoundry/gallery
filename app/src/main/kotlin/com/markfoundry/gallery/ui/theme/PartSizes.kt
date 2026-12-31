package com.markfoundry.gallery.ui.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Sizes of the shared components and the viewer that the 4 dp grid ([Spacing]) does not name: the token layer for
 * their parts (design 10.1). `DpLiteralLintTest` keeps raw dp numbers out of every ui folder but this one.
 */

/** Tile badges (design 2.9): the pill, its glyphs and their insets; Dot's own glyphs (DESIGN-DOT 5, "Badges"). */
object BadgeSizes {
    val inset: Dp = 5.dp
    val playGlyph: Dp = 12.dp
    val heartGlyph: Dp = 14.dp
    val pillPadStart: Dp = 4.dp
    val pillPadEnd: Dp = 7.dp
    val pillGap: Dp = 2.dp
    val pillPadVertical: Dp = 2.dp
    val circlePad: Dp = 3.dp
    val dotPlayGlyph: Dp = 11.dp
    val dotHeartGlyph: Dp = 16.dp
    val dotHeartShadow: Dp = 2.dp
    val backedUpGlyph: Dp = 13.dp
}

/** Icon wells (design 2.8 and 6.5): box, corner and icon for lists and tool cards, medium cards, empty states. */
object WellSizes {
    val smallBox: Dp = 40.dp
    val smallCorner: Dp = 14.dp
    val smallIcon: Dp = 24.dp
    val mediumBox: Dp = 72.dp
    val mediumCorner: Dp = 26.dp
    val mediumIcon: Dp = 36.dp
    val largeBox: Dp = 112.dp
    val largeCorner: Dp = 40.dp
    val largeIcon: Dp = 48.dp
}

/** Section headers (design 6.7) and their menus, cover labels and empty states. */
object HeaderSizes {
    val compactBottom: Dp = 6.dp
    val largeTop: Dp = 22.dp
    val largeBottom: Dp = 14.dp
    val largeStart: Dp = 20.dp
    val dotTop: Dp = 20.dp
    val selectRingStroke: Dp = 2.dp
    val menuWidth: Dp = 280.dp
    /** The label pill on a cover card. */
    val coverLabelPadVertical: Dp = 2.dp
    /** An empty state's sentence never runs wider than this. */
    val emptyBodyMaxWidth: Dp = 280.dp
}

/** The bottom slot (design 6.2 and 6.3): the docked bar, the floating shadow and a nav item's least width. */
object BarSizes {
    val docked: Dp = 80.dp
    val floatingShadow: Dp = 6.dp
    val navItemMinWidth: Dp = 56.dp
}

/** The viewer (design 2.9 and 5.7 to 5.10): scrims, bars, chips, the info sheet's handle and the video controls. */
object ViewerSizes {
    /** Top scrim: 58% to 0% over 132 dp. Bottom: 0% to 60% over 150 dp. */
    val topScrim: Dp = 132.dp
    val bottomScrim: Dp = 150.dp
    val topBar: Dp = 64.dp
    val overlayChip: Dp = 30.dp
    val overlayChipIcon: Dp = 18.dp
    val motionRingStroke: Dp = 1.5.dp
    val motionIcon: Dp = 12.dp
    /** Sheets on wide windows are capped and centred (design 4.5). */
    val sheetMaxWidth: Dp = 640.dp
    /** The thin bar while a large image decodes. */
    val loadingBar: Dp = 2.dp
    val handleWidth: Dp = 32.dp
    val handleHeight: Dp = 4.dp
    val handleTop: Dp = 14.dp
    val handleBottom: Dp = 10.dp
    /** Between an info row's icon and its text. */
    val rowIconGap: Dp = 14.dp
    val playButton: Dp = 72.dp
    val seekThumbWidth: Dp = 4.dp
    val seekThumbWidthActive: Dp = 6.dp
    val seekThumbHeight: Dp = 20.dp
    val seekThumbHeightActive: Dp = 28.dp
    val seekTrack: Dp = 4.dp
}

/** Sizes of the dot parts (DESIGN-DOT 3.3 and 4). */
object DotSizes {
    /** Dotted dividers: 2 dp dots every 7 dp. */
    val dividerDot: Dp = 2.dp
    val dividerPitch: Dp = 7.dp
    /** Dotted outlines (`dottedBorder`): a 1.5 dp stroke, a dot every 5 dp. */
    val dottedStroke: Dp = 1.5.dp
    val dottedGap: Dp = 5.dp
    /** Outlined containers (`dotOutline`). */
    val outline: Dp = 1.dp
    /** The live signal dot before today's header, a running scan, a playing Motion chip. */
    val signal: Dp = 7.dp
    /** The empty-state field's cell. */
    val fieldCell: Dp = 14.dp
    val loader: Dp = 34.dp
    /** Largest progress dot; rows shrink them to fit. */
    val progressDot: Dp = 7.dp
    /** Between a dot label and the text beside it. */
    val gap: Dp = 10.dp
    /** The sheet handle: three 4 dp dots, 6 dp apart, in a 48 dp tall strip (DESIGN-DOT 5, "Sheet handle"). */
    val handleDot: Dp = 4.dp
    val handleGap: Dp = 6.dp
    val handleStrip: Dp = 48.dp
    /** The round check of a Dot checkbox: a 20 dp circle, an 18 dp dotted ring when off. */
    val check: Dp = 20.dp
    val checkRing: Dp = 18.dp
    val checkTick: Dp = 14.dp
    /** A determinate ring of dots (`DotRing`), Material's circular indicator size. */
    val ring: Dp = 40.dp
}

/** Dot tile selection (DESIGN-DOT 5, "Tile selection"). */
internal object DotTileSizes {
    val inset: Dp = 9.dp
    val frame: Dp = 2.dp
    val check: Dp = 20.dp
    val checkInset: Dp = 6.dp
    val tick: Dp = 14.dp
    val openRing: Dp = 18.dp
    val ringDot: Dp = 2.dp
}

/** The first-run smart features step (setupdl): its art, its pinned button and its small parts. */
object SetupSizes {
    /** The art is this tall (in dp) on a 780 dp tall phone, in the mockup's units: 160 high for a 320 wide drawing. */
    const val ART_WIDTH = 320f
    const val ART_HEIGHT = 170f
    const val ART_CORNER = 18f
    val pillHeight: Dp = 32.dp
    val artShadow: Dp = 6.dp
    val lineGap: Dp = 6.dp
    val detailsSheetMaxHeight: Dp = 560.dp
}

/** The Albums row after the last photo (layout A): a tile is about two and a half across a phone. */
object AlbumRowSizes {
    val tile: Dp = 140.dp
}

/** The status row at the top of the Photos grid and the group line in Settings (setupdl). */
object StatusRowSizes {
    /** The thin progress line under the row's text. */
    val line: Dp = 3.dp
    val icon: Dp = 20.dp
}

/** The tour: coach card, dots, spotlight and the demos (setupdl). */
object TourSizes {
    val cardMaxWidth: Dp = 360.dp
    val nextPillHeight: Dp = 40.dp
    val dot: Dp = 6.dp
    val dotCurrentWidth: Dp = 18.dp
    val dotGap: Dp = 6.dp
    val ringStroke: Dp = 2.dp
    val ringPad: Dp = 6.dp
    val ringCorner: Dp = 20.dp
    val liftRise: Dp = 6.dp
    val pressRing: Dp = 64.dp
    val actionChipHeight: Dp = 36.dp
    val demoPicture: Dp = 280.dp
    val tapRing: Dp = 48.dp
    val offerIcon: Dp = 24.dp
}
