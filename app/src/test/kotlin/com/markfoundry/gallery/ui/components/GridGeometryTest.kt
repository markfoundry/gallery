package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.syntheticLibrary
import com.markfoundry.gallery.testItem
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GridGeometryTest {
    private val header = 100

    /** Header, 5 tiles, header, 2 tiles. */
    private val rows: List<Row> = listOf(
        Row.Header("ha", "A"),
        *Array(5) { Row.Tile(testItem(it + 1L)) },
        Row.Header("hb", "B"),
        *Array(2) { Row.Tile(testItem(it + 10L)) },
    )

    private fun square(columns: Int = 4, width: Int = 400, gap: Int = 0) =
        GridGeometry.build(rows, columns, width, gap, header)

    @Test
    fun headersTakeAWholeLineAndForceANewOne() {
        val g = square()
        // Lines: header, 4 tiles, 1 tile, header, 2 tiles.
        assertEquals(5, g.lineCount)
        assertEquals(listOf(0, 1, 1, 1, 1, 2, 3, 4, 4), (0 until g.rowCount).map { g.line(it) })
        assertEquals(4, g.span(0))
        assertEquals(1, g.span(1))
        assertEquals(listOf(-1, 0, 1, 2, 3, 4, -1, 5, 6), (0 until g.rowCount).map { g.itemIndex(it) })
        assertEquals(7, g.rowOfItem(5))
    }

    @Test
    fun lineTopsIncludeGaps() {
        val g = square(columns = 4, width = 406, gap = 2)
        // cell = (406 - 3*2) / 4 = 100; tops: 0, 102, 204, 306, 408; total = 408 + 100.
        assertEquals(100, g.height(1))
        assertEquals(listOf(0, 102, 204, 306, 408), listOf(0, 1, 5, 6, 7).map { g.topOf(it) })
        assertEquals(508, g.contentHeight)
    }

    @Test
    fun scrollFractionRoundTripsThroughTargets() {
        val g = square()
        val viewport = 150
        assertEquals(0f, g.fractionOf(0, 0, viewport))
        assertEquals(1f, g.fractionOf(g.rowCount - 1, 1_000, viewport))
        val t = g.targetAt(0.5f, viewport)
        val back = g.fractionOf(t.row, t.offset, viewport)
        assertEquals(0.5f, back, 0.01f)
        assertEquals(ScrollTarget(0, 0), g.targetAt(-1f, viewport))
    }

    @Test
    fun scrollerItemSkipsHeadersAndIsMonotonic() {
        val g = square()
        assertEquals(0, g.itemAt(0))
        // Scrolled exactly to the second header: its first tile is item 5.
        assertEquals(5, g.itemAt(g.topOf(6)))
        var last = -1
        for (step in 0..100) {
            val item = g.itemAt(step / 100f, 150)
            assertTrue(item >= last)
            last = item
        }
        assertEquals(5, last)
    }

    @Test
    fun firstItemFromSkipsHeadersAndFallsBackAtTheEnd() {
        val g = square()
        assertEquals(0, g.firstItemFrom(0))
        assertEquals(5, g.firstItemFrom(6))
        assertEquals(6, g.firstItemFrom(99))
        assertEquals(0, g.firstItemFrom(-3))
        val trailingHeader = GridGeometry.build(listOf(Row.Tile(testItem(1)), Row.Header("h", "H")), 4, 400, 0, header)
        assertEquals(0, trailingHeader.firstItemFrom(1))
    }

    @Test
    fun emptyGridIsSafe() {
        val g = GridGeometry.EMPTY
        assertEquals(0, g.contentHeight)
        assertEquals(0f, g.fractionOf(0, 0, 100))
        assertEquals(-1, g.itemAt(0.5f, 100))
        assertEquals(ScrollTarget(0, 0), g.targetAt(0.3f, 100))
        assertEquals(-1, g.firstItemFrom(0))
    }

    @Test
    fun tallTilesAreTallerThanWide() {
        // Design 3: TALL is 3:4, so a 100 px cell is 133 px high.
        val g = GridGeometry.build(rows, 4, 400, 0, header, aspect = 0.75f)
        assertEquals(133, g.height(1))
        assertEquals(listOf(0, 100, 233, 366, 466), listOf(0, 1, 5, 6, 7).map { g.topOf(it) })
    }

    @Test
    fun theFirstTileAfterAHeaderIsAnOrdinaryCellAtAnyColumnCount() {
        // Only headers (and the top content) take a whole line: every tile is one cell wide and one cell high, right after a header too.
        for (columns in 2..6) {
            val g = GridGeometry.build(rows, columns, 600, 0, header)
            val cell = 600 / columns
            for (row in 0 until g.rowCount) {
                if (g.isHeader(row)) {
                    assertEquals("header $row at $columns columns", columns, g.span(row))
                } else {
                    assertEquals("tile $row at $columns columns", 1, g.span(row))
                    assertEquals("tile $row at $columns columns", cell, g.height(row))
                }
            }
            // The first tile of the second section starts that section's own line, directly under its header.
            assertEquals(g.topOf(6) + header, g.topOf(7))
        }
    }

    @Test
    fun topContentIsRowZeroWithItsMeasuredHeight() {
        val withTop = listOf<Row>(Row.Top) + rows
        val g = GridGeometry.build(withTop, 4, 400, 10, header, topPx = 250)
        assertEquals(250, g.height(0))
        assertTrue(g.isHeader(0))
        assertEquals(-1, g.itemIndex(0))
        // The first header starts below it and the gap.
        assertEquals(260, g.topOf(1))
        assertEquals(2, g.rowOfItem(0))
        assertEquals(0, g.firstItemFrom(0))
        assertEquals(-1, g.headerFor(0))
        assertEquals(1, g.nextHeader(0))
    }

    @Test
    fun endContentIsTheLastLineWithItsMeasuredHeight() {
        val withEnd = rows + Row.End
        val g = GridGeometry.build(withEnd, 4, 400, 0, header, endPx = 300)
        val last = withEnd.lastIndex
        assertEquals(300, g.height(last))
        assertEquals(4, g.span(last))
        assertTrue(g.isHeader(last))
        assertEquals(-1, g.itemIndex(last))
        // Header B at 300, its tiles at 400, then the end content.
        assertEquals(500, g.topOf(last))
        assertEquals(800, g.contentHeight)
        // The scroller's item at the very end is still the last photo.
        assertEquals(6, g.itemAt(g.maxScroll(150)))
    }

    @Test
    fun theEndContentEndsTheLastSectionSoItsHeaderIsPushedOffAndThenNotPinned() {
        val g = GridGeometry.build(rows + Row.End, 4, 400, 0, header, endPx = 400)
        // Header B 300..400, its tiles 400..500, the end content 500..900.
        assertEquals(6, g.pinnedHeader(7, 10))
        assertEquals(0, g.pinnedPush(6, 7, 0, header))
        // 450 scrolled: the end content's top is 50 px below the content top, so B shows only its bottom 50 px.
        assertEquals(-50, g.pinnedPush(6, 7, 50, header))
        // The end content at the top: nothing is pinned over it.
        assertEquals(-1, g.pinnedHeader(9, 0))
        assertEquals(-1, g.pinnedHeader(9, 120))
        // Bottom-up the top content (the memory strip) comes between the newest section and the end content: it
        // pushes the newest header off the same way, and nothing is pinned over it.
        val up = GridGeometry.build(rows + Row.Top + Row.End, 4, 400, 0, header, topPx = 100, endPx = 400)
        assertEquals(6, up.pinnedHeader(7, 10))
        assertEquals(-50, up.pinnedPush(6, 7, 50, header))
        assertEquals(-1, up.pinnedHeader(9, 0))
        assertEquals(-1, up.pinnedHeader(9, 50))
        assertEquals(-1, up.pinnedHeader(10, 0))
        // Top-down the top content comes before the first header and ends nothing.
        val down = GridGeometry.build(listOf<Row>(Row.Top) + rows + Row.End, 4, 400, 0, header, topPx = 100, endPx = 400)
        assertEquals(7, down.pinnedHeader(8, 10))
        assertEquals(-1, down.pinnedHeader(10, 0))
    }

    @Test
    fun theBodyEndsAboveTheEndContentWhenItIsLast() {
        // Header B 300..400, its tiles 400..500, the top content 500..600, the end content 600..1000.
        val up = GridGeometry.build(rows + Row.Top + Row.End, 4, 400, 0, header, topPx = 100, endPx = 400)
        assertEquals(600, up.bodyBottom)
        assertEquals(1_000, up.contentHeight)
        assertEquals(500, GridGeometry.build(rows + Row.End, 4, 400, 0, header, endPx = 400).bodyBottom)
        // Without end content, or with it anywhere but last, the body is the whole content.
        val plain = GridGeometry.build(rows, 4, 400, 0, header)
        assertEquals(plain.contentHeight, plain.bodyBottom)
        assertEquals(0, GridGeometry.build(listOf<Row>(Row.End), 4, 400, 0, header, endPx = 400).bodyBottom)
    }

    @Test
    fun eachRowKnowsItsSectionHeaderAndTheNextOne() {
        val g = square()
        assertEquals(2, g.headerCount)
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 6, 6, 6), (0 until g.rowCount).map { g.headerFor(it) })
        assertEquals(6, g.nextHeader(0))
        assertEquals(6, g.nextHeader(3))
        assertEquals(-1, g.nextHeader(6))
        assertEquals(-1, g.nextHeader(8))
        assertEquals(-1, GridGeometry.build(rows.filterIsInstance<Row.Tile>(), 4, 400, 0, header).headerFor(3))
    }

    @Test
    fun withinChecksAWholeLine() {
        val g = square()
        // Line 1 (rows 1 to 4) spans 100 to 200.
        assertTrue(g.isWithin(2, 100, 200))
        assertTrue(!g.isWithin(2, 101, 400))
        assertTrue(!g.isWithin(2, 0, 199))
    }

    @Test
    fun theSectionHeaderPinsOnceItScrollsAwayAndTheNextOnePushesItUp() {
        val g = square()
        // Header A 0..100, tiles 100..300, header B 300..400.
        assertEquals(-1, g.pinnedHeader(0, 0))
        assertEquals(0, g.pinnedHeader(0, 10))
        assertEquals(0, g.pinnedHeader(1, 50))
        assertEquals(0, g.pinnedPush(0, 1, 50, header))
        // 250 scrolled: B's top is 50 px below the content top, so A shows only its bottom 50 px.
        assertEquals(-50, g.pinnedPush(0, 5, 50, header))
        assertEquals(-99, g.pinnedPush(0, 5, 99, header))
        // B itself at the very top is not pinned; once it moves, it is, with nothing below to push it.
        assertEquals(-1, g.pinnedHeader(6, 0))
        assertEquals(6, g.pinnedHeader(6, 1))
        assertEquals(0, g.pinnedPush(6, 6, 1, header))
        assertEquals(0, g.pinnedPush(-1, 0, 0, header))
        // Nothing to pin above the first header or in an empty grid.
        val withTop = GridGeometry.build(listOf<Row>(Row.Top) + rows, 4, 400, 0, header, topPx = 200)
        assertEquals(-1, withTop.pinnedHeader(0, 150))
        assertEquals(-1, GridGeometry.EMPTY.pinnedHeader(0, 0))
    }

    @Test
    fun theBottomEdgeNamesTheLastTileOfItsLine() {
        val g = square()
        // Lines (100 px each): header 0-100, tiles 1-4 100-200, tile 5 200-300, header 300-400, tiles 7-8 400-500.
        assertEquals(3, g.itemAtBottom(0, 200))
        assertEquals(4, g.itemAtBottom(0, 300))
        // The bottom edge on a header: the tile above it.
        assertEquals(4, g.itemAtBottom(0, 350))
        assertEquals(6, g.itemAtBottom(400, 100))
        assertEquals(6, g.itemAtBottom(10_000, 100))
        // Above any tile: the first one.
        assertEquals(0, g.itemAtBottom(0, 50))
        assertEquals(-1, GridGeometry.EMPTY.itemAtBottom(0, 100))
        assertEquals(4, g.lastItemUpTo(6))
        assertEquals(0, g.lastItemUpTo(0))
    }

    @Test
    fun targetPuttingPlacesARowAtAHeight() {
        val g = square()
        // Row 7 (tile 5) has its line top at 400: 150 px below the view's top means scrolled to 250.
        val t = g.targetPutting(7, 150)
        assertEquals(250, g.scrollOf(t.row, t.offset))
        assertEquals(ScrollTarget(0, 0), g.targetPutting(1, 500))
        assertEquals(250, g.scrollAt(0.5f, 0))
    }

    @Test
    fun fiftyThousandItemsBuildFast() {
        val lib = syntheticLibrary(50_000)
        val r = Grouping.rows(lib, Granularity.DAY, ZoneId.of("UTC"), Locale.ENGLISH, 0)
        val best = bestTimeMs { GridGeometry.build(r, 4, 1080, 4, 140, aspect = 0.75f) }
        assertTrue("build took $best ms", best < 300)
        val g = GridGeometry.build(r, 4, 1080, 4, 140)
        val lookups = bestTimeMs {
            for (i in 0..10_000) {
                g.itemAt(i / 10_000f, 2000)
                g.nextHeader(g.headerFor(i * 5))
            }
        }
        assertTrue("lookups took $lookups ms", lookups < 100)
    }
}
