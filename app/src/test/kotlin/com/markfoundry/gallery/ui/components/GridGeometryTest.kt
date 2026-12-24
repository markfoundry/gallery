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
        GridGeometry.build(rows, columns, width, gap, header, justified = false)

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
        val trailingHeader = GridGeometry.build(listOf(Row.Tile(testItem(1)), Row.Header("h", "H")), 4, 400, 0, header, justified = false)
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
    fun justifiedLinesFillTheWidthExactly() {
        val lib = syntheticLibrary(500)
        val r = Grouping.rows(lib, Granularity.MONTH, ZoneId.of("UTC"), Locale.ENGLISH, 0)
        val g = GridGeometry.build(r, 4, 1080, 4, header, justified = true)
        assertEquals(GridGeometry.JUSTIFIED_SLOTS, g.slots)
        val sums = IntArray(g.lineCount)
        for (row in 0 until g.rowCount) {
            assertTrue(g.span(row) >= 1)
            sums[g.line(row)] += g.span(row)
        }
        for (line in 0 until g.lineCount) {
            val firstRowOfNext = (0 until g.rowCount).firstOrNull { g.line(it) == line + 1 }
            val lastOfSection = firstRowOfNext == null || g.isHeader(firstRowOfNext)
            // Only a section's last line may be short; every other line sums to exactly the slot count.
            if (lastOfSection) assertTrue("line $line", sums[line] <= GridGeometry.JUSTIFIED_SLOTS)
            else assertEquals("line $line", GridGeometry.JUSTIFIED_SLOTS, sums[line])
        }
        // Heights stay near the target (1080 / 4), within what cropping to 1:2..2:1 allows.
        for (row in 0 until g.rowCount) if (!g.isHeader(row)) assertTrue(g.height(row) in 100..600)
    }

    @Test
    fun justifiedShortLastLineKeepsTargetHeight() {
        val lines = Justify.pack(floatArrayOf(1f), width = 1000, target = 250, slots = 120, maxPerLine = 12)
        assertEquals(1, lines.size)
        assertEquals(250, lines[0].height)
        assertEquals(30, lines[0].spans[0])
    }

    @Test
    fun distributeSumsExactlyAndKeepsEveryTile() {
        val a = floatArrayOf(0.5f, 2f, 2f, 0.5f, 0.5f, 2f, 2f)
        val spans = Justify.distribute(a, 0, a.size, a.sum(), 120)
        assertEquals(120, spans.sum())
        assertTrue(spans.all { it >= 1 })
        assertTrue(spans[1] > spans[0])
    }

    @Test
    fun aspectIsCroppedToSaneBoundsAndUnknownIsSquare() {
        assertEquals(1f, GridGeometry.aspectOf(testItem(1, width = 0, height = 0)))
        assertEquals(2f, GridGeometry.aspectOf(testItem(1, width = 9000, height = 1000)))
        assertEquals(0.5f, GridGeometry.aspectOf(testItem(1, width = 1000, height = 9000)))
        assertEquals(0.75f, GridGeometry.aspectOf(testItem(1, width = 3000, height = 4000)))
    }

    @Test
    fun fiftyThousandItemsBuildFast() {
        val lib = syntheticLibrary(50_000)
        val r = Grouping.rows(lib, Granularity.DAY, ZoneId.of("UTC"), Locale.ENGLISH, 0)
        for (justified in listOf(false, true)) {
            val best = bestTimeMs { GridGeometry.build(r, 4, 1080, 4, 140, justified) }
            assertTrue("justified=$justified took $best ms", best < 300)
        }
        val g = GridGeometry.build(r, 4, 1080, 4, 140, justified = false)
        val lookups = bestTimeMs { for (i in 0..10_000) g.itemAt(i / 10_000f, 2000) }
        assertTrue("lookups took $lookups ms", lookups < 100)
    }
}
