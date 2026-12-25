package com.markfoundry.gallery.ui.map

import kotlin.math.floor

/**
 * One grid of land cells over the whole world, equirectangular, row 0 at the north and column 0 at the west.
 * [cellDeg] is the cell's side in degrees. A cell on the last row may be cut short by the south pole.
 */
class LandGrid internal constructor(val cols: Int, val rows: Int, val cellDeg: Double, private val land: BooleanArray) {
    fun isLandCell(row: Int, col: Int): Boolean = land[row * cols + col]

    /** Whether the cell holding [lat], [lon] is land. Longitude wraps; latitude beyond the poles stays in the first or last row. */
    fun isLand(lat: Double, lon: Double): Boolean = land[rowOf(lat) * cols + colOf(lon)]

    /** Latitude of the middle of row [row]'s cell (the last row stops at the pole, so its middle is nearer the equator). */
    fun centerLat(row: Int): Double {
        val top = 90.0 - row * cellDeg
        return (top + maxOf(-90.0, top - cellDeg)) / 2
    }

    fun centerLon(col: Int): Double = -180.0 + (col + 0.5) * cellDeg

    fun rowOf(lat: Double): Int = floor((90.0 - lat) / cellDeg).toInt().coerceIn(0, rows - 1)

    fun colOf(lon: Double): Int {
        val wrapped = ((lon + 180.0) % 360.0 + 360.0) % 360.0
        return floor(wrapped / cellDeg).toInt().coerceIn(0, cols - 1)
    }
}

/**
 * The land mask the Map screen draws its dots from: Natural Earth 110m land (public domain) turned into one bit per
 * 0.25 degree cell by `tools/land_mask.py` (`assets/map/land_0p25.bin`, "LND1" header, 129,608 bytes). A set bit means
 * the cell's centre is on land. The Caspian Sea is cut out of the source; every other lake is land.
 *
 * Coarser grids ([level]) are made once, here: level k has cells 2^k times wider and a cell is land when at least half
 * of the cells under it are. The dot map picks the level whose cell is nearest the dot spacing it wants on screen.
 */
class LandMask private constructor(private val levels: Array<LandGrid>) {
    private val base: LandGrid get() = levels[0]
    val cols: Int get() = base.cols
    val rows: Int get() = base.rows
    val cellDeg: Double get() = base.cellDeg

    fun isLandCell(row: Int, col: Int): Boolean = base.isLandCell(row, col)

    fun isLand(lat: Double, lon: Double): Boolean = base.isLand(lat, lon)

    /** The grid with cells 2^[k] times the mask's, for [k] in 0..[MAX_LEVEL] (more is the same as the last). */
    fun level(k: Int): LandGrid = levels[k.coerceIn(0, MAX_LEVEL)]

    companion object {
        const val ASSET = "map/land_0p25.bin"

        /** 0.25 degree cells up to 8 degree cells: dots 4 to 8 dp apart cover a world 1 dp per degree wide. */
        const val MAX_LEVEL = 5

        private const val HEADER = 8

        /** Null for anything that is not a whole mask written by the tool. */
        fun decode(bytes: ByteArray): LandMask? {
            if (bytes.size < HEADER) return null
            if (bytes[0] != 'L'.code.toByte() || bytes[1] != 'N'.code.toByte() || bytes[2] != 'D'.code.toByte() || bytes[3] != '1'.code.toByte()) return null
            val cols = ((bytes[4].toInt() and 0xff) shl 8) or (bytes[5].toInt() and 0xff)
            val rows = ((bytes[6].toInt() and 0xff) shl 8) or (bytes[7].toInt() and 0xff)
            // Square cells: the world is twice as wide as it is tall.
            if (cols == 0 || rows == 0 || cols != rows * 2) return null
            val cells = cols * rows
            if (bytes.size != HEADER + (cells + 7) / 8) return null
            val land = BooleanArray(cells) { i -> (bytes[HEADER + (i shr 3)].toInt() shr (7 - (i and 7))) and 1 == 1 }
            val first = LandGrid(cols, rows, 360.0 / cols, land)
            val levels = ArrayList<LandGrid>(MAX_LEVEL + 1)
            levels += first
            for (k in 1..MAX_LEVEL) levels += coarser(levels[k - 1], first.cellDeg * (1 shl k))
            return LandMask(levels.toTypedArray())
        }

        /** [from] with every 2 x 2 block merged into one cell (edge blocks may have fewer cells). */
        private fun coarser(from: LandGrid, cellDeg: Double): LandGrid {
            val cols = (from.cols + 1) / 2
            val rows = (from.rows + 1) / 2
            val land = BooleanArray(cols * rows)
            for (r in 0 until rows) for (c in 0 until cols) {
                var on = 0
                var all = 0
                for (dr in 0..1) for (dc in 0..1) {
                    val rr = r * 2 + dr
                    val cc = c * 2 + dc
                    if (rr >= from.rows || cc >= from.cols) continue
                    all++
                    if (from.isLandCell(rr, cc)) on++
                }
                land[r * cols + c] = on * 2 >= all
            }
            return LandGrid(cols, rows, cellDeg, land)
        }
    }
}
