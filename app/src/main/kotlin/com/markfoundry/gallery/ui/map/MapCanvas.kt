package com.markfoundry.gallery.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import com.markfoundry.gallery.domain.ClusterLevel
import com.markfoundry.gallery.domain.MapClusters
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.theme.LocalMotion
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A cluster on the screen: the zoom it was made at and its cell there (stable across library reloads). */
internal data class ClusterRef(val z: Int, val key: Long)

/**
 * The dot map: land as dim dots, photos as bright dots sized by how many they hold. One Canvas, drawn from the view
 * state, so a drag or a pinch redraws and never recomposes. Pinch and drag move it, a double tap zooms, a tap on a dot
 * calls [onCluster]. Colours come from the theme (in Dot: white dots on black, or black on white): land is
 * `onSurfaceVariant` dimmed, photo dots are `primary` with their count in `onPrimary`, ringed in the canvas colour.
 *
 * [backdrop] draws the land only and dimmer, behind an empty state. [mask] null (not read yet) draws no land.
 */
@Composable
internal fun MapCanvas(
    state: MapViewState,
    controller: MapController,
    metrics: MapMetrics,
    data: MapData?,
    mask: LandMask?,
    selected: ClusterRef?,
    onCluster: (ClusterRef) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    backdrop: Boolean = false,
    /** The place the map was opened on from a photo's details: the dot that holds it has a dashed ring at every zoom. */
    mark: MapFocus? = null,
) {
    SideEffect { state.maxScale = metrics.maxScale }
    val scheme = MaterialTheme.colorScheme
    val landColor = scheme.onSurfaceVariant
    val dotColor = scheme.primary
    val ringColor = scheme.background
    val selectColor = scheme.onSurface
    val labelColor = scheme.onPrimary
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Offset>()
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = labelColor)
    val labels = remember(measurer, labelStyle) { LabelCache(measure = { measurer.measure(it, labelStyle, maxLines = 1, softWrap = false) }) }

    // The cluster zoom follows the scale; only a change of level recomposes. The old level stays up until the new one is built.
    val clusters = data?.clusters
    val zoomLevel by remember(state, metrics) {
        derivedStateOf { state.view?.let { MapClusters.levelFor(it.scale, metrics.clusterCell) } ?: 0 }
    }
    val level by produceState<ClusterLevel?>(null, clusters, zoomLevel) {
        value = if (clusters == null) null else withContext(Dispatchers.Default) { clusters.level(zoomLevel) }
    }
    val levelNow by rememberUpdatedState(level)
    val markDash = remember(metrics) { PathEffect.dashPathEffect(floatArrayOf(metrics.markDash, metrics.markDash)) }
    val marked = remember(level, mark) { if (mark == null) -1 else level?.indexAt(mark.lat, mark.lon) ?: -1 }
    val selectedNow by rememberUpdatedState(selected)
    val onClusterNow by rememberUpdatedState(onCluster)
    val scratch = remember(level) { IntArray(level?.size ?: 0) }
    val buffers = remember { LandBuffer() }
    val landPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
    }

    // The land fades in once; the photo dots pop in when the first level is ready (instantly under reduced motion).
    val landIn = remember { Animatable(if (motion.reduced) 1f else 0f) }
    val dotsIn = remember { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(mask != null) { if (mask != null) landIn.animateTo(1f, motion.effectsSlow()) }
    LaunchedEffect(level != null) { if (level != null) dotsIn.animateTo(1f, motion.spatial()) }

    fun radiusOf(lv: ClusterLevel, i: Int): Float = MapDots.radius(lv.count[i], lv.maxCount, metrics.dotMin, metrics.dotMax)

    Box(modifier.fillMaxSize()) {
    Canvas(
        Modifier
            .fillMaxSize()
            .onSizeChanged { state.resize(it.width.toFloat(), it.height.toFloat()) }
            .semantics { contentDescription = description }
            .pointerInput(state, controller, metrics, motion) {
                detectMapGestures(
                    onDown = state::stop,
                    onTap = { p ->
                        val lv = levelNow ?: return@detectMapGestures false
                        val hit = MapHit.at(lv, state.view, state.width, state.height, p.x, p.y, metrics.tapSlop, metrics.dotReach) { radiusOf(lv, it) }
                        if (hit < 0) return@detectMapGestures false
                        onClusterNow(ClusterRef(lv.z, lv.keyOf(hit)))
                        true
                    },
                    onDoubleTap = { p -> controller.doubleTap(p.x, p.y) },
                    onTransform = { centroid, pan, zoom ->
                        val before = state.view?.let { MapClusters.levelFor(it.scale, metrics.clusterCell) }
                        if (zoom != 1f) state.zoom(zoom.toDouble(), centroid.x, centroid.y)
                        state.pan(pan.x, pan.y)
                        val after = state.view?.let { MapClusters.levelFor(it.scale, metrics.clusterCell) }
                        // Dot (DESIGN-DOT 7.9): a step the finger causes gets a tick; here the dots regroup.
                        if (before != null && after != null && before != after) haptics.perform(HapticFeedbackType.SegmentFrequentTick)
                    },
                    onFling = { velocity ->
                        if (!motion.reduced && hypot(velocity.x, velocity.y) > FLING_MIN_PX_S) state.fling(scope, Offset(velocity.x, velocity.y), decay)
                    },
                )
            },
    ) {
        val v = state.view ?: return@Canvas
        val w = size.width
        val h = size.height
        if (mask != null) {
            val grid = mask.level(LandDots.levelFor(v.scale, metrics.landPitch))
            val pitch = (grid.cellDeg * v.scale).toFloat()
            val strength = LandDots.strength(pitch, metrics.landFadeFrom, metrics.landFadeTo) * landIn.value * (if (backdrop) BACKDROP else 1f)
            if (strength > 0f) {
                val buffer = buffers.forCanvas(w, h, metrics)
                val n = LandDots.collect(grid, v, w, h, metrics.landDotMax, buffer)
                if (n > 0) {
                    landPaint.color = landColor.copy(alpha = LAND_ALPHA * strength).toArgb()
                    landPaint.strokeWidth = LandDots.diameter(pitch, LAND_DOT_SHARE, metrics.landDotMin, metrics.landDotMax)
                    drawIntoCanvas { it.nativeCanvas.drawPoints(buffer, 0, n * 2, landPaint) }
                }
            }
        }
        val lv = level
        if (lv != null && lv.size > 0 && !backdrop) {
            val n = lv.inBounds(v.bounds(w, h), metrics.dotReach / v.scale, scratch)
            val pop = dotsIn.value
            val chosen = selectedNow
            for (j in 0 until n) {
                val i = scratch[j]
                val centre = Offset(v.x(lv.lon[i].toDouble(), w).toFloat(), v.y(lv.lat[i].toDouble(), h).toFloat())
                val r = radiusOf(lv, i) * pop
                drawCircle(ringColor, r + metrics.dotRing, centre)
                drawCircle(dotColor, r, centre)
                if (lv.count[i] > 1 && pop > LABEL_FROM_POP) {
                    labels.of(lv.count[i])?.let { drawText(it, topLeft = Offset(centre.x - it.size.width / 2f, centre.y - it.size.height / 2f)) }
                }
                val isSelected = chosen != null && chosen.z == lv.z && chosen.key == lv.keyOf(i)
                if (isSelected) drawCircle(selectColor, r + metrics.selectOffset, centre, style = Stroke(metrics.selectStroke))
                if (i == marked) {
                    // Dashed, and one ring further out on the dot that is also open: the solid ring is the sheet, the dashed one is the photo's place.
                    val offset = if (isSelected) metrics.selectOffset + 3 * metrics.selectStroke else metrics.selectOffset
                    drawCircle(selectColor, r + offset, centre, style = Stroke(metrics.selectStroke, pathEffect = markDash))
                }
            }
        }
    }
    // TalkBack cannot see dots: the biggest places in view are buttons of their own (docs/MAP.md, Accessibility).
    if (rememberTouchExploration() && !backdrop) PlaceNodes(state, level, onCluster)
    }
}

/** The land dot positions of one frame: a buffer kept between frames and grown only when the canvas needs more. */
private class LandBuffer {
    private var buffer = FloatArray(0)

    fun forCanvas(width: Float, height: Float, m: MapMetrics): FloatArray {
        // At most one dot per land pitch each way, plus the margin the cull adds.
        val across = ((width + 2 * m.landDotMax) / m.landPitch).toInt() + 2
        val down = ((height + 2 * m.landDotMax) / m.landPitch).toInt() + 2
        val need = across * down * 2
        if (buffer.size < need) buffer = FloatArray(need)
        return buffer
    }
}

private const val LAND_ALPHA = 0.55f
private const val LAND_DOT_SHARE = 0.55f
private const val BACKDROP = 0.45f
private const val LABEL_FROM_POP = 0.85f
private const val FLING_MIN_PX_S = 250f
