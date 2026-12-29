package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.syntheticLibrary
import com.markfoundry.gallery.testItem
import java.io.File
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GridOrderTest {
    private val up = GridDirection.BOTTOM_UP
    private val down = GridDirection.TOP_DOWN
    private val utc = ZoneId.of("UTC")
    private val day = 86_400_000L

    /** Newest first, as the timeline is sorted: [perDay] photos on each of [days] days, an hour apart. */
    private fun library(days: Int, perDay: Int): List<MediaItem> = buildList {
        var id = 1L
        for (d in 0 until days) for (k in 0 until perDay) add(testItem(id++, takenMs = 1_800_000_000_000L - d * day - k * 3_600_000L))
    }

    private fun rows(items: List<MediaItem>) = Grouping.rows(items, Granularity.DAY, utc, Locale.ENGLISH, 0, date = { it.takenMs })

    private fun geometry(items: List<MediaItem>) = GridGeometry.build(rows(items), 4, 400, 0, 50)

    @Test
    fun bottomUpRunsSectionsOldestToNewestAndReadsEachInOrder() {
        val lib = library(days = 3, perDay = 5)
        val shown = GridOrder.displayed(lib, up)
        val r = rows(shown)
        val headers = r.filterIsInstance<Row.Header>()
        // Sections go from the oldest day down to the newest.
        assertEquals(headers.map { it.day }.sorted(), headers.map { it.day })
        // Inside a section, left to right and top to bottom, oldest first.
        val first = headers.first()
        val times = first.range.map { shown[it].takenMs }
        assertEquals(times.sorted(), times)
        // The newest photo is the very last tile, so it sits at the bottom right of the last row.
        assertEquals(lib.first().id, (r.last() as Row.Tile).item.id)
        // Top-down is the list as given.
        assertTrue(GridOrder.displayed(lib, down) === lib)
    }

    @Test
    fun indicesMapBackToTheCallersListBothWays() {
        val lib = library(days = 2, perDay = 3)
        val shown = GridOrder.displayed(lib, up)
        for (i in shown.indices) {
            val source = GridOrder.sourceIndex(i, lib.size, up)
            assertEquals(shown[i].id, lib[source].id)
            assertEquals(i, GridOrder.sourceIndex(source, lib.size, up))
        }
        assertEquals(4, GridOrder.sourceIndex(4, lib.size, down))
    }

    @Test
    fun theViewerPagesInTheOrderOnScreen() {
        val lib = library(days = 1, perDay = 4)
        // The caller's index 0 is the newest; bottom-up it is the last page, so swiping back goes to older photos.
        val (list, at) = GridOrder.forViewer(lib, 0, up)
        assertEquals(lib.first().id, list[at].id)
        assertEquals(lib.lastIndex, at)
        assertEquals(lib[1].id, list[at - 1].id)
        val (same, i) = GridOrder.forViewer(lib, 2, down)
        assertTrue(same === lib)
        assertEquals(2, i)
        var opened: Pair<List<MediaItem>, Int>? = null
        openInGridOrder(lib, 1, up) { l, x -> opened = l to x }
        assertEquals(lib[1].id, opened!!.first[opened!!.second].id)
    }

    @Test
    fun aBottomUpGridOpensOnItsLastRow() {
        assertEquals(0, GridOrder.startRow(10, down))
        assertEquals(9, GridOrder.startRow(10, up))
        assertEquals(0, GridOrder.startRow(0, up))
        val g = geometry(GridOrder.displayed(library(days = 4, perDay = 6), up))
        val viewport = 300
        assertTrue(GridOrder.isAtStart(g, g.maxScroll(viewport), viewport, up))
        assertTrue(GridOrder.isAtStart(g, g.maxScroll(viewport) - GridOrder.END_SLACK, viewport, up))
        assertFalse(GridOrder.isAtStart(g, g.maxScroll(viewport) - 50, viewport, up))
        assertTrue(GridOrder.isAtStart(g, 0, viewport, down))
        assertFalse(GridOrder.isAtStart(g, 1, viewport, down))
    }

    @Test
    fun flippingKeepsTheMiddlePhotoAtTheSameHeight() {
        val lib = library(days = 30, perDay = 7)
        val viewport = 600
        val before = geometry(lib)
        for (scroll in listOf(900, 2_000, 3_333)) {
            val anchor = GridOrder.anchorAt(before, scroll, viewport)
            assertNotNull(anchor)
            anchor!!
            val y = before.topOf(before.rowOfItem(anchor.item)) - scroll
            assertEquals(y, anchor.y)
            // Its line is the one in the middle of the view.
            assertTrue(anchor.y in 0..viewport)
            // Flip: the same photo, found by id in the reversed list, goes back to the same height.
            val shown = GridOrder.displayed(lib, up)
            val after = geometry(shown)
            val index = shown.indexOfFirst { it.id == lib[anchor.item].id }
            val t = GridOrder.keep(after, index, anchor.y)
            val newScroll = after.scrollOf(t.row, t.offset)
            assertEquals(anchor.y, after.topOf(after.rowOfItem(index)) - newScroll)
            // And back again lands where it started.
            val again = GridOrder.keep(before, anchor.item, anchor.y)
            assertEquals(after.topOf(after.rowOfItem(index)) - newScroll, before.topOf(before.rowOfItem(anchor.item)) - before.scrollOf(again.row, again.offset))
        }
        assertEquals(null, GridOrder.anchorAt(GridGeometry.EMPTY, 0, viewport))
    }

    @Test
    fun theScrollerReadsTheBottomRowForABottomUpGrid() {
        val shown = GridOrder.displayed(library(days = 20, perDay = 5), up)
        val g = geometry(shown)
        val viewport = 500
        // At the end (the thumb at the bottom) it names the newest photo, the last one.
        assertEquals(shown.lastIndex, GridOrder.probeItem(g, g.scrollAt(1f, viewport), viewport, up))
        // Top-down at the top it names the first; bottom-up at the top the last tile of the first screen's bottom line.
        assertEquals(0, GridOrder.probeItem(g, g.scrollAt(0f, viewport), viewport, down))
        val bottomOfFirstScreen = GridOrder.probeItem(g, 0, viewport, up)
        assertEquals(g.itemAtBottom(0, viewport), bottomOfFirstScreen)
        assertTrue(bottomOfFirstScreen > 0)
        assertEquals(viewport, GridOrder.probePx(viewport, up))
        assertEquals(0, GridOrder.probePx(viewport, down))
        // Landing puts the period's last item's line at the bottom of the view.
        val item = 37
        val t = GridOrder.bottomLanding(g, item, viewport)
        val row = g.rowOfItem(item)
        assertEquals(g.topOf(row) + g.height(row), g.scrollOf(t.row, t.offset) + viewport)
        // Near the top it cannot scroll above 0.
        assertEquals(ScrollTarget(0, 0), GridOrder.bottomLanding(g, 0, viewport))
    }

    @Test
    fun comingBackFromTheViewerRevealsThePhotoAThirdFromTheStartEdge() {
        assertEquals(1_000 - 300, GridOrder.revealScroll(1_000, 100, 900, down))
        // Bottom-up: its line's bottom two thirds of the way down, a third of the view below it.
        assertEquals(1_000 + 100 - 600, GridOrder.revealScroll(1_000, 100, 900, up))
    }

    @Test
    fun fiftyThousandItemsStayFastBottomUp() {
        val lib = syntheticLibrary(50_000)
        val reversed = bestTimeMs { GridOrder.displayed(lib, up) }
        assertTrue("reversing took $reversed ms", reversed < 5)
        val shown = GridOrder.displayed(lib, up)
        val r = Grouping.rows(shown, Granularity.DAY, utc, Locale.ENGLISH, 0)
        assertEquals(50_000, r.count { it is Row.Tile })
        val build = bestTimeMs { GridGeometry.build(r, 4, 1080, 4, 140) }
        assertTrue("geometry took $build ms", build < 300)
        val g = GridGeometry.build(r, 4, 1080, 4, 140)
        val lookups = bestTimeMs {
            for (i in 0..10_000) {
                GridOrder.probeItem(g, g.scrollAt(i / 10_000f, 2000), 2000, up)
                GridOrder.anchorAt(g, g.scrollAt(i / 10_000f, 2000), 2000)
            }
        }
        assertTrue("lookups took $lookups ms", lookups < 100)
        // Finding the anchor by id after a flip is one pass.
        val find = bestTimeMs { shown.indexOfFirst { it.id == lib.last().id } }
        assertTrue("find took $find ms", find < 50)
    }

    /** A bottom-up Photos grid: oldest to newest, then the top content and the end content below them. */
    private fun photosUp(top: Int = 120, end: Int = 900): GridGeometry {
        val shown = RowsWithEnds(rows(GridOrder.displayed(library(days = 20, perDay = 6), up)), top = true, end = true, bottomUp = true)
        return GridGeometry.build(shown, 4, 400, 4, 50, topPx = top, endPx = end)
    }

    @Test
    fun aBottomUpGridOpensOnItsNewestPhotosWithTheEndContentJustBelow() {
        val viewport = 1_000
        val g = photosUp()
        val start = GridOrder.startScroll(g, viewport, up)
        // The top content (under the newest photos) ends at the bottom of the view; the end content starts below it.
        val top = g.rowCount - 2
        assertEquals(g.topOf(top) + g.height(top), start + viewport)
        assertEquals(g.bodyBottom, start + viewport)
        assertTrue("the end content is past the bottom edge", g.topOf(g.rowCount - 1) >= start + viewport)
        assertTrue("and can still be scrolled to", start < g.maxScroll(viewport))
        assertEquals(g.targetAt(start), GridOrder.newestEnd(g, viewport))
        // Top-down the start is the top, whatever follows the last photo.
        assertEquals(0, GridOrder.startScroll(g, viewport, down))
    }

    @Test
    fun aBottomUpGridWithoutEndContentStartsAtItsEnd() {
        val viewport = 300
        val g = geometry(GridOrder.displayed(library(days = 4, perDay = 6), up))
        assertEquals(g.contentHeight, g.bodyBottom)
        assertEquals(g.maxScroll(viewport), GridOrder.startScroll(g, viewport, up))
        // No end content: the grid goes to its last row as before (the lazy grid stops there by itself).
        assertNull(GridOrder.newestEnd(g, viewport))
    }

    @Test
    fun scrolledIntoTheEndContentIsNotAtTheStart() {
        // Otherwise the end content being measured again (placeholders becoming tiles) would pull the view back.
        val viewport = 1_000
        val g = photosUp()
        val start = GridOrder.startScroll(g, viewport, up)
        assertTrue(GridOrder.isAtStart(g, start, viewport, up))
        assertTrue(GridOrder.isAtStart(g, start + GridOrder.END_SLACK, viewport, up))
        assertTrue(GridOrder.isAtStart(g, start - GridOrder.END_SLACK, viewport, up))
        assertFalse(GridOrder.isAtStart(g, start + 40, viewport, up))
        assertFalse(GridOrder.isAtStart(g, g.maxScroll(viewport), viewport, up))
        assertFalse(GridOrder.isAtStart(g, start - 40, viewport, up))
    }

    @Test
    fun dragSelectAutoScrollStopsAtTheNewestPhotosWithoutAMemoryStrip() {
        // Review 30 Dec: with no memory strip the top content is 0 high, so the newest line ends at the bottom of
        // the view, in the auto-scroll band. A finger held there must not carry the grid on into the Albums.
        val viewport = 1_000
        val g = photosUp(top = 0)
        val end = GridOrder.autoScrollEnd(g, viewport)
        assertEquals(GridOrder.startScroll(g, viewport, up), end)
        val newest = g.rowCount - 3
        assertTrue(g.itemIndex(newest) >= 0)
        assertTrue("the newest line is on screen at the end", g.topOf(newest) + g.height(newest) <= end + viewport)
        assertTrue("the Albums are not", g.topOf(g.rowCount - 1) >= end + viewport)
        // From the newest end (where the grid opens), held at the bottom edge for a while: it does not move.
        var scroll = end
        repeat(60) { scroll += GridMath.autoScrollStep(26.7f, scroll, end).toInt() }
        assertEquals(end, scroll)
        // From further up it runs down to the newest photos and stops there.
        scroll = end - 500
        repeat(60) { scroll += GridMath.autoScrollStep(26.7f, scroll, end).toInt() }
        assertEquals(end, scroll)
    }

    @Test
    fun dragSelectAutoScrollStopsAtTheOldestPhotosTopDown() {
        // The same rule ends a top-down Photos grid's auto-scroll at its oldest line, short of the Albums after it.
        val viewport = 1_000
        val shown = RowsWithEnds(rows(library(days = 20, perDay = 6)), top = true, end = true, bottomUp = false)
        val g = GridGeometry.build(shown, 4, 400, 4, 50, topPx = 120, endPx = 900)
        val end = GridOrder.autoScrollEnd(g, viewport)
        assertEquals(g.bodyBottom - viewport, end)
        assertTrue(end < g.maxScroll(viewport))
        assertEquals(0f, GridMath.autoScrollStep(26.7f, end, end))
        // A grid without end content runs to its own end, as before.
        val plain = geometry(library(days = 4, perDay = 6))
        assertEquals(plain.maxScroll(300), GridOrder.autoScrollEnd(plain, 300))
    }

    @Test
    fun aShortBottomUpGridStartsAtTheTopWithItsEndContentBelow() {
        // A few photos and the Albums: the photos fit, so the grid starts at the top and the Albums follow.
        val shown = RowsWithEnds(rows(GridOrder.displayed(library(days = 1, perDay = 3), up)), top = false, end = true, bottomUp = true)
        val g = GridGeometry.build(shown, 4, 400, 4, 50, endPx = 2_000)
        assertEquals(0, GridOrder.startScroll(g, 1_000, up))
        assertTrue(GridOrder.isAtStart(g, 0, 1_000, up))
        assertEquals(ScrollTarget(0, 0), GridOrder.newestEnd(g, 1_000))
    }

    @Test
    fun theEndContentsHeightDoesNotMoveTheNewestEnd() {
        // It is measured after it first shows (placeholders, then tiles and Collections): the start stays put.
        val viewport = 1_000
        assertEquals(GridOrder.startScroll(photosUp(end = 1_000), viewport, up), GridOrder.startScroll(photosUp(end = 400), viewport, up))
        assertEquals(GridOrder.newestEnd(photosUp(end = 1_000), viewport), GridOrder.newestEnd(photosUp(end = 400), viewport))
    }

    @Test
    fun theEndsGoRoundTheRowsWithoutCopyingThem() {
        val base = rows(library(days = 2, perDay = 3))
        val down = RowsWithEnds(base, top = true, end = true, bottomUp = false)
        assertEquals(base.size + 2, down.size)
        assertEquals(listOf<Row>(Row.Top) + base + Row.End, down.toList())
        // Bottom-up both follow the newest photos: the top content under them, the end content below that.
        val up = RowsWithEnds(base, top = true, end = true, bottomUp = true)
        assertEquals(base + Row.Top + Row.End, up.toList())
        assertEquals(base + Row.End, RowsWithEnds(base, top = false, end = true, bottomUp = false).toList())
        assertEquals(base + Row.End, RowsWithEnds(base, top = false, end = true, bottomUp = true).toList())
        assertEquals(listOf<Row>(Row.Top) + base, RowsWithEnds(base, top = true, end = false, bottomUp = false).toList())
        assertEquals(base + Row.Top, RowsWithEnds(base, top = true, end = false, bottomUp = true).toList())
    }

    @Test
    fun aScrollerLetGoAtTheFarEndOfAGridWithEndContentStaysThere() {
        assertTrue(GridOrder.staysAtFarEnd(1f, down, hasEnd = true))
        // Anywhere else, or without end content, it lands on the month as before.
        assertFalse(GridOrder.staysAtFarEnd(0.99f, down, hasEnd = true))
        assertFalse(GridOrder.staysAtFarEnd(0f, down, hasEnd = true))
        // Bottom-up the end content is past the newest end: let go at either end, it lands on a month (the newest
        // photos at the bottom), never on the Albums.
        assertFalse(GridOrder.staysAtFarEnd(0f, up, hasEnd = true))
        assertFalse(GridOrder.staysAtFarEnd(1f, up, hasEnd = true))
        assertFalse(GridOrder.staysAtFarEnd(0.01f, up, hasEnd = true))
        assertFalse(GridOrder.staysAtFarEnd(1f, down, hasEnd = false))
        assertFalse(GridOrder.staysAtFarEnd(0f, up, hasEnd = false))
    }

    @Test
    fun aTopDownGridIsNeverMovedWhenItsPaddingOrLayoutChanges() {
        // Review r20-delta: at its far end a selection toolbar coming in moved it a row under the finger (P2-1), and a
        // grid that fits on screen counts as at its far end too, so short results jumped to their last row (P2-2).
        for (wasAtStart in listOf(true, false)) for (geometryChanged in listOf(true, false)) for (viewportChanged in listOf(true, false)) {
            for (selecting in listOf(true, false)) {
                assertFalse(GridOrder.keepsStart(down, wasAtStart, geometryChanged, viewportChanged, selecting))
            }
        }
    }

    @Test
    fun aBottomUpGridKeepsItsNewestEndButNotUnderAHeldFinger() {
        assertTrue("new photos", GridOrder.keepsStart(up, wasAtStart = true, geometryChanged = true, viewportChanged = false, selecting = false))
        assertTrue("a new padding", GridOrder.keepsStart(up, wasAtStart = true, geometryChanged = false, viewportChanged = true, selecting = false))
        assertTrue("new photos while selecting", GridOrder.keepsStart(up, wasAtStart = true, geometryChanged = true, viewportChanged = false, selecting = true))
        // The selection toolbar coming in changes only the padding: the grid stays under the finger.
        assertFalse(GridOrder.keepsStart(up, wasAtStart = true, geometryChanged = false, viewportChanged = true, selecting = true))
        // Scrolled away from the newest end, or nothing changed: left alone.
        assertFalse(GridOrder.keepsStart(up, wasAtStart = false, geometryChanged = true, viewportChanged = true, selecting = false))
        assertFalse(GridOrder.keepsStart(up, wasAtStart = true, geometryChanged = false, viewportChanged = false, selecting = false))
    }

    @Test
    fun theGridIsKeptAtItsStartOnlyThroughTheRule() {
        val grid = SourceScan.code(File(SourceScan.main, "ui/components/MediaGrid.kt"))
        val pin = """GridOrder.keepsStart(shownDirection, wasAtStart, geometry !== lastGeometry, viewportPx != placement.lastViewport, selecting)) plan = GridPlan.End"""
        assertEquals(1, Regex(Regex.escape(pin)).findAll(grid).count())
        // Being unable to scroll forward says nothing about where a grid is (it is also true when everything fits).
        assertFalse(grid.contains("canScrollForward"))
        // Drag-select auto-scroll goes through the rule (review 30 Dec).
        assertEquals(1, Regex(Regex.escape("GridMath.autoScrollStep(delta, geometry.scrollOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset), GridOrder.autoScrollEnd(geometry, viewport))")).findAll(grid).count())
        assertEquals(1, Regex(Regex.escape("touch.viewport = viewportPx")).findAll(grid).count())
        val gestures = SourceScan.code(File(SourceScan.main, "ui/components/GridGestures.kt"))
        assertEquals(1, Regex(Regex.escape("state.scrollBy(target.autoScrollStep(")).findAll(gestures).count())
        assertEquals(1, Regex("""state\.scrollBy\(""").findAll(gestures).count())
        // Only a finger that has moved auto-scrolls: one held still in the band (the toolbar raised it) leaves the grid be.
        assertEquals(1, Regex(Regex.escape("if (!dragged || autoScroll?.isActive == true || speed() == 0f) return")).findAll(gestures).count())
        assertEquals(1, Regex(Regex.escape("if (!dragged) dragged = GridMath.pastSlop(pointer.x - down.position.x, pointer.y - down.position.y, viewConfiguration.touchSlop)")).findAll(gestures).count())
        // The start edge, the viewer's return and the tab tapped again all use the newest end the rule works out.
        assertEquals(1, Regex(Regex.escape("val newest = if (bottomUp) GridOrder.newestEnd(geometry, viewportPx) else null")).findAll(grid).count())
        assertEquals(1, Regex(Regex.escape("GridOrder.startScroll(geometry, viewportPx, GridDirection.BOTTOM_UP)")).findAll(grid).count())
        assertEquals(1, Regex(Regex.escape("start?.find = { if (bottomUp) GridOrder.newestEnd(geometry, viewportPx) else null }")).findAll(grid).count())
    }

    @Test
    fun theEndContentsHeightOutlivesAVisitElsewhere() {
        // Review tabs-a P3-5: coming back to Photos, the geometry is built once with the measured height, not a guess first.
        val grid = SourceScan.code(File(SourceScan.main, "ui/components/MediaGrid.kt"))
        assertEquals(1, Regex("""var endContentPx by rememberSaveable \{ mutableIntStateOf\(-1\) \}""").findAll(grid).count())
    }
}
