package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.ui.components.dot.DotFont
import com.markfoundry.gallery.ui.components.dot.DotPictograms
import com.markfoundry.gallery.ui.components.dot.LOADER_ORDER
import com.markfoundry.gallery.ui.components.dot.counterColumns
import com.markfoundry.gallery.ui.components.dot.counterPair
import com.markfoundry.gallery.ui.components.dot.progressLit
import com.markfoundry.gallery.ui.components.dot.sweepStart
import com.markfoundry.gallery.ui.components.dot.twinkleCell
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN-DOT 3.2 and 4: glyph and pictogram geometry, reveal buckets, and the maths of the animated dot parts. */
class DotKitTest {
    @Test
    fun everyGlyphIsFiveBySevenAndThereAreFortyNine() {
        assertEquals(49, DotFont.GLYPHS.size)
        for ((c, rows) in DotFont.GLYPHS) {
            val lines = rows.split(' ')
            assertEquals("$c rows", 7, lines.size)
            assertTrue("$c columns", lines.all { it.length == 5 && it.all { ch -> ch == '#' || ch == '.' } })
        }
        // 36 letters and digits, 13 symbols.
        assertEquals(36, DotFont.GLYPHS.keys.count { it.isLetterOrDigit() })
        assertEquals(('0'..'9').toSet() + ('A'..'Z').toSet(), DotFont.GLYPHS.keys.filter { it.isLetterOrDigit() }.toSet())
        assertTrue(DotFont.GLYPHS.getValue(' ').none { it == '#' })
    }

    @Test
    fun everyPictogramIsNineByNine() {
        assertEquals(setOf("photo", "lock", "trash", "heart", "search", "check"), DotPictograms.PICTOGRAMS.keys)
        for ((name, rows) in DotPictograms.PICTOGRAMS) {
            val lines = rows.split(' ')
            assertEquals("$name rows", 9, lines.size)
            assertTrue("$name columns", lines.all { it.length == 9 })
            val layout = DotPictograms.layout(name)!!
            assertEquals(81, layout.count + layout.ghost.size / 2)
            assertEquals(rows.count { it == '#' }, layout.count)
        }
        assertNull(DotPictograms.layout("folder"))
    }

    @Test
    fun aStringMeasuresSixPitchesPerLetterLessOneAndSevenHigh() {
        val l = DotFont.layout("24 DEC")
        assertEquals(6, l.chars)
        assertEquals(35, l.widthPitches)
        assertEquals(7, l.heightPitches)
        assertEquals(0, DotFont.widthPitches(0))
        assertEquals(5, DotFont.widthPitches(1))
        // Lit and ghost dots tile the whole 5 x 7 cell of every letter.
        assertEquals(6 * 35, l.count + l.ghost.size / 2)
    }

    @Test
    fun litDotsSitAtTheCentresOfTheGlyphCellsOfEachLetter() {
        val one = DotFont.layout("1")
        val expected = mutableSetOf<Pair<Int, Int>>()
        DotFont.GLYPHS.getValue('1').split(' ').forEachIndexed { r, line -> line.forEachIndexed { c, ch -> if (ch == '#') expected += c to r } }
        val got = (0 until one.count).map { one.cells[it * 2].toInt() to one.cells[it * 2 + 1].toInt() }.toSet()
        assertEquals(expected, got)
        for (i in 0 until one.count) {
            assertEquals(one.cells[i * 2] + 0.5f, one.lit[i * 2])
            assertEquals(one.cells[i * 2 + 1] + 0.5f, one.lit[i * 2 + 1])
        }
        // The second letter starts six pitches in.
        val ab = DotFont.layout("AB")
        val columns = (0 until ab.count).filter { ab.owner[it].toInt() == 1 }.map { ab.cells[it * 2].toInt() }
        assertTrue(columns.all { it in 6..10 })
    }

    @Test
    fun lowerCaseIsUpperCaseAndOtherScriptsAreNotSupported() {
        assertTrue(DotFont.supports("24 dec"))
        assertTrue(DotFont.supports("1,204%"))
        assertFalse(DotFont.supports("24 DÉC"))
        assertFalse(DotFont.supports("दिसंबर"))
        assertFalse(DotFont.supports(""))
        assertTrue(DotFont.layout("dec") === DotFont.layout("DEC"))
    }

    @Test
    fun revealBucketsRunAlongTheDiagonalAndCoverEveryDot() {
        val l = DotFont.layout("TODAY")
        assertEquals(l.count, l.bucketEnds.last())
        assertTrue(l.bucketEnds.toList().zipWithNext().all { (a, b) -> a <= b })
        assertEquals(0, l.revealed(0f))
        assertEquals(l.count, l.revealed(1f))
        assertEquals(l.bucketEnds[0], l.revealed(0.01f))
        assertEquals(l.bucketEnds[3], l.revealed(0.5f))
        // Dots are ordered by column + row, so each reveal is a diagonal wave from the top left.
        val sums = (0 until l.count).map { l.cells[it * 2] + l.cells[it * 2 + 1] }
        assertEquals(sums.sorted(), sums)
    }

    @Test
    fun glyphsAreOrderedByColumnForCountersAndByRowForTheBubble() {
        val g = DotFont.glyph('8')
        assertEquals(g.count, g.columnEnds.last())
        val cols = (0 until g.count).map { g.points[it * 2] }
        assertEquals(cols.sorted(), cols)
        val rows = (0 until g.count).map { g.rows[it * 2 + 1] }
        assertEquals(rows.sorted(), rows)
        assertEquals(g.count, g.rowEnds.last())
        assertArrayEquals(intArrayOf(0, 0, 0, 0, 0), DotFont.glyph(' ').columnEnds)
    }

    @Test
    fun counterSwapsWholeColumnsAndAlignsDigitsFromTheRight() {
        assertEquals(listOf(0, 1, 1, 2, 3, 4, 5, 5), listOf(0f, 0.1f, 0.2f, 0.3f, 0.5f, 0.7f, 0.9f, 1f).map(::counterColumns))
        assertEquals("  9" to "123", counterPair("9", "123"))
        assertEquals("1,204" to "  999", counterPair("1,204", "999"))
    }

    @Test
    fun progressLightsWholeDotsAndTheSweepCrossesTheRow() {
        assertEquals(listOf(0, 0, 11, 21, 22), listOf(0f, 0.04f, 0.5f, 0.99f, 1f).map { progressLit(it, 22) })
        assertEquals(22, progressLit(7f, 22))
        // The 3-dot window enters from the left edge and leaves past the right.
        assertEquals(-2, sweepStart(0, 22))
        assertEquals(20, sweepStart(22, 22))
        assertEquals(-2, sweepStart(25, 22))
    }

    @Test
    fun theLoaderChasesThePerimeterAndTheTwinkleVisitsEveryCell() {
        assertEquals(listOf(0, 1, 2, 5, 8, 7, 6, 3), LOADER_ORDER.toList())
        assertFalse(4 in LOADER_ORDER)
        assertEquals((0 until 81).toSet(), (0 until 81).map(::twinkleCell).toSet())
    }

    @Test
    fun emptyStateIconsFindTheirPictogram() {
        assertEquals("photo", DotPictograms.forIcon("Outlined.PhotoLibrary"))
        assertEquals("lock", DotPictograms.forIcon("Outlined.Lock"))
        assertEquals("trash", DotPictograms.forIcon("Outlined.DeleteOutline"))
        assertEquals("heart", DotPictograms.forIcon("Outlined.FavoriteBorder"))
        assertEquals("search", DotPictograms.forIcon("Outlined.SearchOff"))
        assertNull(DotPictograms.forIcon("Outlined.Face"))
    }
}
