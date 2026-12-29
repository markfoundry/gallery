package com.markfoundry.gallery.ui.map

import androidx.compose.ui.unit.Density
import com.markfoundry.gallery.ui.theme.MapSizes

/** [MapSizes] in pixels for one density, converted once so drawing and hit tests do no unit maths. */
internal class MapMetrics(density: Density) {
    private val px = density.density

    val landPitch = MapSizes.landPitchMin.value * px
    val landFadeFrom = MapSizes.landFadeFrom.value * px
    val landFadeTo = MapSizes.landFadeTo.value * px
    val landDotMin = MapSizes.landDotMin.value * px
    val landDotMax = MapSizes.landDotMax.value * px
    val clusterCell = MapSizes.clusterCell.value * px
    val dotMin = MapSizes.dotMin.value * px
    val dotMax = MapSizes.dotMax.value * px
    val dotRing = MapSizes.dotRing.value * px
    val selectOffset = MapSizes.selectOffset.value * px
    val selectStroke = MapSizes.selectStroke.value * px
    val markDash = MapSizes.markDash.value * px
    val tapSlop = MapSizes.tapSlop.value * px
    val fitPadding = MapSizes.fitPadding.value * px

    /** Pixels per degree. */
    val maxScale: Double = MapSizes.maxScalePerDegree.value.toDouble() * px
    val fitMaxScale: Double = MapSizes.fitMaxScalePerDegree.value.toDouble() * px
    val focusScale: Double = MapSizes.focusScalePerDegree.value.toDouble() * px

    /** How far past the screen edge (in px) a dot can still show: its radius, ring and selection outline. */
    val dotReach = dotMax + dotRing + selectOffset + selectStroke
}
