package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubjectPickerTest {
    private val g = 40

    /** A grid with filled rectangles (left, top, right, bottom exclusive) as the matte at 1.0. */
    private fun grid(vararg rects: IntArray): Labeling {
        val m = BooleanArray(g * g)
        for (r in rects) for (y in r[1] until r[3]) for (x in r[0] until r[2]) m[y * g + x] = true
        return ConnectedComponents.label(m, g, g)
    }

    /** Cells are 1 x 1 in the unit of the slop unless a test says otherwise. */
    private fun pick(l: Labeling, x: Float, y: Float, slop: Float, cellW: Float = 1f, cellH: Float = 1f) = SubjectPicker.choose(l, x, y, cellW, cellH, slop)

    @Test
    fun aPressInsideASubjectPicksItEvenWhenAnotherIsLarger() {
        val l = grid(intArrayOf(2, 2, 12, 12), intArrayOf(20, 20, 38, 38))
        assertEquals(1, pick(l, 5.5f, 5.5f, 3f))
        assertEquals(2, pick(l, 30.5f, 30.5f, 3f))
    }

    @Test
    fun aPressNearASubjectWithinTheSlopPicksTheNearestOne() {
        val l = grid(intArrayOf(2, 2, 12, 12), intArrayOf(20, 2, 30, 12))
        // 2 cells right of the first one's edge (x = 12), 8 from the second.
        assertEquals(1, pick(l, 14f, 6f, 3f))
        assertEquals(2, pick(l, 18f, 6f, 3f))
    }

    @Test
    fun aPressOnTheBackgroundFarFromEverythingPicksNothing() {
        val l = grid(intArrayOf(2, 2, 12, 12))
        assertNull(pick(l, 30f, 30f, 3f))
    }

    @Test
    fun theSlopIsThePhotosUnitNotTheCellsUnit() {
        // The cells are twice as wide as tall (a 2:1 photo squashed to a square grid): 3 cells to the right is 6 units away, 3 below is 3.
        val l = grid(intArrayOf(10, 10, 20, 20))
        val x = 23f // 3 cells from the right edge (x = 20)
        assertNull("6 units away is out of a 5-unit slop", pick(l, x, 15f, 5f, cellW = 2f, cellH = 1f))
        assertEquals(1, pick(l, x, 15f, 7f, cellW = 2f, cellH = 1f))
        val y = 23f // 3 cells below the bottom edge (y = 20)
        assertEquals("3 units away is inside a 5-unit slop", 1, pick(l, 15f, y, 5f, cellW = 2f, cellH = 1f))
    }

    @Test
    fun aSpeckIsASubjectOnlyWhenTheFingerIsOnIt() {
        // 40 x 40 = 1600 cells: 0.3% is 4.8 cells. A 2 x 2 speck (4 cells) is below it, a 3 x 2 part (6 cells) is above.
        val l = grid(intArrayOf(2, 2, 4, 4), intArrayOf(20, 20, 23, 22), intArrayOf(30, 30, 38, 38))
        assertEquals("on the speck: it is what is lifted", 1, pick(l, 3f, 3f, 2f))
        assertNull("next to the speck, within the slop: nothing", pick(l, 5.5f, 3f, 2f))
        assertEquals(2, pick(l, 21f, 21f, 2f))
        val keep = SubjectPicker.keepers(l)
        assertEquals("the speck is still not a keeper", listOf(false, false, true, true), keep.toList())
    }

    @Test
    fun aPressBesideASpeckNextToARealSubjectPicksTheSubjectWithinTheSlop() {
        val l = grid(intArrayOf(2, 2, 4, 4), intArrayOf(6, 2, 16, 12))
        assertEquals(2, pick(l, 4.5f, 3f, 4f))
        assertEquals("on the speck itself, the speck", 1, pick(l, 3f, 3f, 4f))
    }

    @Test
    fun equallyNearSubjectsTieToTheBiggerThenTheLowerLabel() {
        // Two parts 4 cells either side of the press at x = 20: the first is 6 x 10, the second 8 x 10.
        val bigger = grid(intArrayOf(10, 5, 16, 15), intArrayOf(24, 5, 32, 15))
        assertEquals(2, pick(bigger, 20f, 10f, 6f))
        val equal = grid(intArrayOf(10, 5, 16, 15), intArrayOf(24, 5, 30, 15))
        assertEquals(1, pick(equal, 20f, 10f, 6f))
    }

    @Test
    fun theLargestSkipsSpecksAndIsNullWithoutASubject() {
        val l = grid(intArrayOf(2, 2, 4, 4), intArrayOf(20, 20, 30, 30), intArrayOf(5, 30, 9, 34))
        assertEquals(2, SubjectPicker.largest(l))
        assertNull(SubjectPicker.largest(grid()))
    }

    @Test
    fun theMaskIsTheMatteAtHalf() {
        val m = floatArrayOf(0.49f, 0.5f, 0.9f, 0f)
        assertEquals(listOf(false, true, true, false), SubjectPicker.mask(m).toList())
        assertTrue(SubjectPicker.THRESHOLD == 0.5f)
    }

    @Test
    fun anAnchorIsAlwaysOnThePartEvenWhenTheBoxCentreIsNot() {
        // A C: a 12 x 12 block with a 6 x 6 hole cut in from the right, so the centre of its box (cell 14, 14) is empty.
        val m = BooleanArray(g * g)
        for (y in 8 until 20) for (x in 8 until 20) m[y * g + x] = true
        for (y in 11 until 17) for (x in 11 until 20) m[y * g + x] = false
        val l = ConnectedComponents.label(m, g, g)
        assertEquals(1, l.count)
        val a = SubjectPicker.anchor(l, 1)!!
        val cell = (a.v * g).toInt() * g + (a.u * g).toInt()
        assertEquals("the anchor is a cell of the C", 1, l.labels[cell])
        assertEquals("a press at the anchor picks the C again", 1, SubjectPicker.choose(l, a.u * g, a.v * g, 1f, 1f, a.slopOfLong))
        assertNull("the box centre is background", pick(l, 14f, 14f, 0f))
    }

    @Test
    fun theAnchorIsTheCellOfThePartNearestTheCentreOfItsBox() {
        val l = grid(intArrayOf(10, 10, 20, 14))
        val a = SubjectPicker.anchor(l, 1)!!
        // Box 10..20 by 10..14: centre (15, 12); the nearest cells are (14 or 15, 11 or 12): the first met is (14, 11).
        assertEquals((14 + 0.5f) / g, a.u, 1e-6f)
        assertEquals((11 + 0.5f) / g, a.v, 1e-6f)
        assertNull(SubjectPicker.anchor(l, 0))
        assertNull(SubjectPicker.anchor(l, 2))
    }
}
