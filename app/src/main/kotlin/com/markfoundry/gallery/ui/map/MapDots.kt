package com.markfoundry.gallery.ui.map

import com.markfoundry.gallery.domain.ClusterLevel
import com.markfoundry.gallery.domain.MapSummary
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** Sizes and labels of the photo dots, and finding the one under a finger. */
object MapDots {
    /** A cluster's dot radius on the log scale between a single photo ([minPx]) and the biggest cluster ([maxPx]). */
    fun radius(count: Int, maxCount: Int, minPx: Float, maxPx: Float): Float {
        if (count <= 1) return minPx
        // A map of a few photos should not start at full size: the scale is at least that of eight photos.
        val t = (ln(count.toDouble()) / ln(maxOf(maxCount, SMALL_SCALE).toDouble())).coerceIn(0.0, 1.0)
        return minPx + (maxPx - minPx) * t.toFloat()
    }

    /** The number inside a dot: nothing for one photo, "42", "1.2k", "48k". */
    fun label(count: Int): String = when {
        count <= 1 -> ""
        count < 1000 -> count.toString()
        else -> {
            val thousands = count / 1000.0
            if (thousands < 9.95) "%.1fk".format(java.util.Locale.US, thousands).replace(".0k", "k") else "${thousands.roundToInt()}k"
        }
    }

    private const val SMALL_SCALE = 8
}

/** Picking the dot a tap landed on. */
object MapHit {
    /**
     * The cluster among `idx[0 until n]` (the ones on screen) whose dot, grown by [slopPx], holds ([x], [y]); the one
     * with the nearest centre when dots overlap; -1 when the tap fell on empty map. [radiusOf] gives a cluster's dot radius in pixels.
     */
    fun nearest(
        level: ClusterLevel, idx: IntArray, n: Int, view: MapView, width: Float, height: Float,
        x: Float, y: Float, slopPx: Float, radiusOf: (cluster: Int) -> Float,
    ): Int {
        var best = -1
        var bestDistance = Double.MAX_VALUE
        for (k in 0 until n) {
            val i = idx[k]
            val dx = view.x(level.lon[i].toDouble(), width) - x
            val dy = view.y(level.lat[i].toDouble(), height) - y
            val reach = radiusOf(i) + slopPx
            val d2 = dx * dx + dy * dy
            if (d2 <= reach.toDouble() * reach && d2 < bestDistance) {
                best = i
                bestDistance = d2
            }
        }
        return best
    }

    /**
     * The cluster of [level] under a tap at ([x], [y]) on a [width] x [height] canvas showing [view], or -1: no level
     * yet, no view, or empty map. [reachPx] is the farthest a dot reaches from its centre. Everything it needs is made
     * here from what it is given, so a tap handler that outlives a level (the gesture detector is not rebuilt when the
     * zoom changes the level) can never answer from the one before.
     */
    fun at(
        level: ClusterLevel?, view: MapView?, width: Float, height: Float, x: Float, y: Float,
        slopPx: Float, reachPx: Float, radiusOf: (cluster: Int) -> Float,
    ): Int {
        if (level == null || view == null || level.size == 0) return -1
        val onScreen = IntArray(level.size)
        val n = level.inBounds(view.bounds(width, height), reachPx / view.scale, onScreen)
        return nearest(level, onScreen, n, view, width, height, x, y, slopPx, radiusOf)
    }
}

/** The map's words and numbers. */
object MapText {
    /** "12.4° N, 75.7° E": a tenth of a degree is about 11 km, as much as a photo's place is worth saying. */
    fun coordinates(lat: Double, lon: Double): String {
        fun part(value: Double, plus: String, minus: String): String {
            val tenths = (abs(value) * 10).roundToInt()
            val negative = value < 0 && tenths > 0
            return "${"%.1f".format(java.util.Locale.US, tenths / 10.0)}° ${if (negative) minus else plus}"
        }
        return "${part(lat, "N", "S")}, ${part(lon, "E", "W")}"
    }

    /** "1 photo", "1,204 photos". */
    fun photos(count: Int, locale: java.util.Locale = java.util.Locale.getDefault()): String =
        if (count == 1) "1 photo" else "${com.markfoundry.gallery.domain.SizeFormat.count(count, locale)} photos"

    /** "Mar 2024" or "Mar 2024 to Jun 2025" from the dates taken; photos with no date (0) do not count. Null when none has one. */
    fun dateRange(takenMs: List<Long>, zone: java.time.ZoneId, locale: java.util.Locale = java.util.Locale.getDefault()): String? {
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        for (t in takenMs) {
            if (t <= 0) continue
            if (t < first) first = t
            if (t > last) last = t
        }
        if (last == Long.MIN_VALUE) return null
        val format = com.markfoundry.gallery.domain.DatePatterns.formatter(com.markfoundry.gallery.domain.DateSkeleton.MONTH_YEAR, locale)
        fun text(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).format(format)
        val a = text(first)
        val b = text(last)
        return if (a == b) a else "$a to $b"
    }

    /** The Utilities card's second line: what the map holds, or why it holds nothing yet. */
    fun libraryStatus(summary: MapSummary?, canRead: Boolean, locale: java.util.Locale = java.util.Locale.getDefault()): String = when {
        summary == null -> "Where your photos were taken"
        !canRead -> "Allow photo locations to see them here"
        summary.located > 0 -> "${photos(summary.located, locale)} with a place"
        summary.reading -> "Reading places"
        else -> "No photo has a place yet"
    }
}
