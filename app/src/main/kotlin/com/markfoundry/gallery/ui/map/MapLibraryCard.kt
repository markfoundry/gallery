package com.markfoundry.gallery.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.markfoundry.gallery.domain.ClusterLevel
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.Tool
import com.markfoundry.gallery.ui.components.ToolGroup
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.MapSizes
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Utilities tab's Map entry (a row like Audio's, so Dot draws it as an outlined group of one): the name, what the map
 * holds in one line ([MapText.libraryStatus]), and a little dot world with the photo dots on it. [data] is null while it
 * loads; the row works at once and the preview fills in.
 */
@Composable
fun MapLibraryCard(data: MapData?, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val dot = LocalUiStyle.current.isDot
    val status = MapText.libraryStatus(data?.summary, data?.canRead ?: true)
    if (dot) {
        // Dot (core-21): a row like the other tools, the name in mono capitals and the status at the end.
        ToolGroup(listOf(Tool(Icons.Outlined.Map, "Map", status, onOpen)), modifier)
        return
    }
    SegmentedListItem(
        headline = "Map",
        supporting = status,
        shape = GalleryShape.l,
        icon = Icons.Outlined.Map,
        onClick = onOpen,
        // The chevron Audio's row has: both rows open a page.
        trailing = {
            MapPreview(data)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        modifier = modifier,
    )
}

/** A world in dots a hand wide: the land at the coarsest level and a dot for each far-apart group of photos. */
@Composable
private fun MapPreview(data: MapData?) {
    val mask = rememberLandMask()
    val scheme = MaterialTheme.colorScheme
    val land = remember(mask) { mask?.level(LandMask.MAX_LEVEL)?.let(::landPoints) ?: FloatArray(0) }
    // Grouping every photo is a sort of the whole library: off the main thread, and only for photos that changed (the
    // clusters object stays the same while the places do). The dots already shown stay until the new ones are ready.
    val clusters = data?.takeIf { it.points.size > 0 }?.clusters
    val photos by produceState(FloatArray(0), clusters) {
        value = if (clusters == null) FloatArray(0) else withContext(Dispatchers.Default) { photoPoints(clusters.level(PREVIEW_LEVEL)) }
    }
    Canvas(Modifier.size(MapSizes.previewWidth, MapSizes.previewHeight).clearAndSetSemantics { }) {
        val landColor = scheme.onSurfaceVariant.copy(alpha = PREVIEW_LAND_ALPHA)
        val landR = size.width / LAND_DOTS_ACROSS * PREVIEW_LAND_SHARE
        var i = 0
        while (i < land.size) {
            drawCircle(landColor, landR, Offset(land[i] * size.width, land[i + 1] * size.height))
            i += 2
        }
        val photoR = MapSizes.previewDot.toPx()
        i = 0
        while (i < photos.size) {
            drawCircle(scheme.primary, photoR, Offset(photos[i] * size.width, photos[i + 1] * size.height))
            i += 2
        }
    }
}

/** The preview's frame in degrees: the inhabited world, without the polar caps. */
private const val NORTH = 78.0
private const val SOUTH = -58.0

private fun fractionX(lon: Double): Float = ((lon + 180.0) / 360.0).toFloat()

private fun fractionY(lat: Double): Float = ((NORTH - lat) / (NORTH - SOUTH)).coerceIn(0.0, 1.0).toFloat()

/** The centres of the land cells inside the frame, as x, y fractions of the preview. */
private fun landPoints(grid: LandGrid): FloatArray {
    val out = ArrayList<Float>()
    for (r in 0 until grid.rows) {
        val lat = grid.centerLat(r)
        if (lat > NORTH || lat < SOUTH) continue
        for (c in 0 until grid.cols) if (grid.isLandCell(r, c)) {
            out += fractionX(grid.centerLon(c))
            out += fractionY(lat)
        }
    }
    return out.toFloatArray()
}

private fun photoPoints(level: ClusterLevel): FloatArray {
    val out = FloatArray(level.size * 2)
    for (i in 0 until level.size) {
        out[2 * i] = fractionX(level.lon[i].toDouble())
        out[2 * i + 1] = fractionY(level.lat[i].toDouble())
    }
    return out
}

/** The preview groups photos by cells of about 11 degrees: a dozen dots for a well travelled library, one for a local one. */
private const val PREVIEW_LEVEL = 5
private const val LAND_DOTS_ACROSS = 45f
private const val PREVIEW_LAND_SHARE = 0.32f
private const val PREVIEW_LAND_ALPHA = 0.6f
