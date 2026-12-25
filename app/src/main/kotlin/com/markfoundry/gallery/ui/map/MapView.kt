package com.markfoundry.gallery.ui.map

import androidx.compose.runtime.Immutable
import com.markfoundry.gallery.domain.GeoBounds
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Where the map looks, in the plate carree projection the dot map uses: the centre in degrees and [scale] in pixels per
 * degree, the same both ways, so one degree of longitude is as wide as one of latitude is tall. North is up. The canvas
 * size is not part of the view; every function that needs it takes the width and height in pixels, so a rotation keeps
 * the centre and the scale.
 *
 * The view never leaves the world: the centre is kept where the canvas still shows only the world on an axis the world
 * fills, and at 0 on an axis it does not fill. It does not wrap over the antimeridian (a trip across it shows as two
 * groups, one at each edge).
 */
@Immutable
data class MapView(val lat: Double, val lon: Double, val scale: Double) {
    fun x(lon: Double, width: Float): Double = width / 2.0 + (lon - this.lon) * scale

    fun y(lat: Double, height: Float): Double = height / 2.0 - (lat - this.lat) * scale

    fun lon(x: Float, width: Float): Double = lon + (x - width / 2.0) / scale

    fun lat(y: Float, height: Float): Double = lat - (y - height / 2.0) / scale

    /** Drags the map by [dx], [dy] pixels (the finger's own movement). */
    fun panBy(dx: Float, dy: Float, width: Float, height: Float, maxScale: Double): MapView =
        MapView(lat + dy / scale, lon - dx / scale, scale).clamped(width, height, maxScale)

    /** Scales by [factor] (1.5 is 50% bigger) keeping the place under ([fx], [fy]) where it is, within the scale limits. */
    fun zoomAround(factor: Double, fx: Float, fy: Float, width: Float, height: Float, maxScale: Double): MapView {
        val target = (scale * factor).coerceIn(minScale(width), max(maxScale, minScale(width)))
        val atLon = lon(fx, width)
        val atLat = lat(fy, height)
        return MapView(atLat + (fy - height / 2.0) / target, atLon - (fx - width / 2.0) / target, target)
            .clamped(width, height, maxScale)
    }

    /** This view with the scale inside its limits and the centre inside the world. */
    fun clamped(width: Float, height: Float, maxScale: Double): MapView {
        val s = scale.coerceIn(minScale(width), max(maxScale, minScale(width)))
        return MapView(centre(lat, height / 2.0 / s, 90.0), centre(lon, width / 2.0 / s, 180.0), s)
    }

    /** What the canvas shows, cut to the world. */
    fun bounds(width: Float, height: Float): GeoBounds {
        val halfLon = width / 2.0 / scale
        val halfLat = height / 2.0 / scale
        return GeoBounds(
            west = max(-180.0, lon - halfLon), south = max(-90.0, lat - halfLat),
            east = min(180.0, lon + halfLon), north = min(90.0, lat + halfLat),
        )
    }

    private fun centre(value: Double, half: Double, limit: Double): Double =
        if (half >= limit) 0.0 else value.coerceIn(-limit + half, limit - half)

    companion object {
        /** The whole world as wide as the canvas: nothing zooms out further. */
        fun minScale(width: Float): Double = max(width, 1f) / 360.0

        /**
         * The view that shows all of [bounds] with [paddingPx] around it, at most [maxFitScale] (one place alone has no
         * extent and would fit at any zoom) and always inside the scale limits.
         */
        fun fit(bounds: GeoBounds, width: Float, height: Float, paddingPx: Float, maxScale: Double, maxFitScale: Double): MapView {
            val spanLon = max(bounds.east - bounds.west, 0.0)
            val spanLat = max(bounds.north - bounds.south, 0.0)
            val fitX = if (spanLon > 0.0) max(width - 2 * paddingPx, 1f) / spanLon else Double.MAX_VALUE
            val fitY = if (spanLat > 0.0) max(height - 2 * paddingPx, 1f) / spanLat else Double.MAX_VALUE
            val s = min(min(fitX, fitY), maxFitScale)
            return MapView((bounds.south + bounds.north) / 2, (bounds.west + bounds.east) / 2, s).clamped(width, height, maxScale)
        }

        /** [t] of the way from [a] to [b]: the centre moves in a line and the scale by the same factor each step. */
        fun between(a: MapView, b: MapView, t: Double): MapView = when {
            t <= 0.0 -> a
            t >= 1.0 -> b
            else -> MapView(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t, a.scale * (b.scale / a.scale).pow(t))
        }
    }
}
