package com.markfoundry.gallery.ui.map

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LandMaskTest {
    private val asset = File("src/main/assets/map/land_0p25.bin")

    private fun mask(): LandMask = LandMask.decode(asset.readBytes())!!

    /** "LND1", cols, rows, then bits row-major, most significant bit first (tools/land_mask.py). */
    private fun encode(cols: Int, rows: Int, land: (row: Int, col: Int) -> Boolean): ByteArray {
        val bits = ByteArray((cols * rows + 7) / 8)
        for (r in 0 until rows) for (c in 0 until cols) if (land(r, c)) {
            val i = r * cols + c
            bits[i shr 3] = (bits[i shr 3].toInt() or (0x80 shr (i and 7))).toByte()
        }
        return "LND1".toByteArray() + byteArrayOf((cols shr 8).toByte(), cols.toByte(), (rows shr 8).toByte(), rows.toByte()) + bits
    }

    @Test
    fun knownPlacesOnTheShippedMask() {
        val m = mask()
        assertTrue("Delhi", m.isLand(28.6, 77.2))
        assertTrue("Sydney", m.isLand(-33.87, 151.21))
        assertTrue("Reykjavik", m.isLand(64.15, -21.94))
        assertTrue("Paris", m.isLand(48.85, 2.35))
        assertTrue("Antarctica", m.isLand(-80.0, 0.0))
        assertFalse("mid Atlantic", m.isLand(0.0, -30.0))
        assertFalse("Gulf of Guinea", m.isLand(0.0, 0.0))
        assertFalse("Ionian Sea", m.isLand(35.0, 18.0))
        assertFalse("open Pacific", m.isLand(0.0, -150.0))
    }

    @Test
    fun theCaspianIsTheOnlyLakeCutOut() {
        // Natural Earth's 110m land has the Caspian Sea as a hole and leaves every other lake as land: the Great Lakes
        // and Lake Victoria read as land. A photo on a lake shore still sits on a land dot, which is what we want.
        val m = mask()
        assertFalse("Caspian Sea", m.isLand(42.0, 50.0))
        assertTrue("Lake Victoria", m.isLand(-1.0, 33.0))
        assertTrue("Lake Michigan", m.isLand(44.0, -87.0))
    }

    @Test
    fun theWorldWrapsAndTheEdgesAreCells() {
        val m = mask()
        assertEquals(m.isLand(-80.0, -180.0), m.isLand(-80.0, 180.0))
        assertEquals(m.isLand(10.0, 20.0), m.isLand(10.0, 380.0))
        assertEquals(m.isLand(10.0, 20.0), m.isLand(10.0, -340.0))
        // The poles are the first and last row, not out of range.
        assertEquals(m.isLand(89.9, 0.0), m.isLand(90.0, 0.0))
        assertEquals(m.isLand(-89.9, 0.0), m.isLand(-90.0, 0.0))
        assertTrue("south pole", m.isLand(-90.0, 10.0))
    }

    @Test
    fun landShareOfTheShippedMaskIsPlausible() {
        val m = mask()
        assertEquals(1440, m.cols)
        assertEquals(720, m.rows)
        assertEquals(0.25, m.cellDeg, 1e-12)
        var land = 0
        for (r in 0 until m.rows) for (c in 0 until m.cols) if (m.isLandCell(r, c)) land++
        // Equirectangular cells over-count the polar land: a third of the cells, not the 29% of Earth's area.
        assertTrue("land share ${land / (m.cols * m.rows).toDouble()}", land in (m.cols * m.rows * 0.30).toInt()..(m.cols * m.rows * 0.36).toInt())
    }

    @Test
    fun decodeReadsBitsMostSignificantFirst() {
        // 8 x 4 cells, 45 degrees each; land where row + col is even.
        val m = LandMask.decode(encode(8, 4) { r, c -> (r + c) % 2 == 0 })!!
        assertEquals(8, m.cols)
        assertEquals(4, m.rows)
        assertEquals(45.0, m.cellDeg, 1e-12)
        for (r in 0 until 4) for (c in 0 until 8) assertEquals("$r,$c", (r + c) % 2 == 0, m.isLandCell(r, c))
        // Row 0 is the north: latitude 80 is in row 0, longitude -170 in column 0.
        assertTrue(m.isLand(80.0, -170.0))
        assertFalse(m.isLand(80.0, -120.0))
        assertFalse(m.isLand(-80.0, -170.0))
    }

    @Test
    fun decodeRefusesAnythingThatIsNotAMask() {
        val good = encode(8, 4) { _, _ -> true }
        assertNotNull(LandMask.decode(good))
        assertNull(LandMask.decode(ByteArray(0)))
        assertNull(LandMask.decode(good.copyOf(good.size - 1)))
        assertNull(LandMask.decode(good + byteArrayOf(0)))
        assertNull(LandMask.decode(good.clone().also { it[0] = 'X'.code.toByte() }))
        // Cells must be square: twice as many columns as rows.
        assertNull(LandMask.decode(encode(8, 8) { _, _ -> true }))
        assertNull(LandMask.decode(encode(0, 0) { _, _ -> true }))
    }

    @Test
    fun coarseLevelsVoteByCoverage() {
        // 8 x 4 cells; a 2 x 2 block is land when at least half of its four cells are.
        val m = LandMask.decode(encode(8, 4) { r, c -> (r < 2 && c < 2) || (r == 0 && c == 2) || (r == 2 && (c == 4 || c == 5)) })!!
        val level1 = m.level(1)
        assertEquals(4, level1.cols)
        assertEquals(2, level1.rows)
        assertEquals(90.0, level1.cellDeg, 1e-12)
        assertTrue("full block", level1.isLandCell(0, 0))
        assertFalse("one of four", level1.isLandCell(0, 1))
        assertTrue("two of four", level1.isLandCell(1, 2))
        assertFalse("empty block", level1.isLandCell(1, 0))
        // Level 0 is the mask itself; a level past the last that divides evenly stays one cell wide.
        assertEquals(8, m.level(0).cols)
        assertEquals(1, m.level(3).cols)
        assertEquals(m.level(1), m.level(1))
    }
}
