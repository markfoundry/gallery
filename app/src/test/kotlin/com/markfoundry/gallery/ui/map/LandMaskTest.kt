package com.markfoundry.gallery.ui.map

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
    fun longitudeWrapsAndCellEdgesBelongToTheRightCell() {
        // 8 x 4 cells of 45 degrees. Land: all of row 0 (north), and in row 1 only column 0 (-180 to -135). Rows 2 and 3 are water.
        val m = LandMask.decode(encode(8, 4) { r, c -> r == 0 || (r == 1 && c == 0) })!!
        // 180 east is the same meridian as 180 west: the first column, not the last one (which is water in row 1).
        assertTrue("-180", m.isLand(20.0, -180.0))
        assertTrue("180 wraps to column 0", m.isLand(20.0, 180.0))
        assertFalse("just west of 180 east is the last column", m.isLand(20.0, 179.9))
        assertFalse("just west of -180 is the last column too", m.isLand(20.0, -180.1))
        assertTrue("a whole turn round", m.isLand(20.0, 540.0))
        assertTrue("a whole turn the other way", m.isLand(20.0, -540.0))
        assertFalse("column 1 is water", m.isLand(20.0, -134.0))
        // The poles are the first and last row, and latitudes past them stay there.
        assertTrue("north pole", m.isLand(90.0, 10.0))
        assertTrue("past the north pole", m.isLand(95.0, 10.0))
        assertFalse("south pole", m.isLand(-90.0, 10.0))
        assertFalse("past the south pole", m.isLand(-95.0, 10.0))
        // A row owns its north edge and not its south edge: 45 north is the top of row 1 (water at column 4), 0 the top of row 2.
        assertTrue("just north of the 45th parallel is row 0", m.isLand(45.01, 0.0))
        assertFalse("the 45th parallel itself is row 1", m.isLand(45.0, 0.0))
        assertTrue("row 1, column 0", m.isLand(0.01, -170.0))
        assertFalse("the equator itself is row 2", m.isLand(0.0, -170.0))
    }

    @Test
    fun theShippedMaskWrapsAtTheAntimeridianLikeTheMapDoes() {
        // Chukotka at 66 north: land just west of 180 east (cell 1439), water just east of 180 west (cell 0). Where the
        // two differ, a wrap into the wrong column shows as the wrong answer.
        val m = mask()
        assertTrue("179.9 east", m.isLand(66.0, 179.9))
        assertFalse("179.9 west", m.isLand(66.0, -179.9))
        assertFalse("180 is the first column", m.isLand(66.0, 180.0))
        assertFalse("-180 is the first column", m.isLand(66.0, -180.0))
        assertTrue("a hair west of -180 is the last column", m.isLand(66.0, -180.1))
        assertFalse("a whole turn round", m.isLand(66.0, 540.0))
        // At 67 north it is land on both sides.
        assertTrue(m.isLand(67.0, 179.9) && m.isLand(67.0, -179.9) && m.isLand(67.0, 180.0))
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
        assertSame("made once", m.level(1), m.level(1))
        assertSame("past the last level is the last level", m.level(LandMask.MAX_LEVEL), m.level(99))
    }
}
