package com.markfoundry.gallery.ui.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import kotlinx.coroutines.FlowPreview
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.view.accessibility.AccessibilityManager
import com.markfoundry.gallery.domain.ClusterLevel
import com.markfoundry.gallery.ui.theme.Spacing
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext

/** What a TalkBack user gets in place of looking at the dots: the biggest places in view as buttons, spoken as text. */
internal object MapAccess {
    /** The clusters of [level] drawn in the canvas, [limit] at most, the biggest first (ties by cell, so the order is stable). */
    fun visibleByCount(level: ClusterLevel, view: MapView, width: Float, height: Float, limit: Int): List<Int> {
        if (limit <= 0 || level.size == 0) return emptyList()
        val scratch = IntArray(level.size)
        val n = level.inBounds(view.bounds(width, height), 0.0, scratch)
        return (0 until n).map { scratch[it] }
            .sortedWith(compareByDescending<Int> { level.count[it] }.thenBy { level.keyOf(it) })
            .take(limit)
    }

    /** "128 photos near 12.4° N, 75.7° E". */
    fun describe(count: Int, lat: Double, lon: Double, locale: java.util.Locale = java.util.Locale.getDefault()): String =
        "${MapText.photos(count, locale)} near ${MapText.coordinates(lat, lon)}"

    /** How many places are offered at once: a list a person can listen to. */
    const val LIMIT = 12
}

/** Whether TalkBack or another touch-exploration service is on (checked again on every return to the app). */
@Composable
internal fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    LifecycleResumeEffect(manager) {
        on = manager?.isTouchExplorationEnabled == true
        onPauseOrDispose {}
    }
    return on
}

private class PlaceNode(val ref: ClusterRef, val lat: Double, val lon: Double, val text: String)

/**
 * Invisible 48 dp buttons over the biggest places in view, for touch exploration only: the canvas is one picture to
 * TalkBack, so each place needs a node of its own to be reachable. Recomputed when the view stops moving.
 */
@OptIn(FlowPreview::class)
@Composable
internal fun PlaceNodes(state: MapViewState, level: ClusterLevel?, onCluster: (ClusterRef) -> Unit, modifier: Modifier = Modifier) {
    val nodes by produceState(emptyList<PlaceNode>(), level) {
        val lv = level
        if (lv == null) {
            value = emptyList()
            return@produceState
        }
        snapshotFlow { state.view }.debounce(SETTLE_MS).collect { view ->
            value = if (view == null) emptyList() else withContext(Dispatchers.Default) {
                MapAccess.visibleByCount(lv, view, state.width, state.height, MapAccess.LIMIT).map { i ->
                    val lat = lv.lat[i].toDouble()
                    val lon = lv.lon[i].toDouble()
                    PlaceNode(ClusterRef(lv.z, lv.keyOf(i)), lat, lon, MapAccess.describe(lv.count[i], lat, lon))
                }
            }
        }
    }
    val half = with(LocalDensity.current) { (Spacing.touchTarget / 2).roundToPx() }
    Box(modifier.fillMaxSize()) {
        for (node in nodes) {
            Box(
                Modifier
                    .offset {
                        val v = state.view
                        if (v == null) IntOffset.Zero else IntOffset(v.x(node.lon, state.width).roundToInt() - half, v.y(node.lat, state.height).roundToInt() - half)
                    }
                    .size(Spacing.touchTarget)
                    .clickable(onClickLabel = "Open photos", role = Role.Button) { onCluster(node.ref) }
                    .semantics { contentDescription = node.text },
            )
        }
    }
}

private const val SETTLE_MS = 150L
