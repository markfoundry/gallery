package com.markfoundry.gallery.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The coarse picture the rotate compares before and after: a turned picture must read as the turned original. */
class RotateProbeTest {
    private val n = DecodeProbe.N

    /** A picture 6 wide and 4 tall with a bright block at the top left, as the probe sees it. */
    private fun sample(): DecodeProbe = DecodeProbe(6, 4, IntArray(n * n) { i -> if (i / n < n / 2 && i % n < n / 2) 250 else (i % n) * 5 })

    private fun at(p: DecodeProbe, r: Int, c: Int) = p.cells[r * n + c]

    @Test
    fun aQuarterTurnToTheRightMovesTheTopLeftToTheTopRight() {
        val p = sample()
        val t = p.turned(90)
        assertEquals(4, t.width)
        assertEquals(6, t.height)
        assertEquals(250, at(t, 0, n - 1))
        assertEquals(at(p, n - 1, 0), at(t, 0, 0))
    }

    @Test
    fun aQuarterTurnToTheLeftMovesTheTopLeftToTheBottomLeft() {
        val t = sample().turned(-90)
        assertEquals(250, at(t, n - 1, 0))
    }

    @Test
    fun aHalfTurnMovesTheTopLeftToTheBottomRight() {
        val t = sample().turned(180)
        assertEquals(6, t.width)
        assertEquals(250, at(t, n - 1, n - 1))
    }

    @Test
    fun fourQuarterTurnsAreTheSamePicture() {
        val p = sample()
        val back = p.turned(90).turned(90).turned(90).turned(90)
        assertTrue(p.agrees(back, 0))
        assertTrue(p.turned(90).turned(-90).agrees(p, 0))
        assertTrue(p.turned(270).agrees(p.turned(-90), 0))
    }

    @Test
    fun theTurnedProbeAgreesOnlyWithItself() {
        val p = sample()
        assertTrue(p.turned(90).agrees(p.turned(90)))
        assertFalse(p.turned(90).agrees(p.turned(-90)))
        assertFalse(p.turned(90).agrees(p))
        assertFalse("different size", p.agrees(DecodeProbe(6, 5, p.cells)))
    }

    @Test
    fun smallDifferencesAreTolerated() {
        val p = sample()
        val noisy = DecodeProbe(p.width, p.height, IntArray(p.cells.size) { p.cells[it] + (if (it % 2 == 0) 3 else -3) })
        assertTrue(p.agrees(noisy, 6))
        assertFalse(p.agrees(noisy, 2))
    }

    @Test
    fun aFlatPictureCannotTellTheTurnsApartAndSaysSo() {
        val flat = DecodeProbe(5, 5, IntArray(n * n) { 100 })
        assertTrue(flat.isFlat())
        assertFalse(sample().isFlat())
    }

    @Test
    fun theCellsOfAPictureAreItsAreaAverages() {
        // 24 x 24 pixels, left half 0 and right half 240: every row of cells reads 0 on the left and 240 on the right.
        val p = DecodeProbe.of(24, 24) { x, _ -> if (x < 12) 0 else 240 }
        for (r in 0 until n) for (c in 0 until n) assertEquals(if (c < n / 2) 0 else 240, at(p, r, c))
    }

    @Test
    fun aKnownPictureTurnedRightIsTheKnownPixels() {
        // Stated by hand in KnownPixels, not computed by the probe: 1 2 3 / 4 5 6 turned right is 4 1 / 5 2 / 6 3.
        for (start in 0..3) {
            val shown = KnownPixels.probe(KnownPixels.SHOWN[start])
            assertCells("right from $start", KnownPixels.probe(KnownPixels.RIGHT_OF[start]), shown.turned(90))
            assertCells("left from $start", KnownPixels.probe(KnownPixels.LEFT_OF[start]), shown.turned(-90))
            assertCells("half from $start", KnownPixels.probe(KnownPixels.SHOWN[(start + 2) % 4]), shown.turned(180))
        }
    }

    private fun assertCells(what: String, expected: DecodeProbe, actual: DecodeProbe) {
        assertEquals("$what: width", expected.width, actual.width)
        assertEquals("$what: height", expected.height, actual.height)
        assertEquals(what, expected.cells.toList(), actual.cells.toList())
    }
}
