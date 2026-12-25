package com.markfoundry.gallery.ui.map

import kotlin.math.floor

/**
 * The land dots of the map: which cells of the [LandGrid] to draw, where they fall on the canvas and how big they are.
 * Everything here is arithmetic on arrays: [collect] writes into a buffer the screen keeps, so drawing a frame
 * allocates nothing.
 */
object LandDots {
    /** The cell of level 0 of the shipped mask, in degrees (`tools/land_mask.py` default; `LandMaskTest` pins it). */
    const val BASE_CELL_DEG = 0.25

    /** The finest mask level whose dots are at least [minPitchPx] apart at [scalePxPerDeg] pixels per degree. */
    fun levelFor(scalePxPerDeg: Double, minPitchPx: Float): Int {
        for (k in 0 until LandMask.MAX_LEVEL) if (BASE_CELL_DEG * (1 shl k) * scalePxPerDeg >= minPitchPx) return k
        return LandMask.MAX_LEVEL
    }

    /**
     * Writes the x, y pixel of the centre of every land cell of [grid] that falls within [margin] pixels of the
     * [width] x [height] canvas into [out] (pairs), north to south and west to east, and returns how many dots that is.
     * Stops when [out] is full. Only the rows and columns the canvas touches are looked at.
     */
    fun collect(grid: LandGrid, view: MapView, width: Float, height: Float, margin: Float, out: FloatArray): Int {
        val capacity = out.size / 2
        if (capacity == 0) return 0
        val cell = grid.cellDeg
        val west = view.lon(-margin, width)
        val east = view.lon(width + margin, width)
        val north = view.lat(-margin, height)
        val south = view.lat(height + margin, height)
        val firstCol = floor((west + 180.0) / cell).toInt().coerceAtLeast(0)
        val lastCol = floor((east + 180.0) / cell).toInt().coerceAtMost(grid.cols - 1)
        val firstRow = floor((90.0 - north) / cell).toInt().coerceAtLeast(0)
        val lastRow = floor((90.0 - south) / cell).toInt().coerceAtMost(grid.rows - 1)
        if (firstCol > lastCol || firstRow > lastRow) return 0
        val step = cell * view.scale
        val x0 = view.x(grid.centerLon(0), width)
        val minX = -margin.toDouble()
        val maxX = width + margin.toDouble()
        val minY = -margin.toDouble()
        val maxY = height + margin.toDouble()
        var n = 0
        for (r in firstRow..lastRow) {
            val y = view.y(grid.centerLat(r), height)
            if (y < minY || y > maxY) continue
            for (c in firstCol..lastCol) {
                if (!grid.isLandCell(r, c)) continue
                val x = x0 + c * step
                if (x < minX || x > maxX) continue
                out[2 * n] = x.toFloat()
                out[2 * n + 1] = y.toFloat()
                if (++n == capacity) return n
            }
        }
        return n
    }

    /**
     * How strongly dots draw (0 to 1) when they are [pitchPx] apart: full strength up to [fadeFromPx], then fading
     * linearly to nothing at [fadeToPx]. Past the finest grid, zooming in only pulls the same dots apart; they fade
     * rather than turn into a few huge discs.
     */
    fun strength(pitchPx: Float, fadeFromPx: Float, fadeToPx: Float): Float = when {
        pitchPx <= fadeFromPx -> 1f
        pitchPx >= fadeToPx -> 0f
        else -> (fadeToPx - pitchPx) / (fadeToPx - fadeFromPx)
    }

    /** A dot's diameter: [share] of the spacing, kept between [minPx] and [maxPx]. */
    fun diameter(pitchPx: Float, share: Float, minPx: Float, maxPx: Float): Float = (pitchPx * share).coerceIn(minPx, maxPx)
}
