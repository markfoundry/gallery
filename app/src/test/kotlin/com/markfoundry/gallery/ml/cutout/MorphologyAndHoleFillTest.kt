package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MorphologyAndHoleFillTest {
    private fun mask(vararg rows: String): BooleanArray = rows.flatMap { r -> r.map { it == '#' } }.toBooleanArray()
    private fun text(m: BooleanArray, w: Int): List<String> = m.toList().chunked(w).map { r -> r.joinToString("") { if (it) "#" else "." } }

    @Test
    fun dilateGrowsByTheRadiusInEveryDirection() {
        val m = mask(
            ".....",
            ".....",
            "..#..",
            ".....",
            ".....",
        )
        assertEquals(
            listOf(".....", ".###.", ".###.", ".###.", "....."),
            text(Morphology.dilate(m, 5, 5, 1), 5),
        )
    }

    @Test
    fun erodeShrinksAndAnEdgeOfThePictureIsNotAnEdgeOfTheSubject() {
        val m = mask(
            "#####",
            "#####",
            "#####",
            "..###",
            "..###",
        )
        // Rows 0 and 1 keep every cell (the frame is not an edge); the gap at the lower left eats one cell off the subject beside it.
        assertEquals(
            listOf("#####", "#####", "...##", "...##", "...##"),
            text(Morphology.erode(m, 5, 5, 1), 5),
        )
    }

    @Test
    fun radiusZeroCopies() {
        val m = mask("#.#")
        val d = Morphology.dilate(m, 3, 1, 0)
        assertEquals(m.toList(), d.toList())
        assertFalse(m === d)
    }

    @Test
    fun aSmallPocketInsideTheSubjectIsFilled() {
        // 20 x 20 subject (400 cells) with a 1-cell pocket: 1 <= 0.2% of 399 is false (0.8), so use a bigger subject.
        val w = 60
        val m = BooleanArray(w * w)
        for (y in 5 until 55) for (x in 5 until 55) m[y * w + x] = true // 2500 cells; 0.2% = 5
        m[20 * w + 20] = false
        m[20 * w + 21] = false // a pocket of 2 cells
        val filled = HoleFill.fill(m, w, w)
        assertTrue(filled[20 * w + 20] && filled[20 * w + 21])
        assertFalse("the input is not changed", m[20 * w + 20])
    }

    @Test
    fun aBigGapIsKeptAndSoIsAPocketThatReachesTheEdgeOfThePicture() {
        val w = 60
        val m = BooleanArray(w * w)
        for (y in 0 until 50) for (x in 0 until 50) m[y * w + x] = true // a subject in the corner, 2500 cells; 0.2% is 5
        // A 6 x 6 hole (36 cells) is over 0.2% of the area.
        for (y in 20 until 26) for (x in 20 until 26) m[y * w + x] = false
        // Two background cells at the left edge of the picture: small, but open to what is outside the frame.
        m[30 * w + 0] = false
        m[30 * w + 1] = false
        // And a small pocket inside, which is filled.
        m[40 * w + 40] = false
        val filled = HoleFill.fill(m, w, w)
        assertFalse("the big gap stays", filled[22 * w + 22])
        assertFalse("a pocket on the frame stays", filled[30 * w + 0])
        assertTrue("the enclosed speck is closed", filled[40 * w + 40])
    }

    @Test
    fun aMaskWithNothingInItIsReturnedAsIs() {
        val m = BooleanArray(16)
        assertEquals(m.toList(), HoleFill.fill(m, 4, 4).toList())
    }
}
