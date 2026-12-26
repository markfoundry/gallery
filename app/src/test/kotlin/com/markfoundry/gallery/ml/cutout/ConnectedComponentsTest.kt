package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectedComponentsTest {
    /** A mask from rows of text: `#` is set. */
    private fun mask(vararg rows: String): BooleanArray = rows.flatMap { r -> r.map { it == '#' } }.toBooleanArray()

    private fun label(vararg rows: String) = ConnectedComponents.label(mask(*rows), rows[0].length, rows.size)

    @Test
    fun twoSeparateBlobsGetTwoLabelsInRasterOrderWithTheirAreasAndBoxes() {
        val l = label(
            "##....",
            "##..##",
            "....##",
        )
        assertEquals(2, l.count)
        assertEquals(4, l.area(1))
        assertEquals(4, l.area(2))
        assertEquals(PixelRect(0, 0, 2, 2), l.box(1))
        assertEquals(PixelRect(4, 1, 6, 3), l.box(2))
        assertEquals(1, l.labels[0])
        assertEquals(2, l.labels[1 * 6 + 4])
        assertEquals(0, l.labels[2])
    }

    @Test
    fun aDiagonalTouchDoesNotJoinTwoParts() {
        val l = label(
            "#..",
            ".#.",
            "..#",
        )
        assertEquals(3, l.count)
    }

    @Test
    fun aUShapeThatMeetsAtTheBottomIsOnePartEvenThoughItsArmsStartedAsTwo() {
        val l = label(
            "#.#",
            "#.#",
            "###",
        )
        assertEquals(1, l.count)
        assertEquals(7, l.area(1))
        assertEquals(PixelRect(0, 0, 3, 3), l.box(1))
        assertTrue(l.labels.all { it == 0 || it == 1 })
    }

    @Test
    fun labelsAreConsecutiveWhateverTheMergeOrder() {
        val l = label(
            "#.#.#",
            "#.#.#",
            "#####",
            ".....",
            "#...#",
        )
        assertEquals(3, l.count)
        assertEquals(listOf(1, 2, 3), (1..l.count).toList())
        assertEquals(11, l.area(1))
        assertEquals(1, l.area(2))
        assertEquals(1, l.area(3))
    }

    @Test
    fun anEmptyMaskHasNoParts() {
        val l = label("....", "....")
        assertEquals(0, l.count)
    }

    @Test
    fun aCheckerboardOfIsolatedCellsDoesNotOverflowTheLabelTable() {
        val w = 33
        val h = 33
        val m = BooleanArray(w * h) { (it % w + it / w) % 2 == 0 }
        val l = ConnectedComponents.label(m, w, h)
        assertEquals(m.count { it }, l.count)
    }

    @Test
    fun touchesEdgeSeesTheFrame() {
        val l = label(
            "....",
            ".##.",
            ".##.",
            "...#",
        )
        assertFalse(l.touchesEdge(1))
        assertTrue(l.touchesEdge(2))
    }
}
