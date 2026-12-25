package com.markfoundry.gallery.actions

import kotlin.math.abs

/**
 * A coarse picture of what the phone's decoder shows of a file: its displayed size and the brightness of [N] x [N]
 * areas. The rotate compares the probe of the rotated file with the original's, turned the same way: a file whose
 * `irot` was patched wrongly, or that the decoder reads differently than expected, does not agree. [cells] are
 * row by row, 0..255.
 */
class DecodeProbe(val width: Int, val height: Int, val cells: IntArray) {
    init {
        require(cells.size == N * N) { "DecodeProbe: ${cells.size} cells" }
    }

    /** This picture turned [degrees] clockwise (a multiple of 90). */
    fun turned(degrees: Int): DecodeProbe {
        require(degrees % 90 == 0) { "DecodeProbe.turned: $degrees is not a quarter turn" }
        var p = this
        repeat(Math.floorMod(degrees / 90, 4)) { p = p.clockwise() }
        return p
    }

    private fun clockwise() = DecodeProbe(height, width, IntArray(N * N) { i -> cells[(N - 1 - i % N) * N + i / N] })

    /** Same displayed size, and the areas differ by [tolerance] on average or less. */
    fun agrees(other: DecodeProbe, tolerance: Int = 10): Boolean {
        if (width != other.width || height != other.height) return false
        var sum = 0L
        for (i in cells.indices) sum += abs(cells[i] - other.cells[i])
        return sum <= tolerance.toLong() * cells.size
    }

    /** Every area is about the same: turning it cannot be told apart from not turning it. */
    fun isFlat(spread: Int = 6): Boolean = (cells.max() - cells.min()) <= spread

    companion object {
        const val N = 12

        /** The probe of a [width] x [height] picture whose brightness at a pixel is [luma] (0..255). */
        fun of(width: Int, height: Int, luma: (x: Int, y: Int) -> Int): DecodeProbe {
            val cells = IntArray(N * N)
            for (r in 0 until N) {
                val y0 = r * height / N
                val y1 = maxOf(y0 + 1, (r + 1) * height / N).coerceAtMost(height)
                for (c in 0 until N) {
                    val x0 = c * width / N
                    val x1 = maxOf(x0 + 1, (c + 1) * width / N).coerceAtMost(width)
                    var sum = 0L
                    var n = 0
                    for (y in y0 until y1) for (x in x0 until x1) {
                        sum += luma(x.coerceAtMost(width - 1), y.coerceAtMost(height - 1))
                        n++
                    }
                    cells[r * N + c] = if (n == 0) 0 else (sum / n).toInt()
                }
            }
            return DecodeProbe(width, height, cells)
        }
    }
}
