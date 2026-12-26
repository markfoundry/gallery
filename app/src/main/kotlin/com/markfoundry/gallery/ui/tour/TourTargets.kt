package com.markfoundry.gallery.ui.tour

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned

/** The parts of the real screens the tour points at. */
enum class TourTarget { SEARCH_TAB, VAULT_TOOL }

/** The target of a stop: the search tip points at the Search tab, the Vault tip at the Vault tool; the two viewer tips at nothing (they play on their own stage). */
fun tourTargetForStop(stop: TourStop): TourTarget? = when (stop) {
    TourStop.SEARCH -> TourTarget.SEARCH_TAB
    TourStop.VAULT -> TourTarget.VAULT_TOOL
    TourStop.LIFT, TourStop.ZOOM -> null
}

/** The tab key of the Search tab (`Route.SEARCH`: a test keeps the two equal, so a renamed route cannot silently lose its spotlight). */
const val SEARCH_TAB_KEY = "search"

/** [TourTarget] of a navigation item, or null for the tabs the tour does not point at. */
fun tourTargetForTab(key: String): TourTarget? = if (key == SEARCH_TAB_KEY) TourTarget.SEARCH_TAB else null

/**
 * Where the targets are on screen now, reported by the screens that carry them ([tourTarget]) and read by the tour while it
 * runs. A target that is not on screen (another tab, a bar that is hidden) has no entry and the tour then shows its card
 * without a spotlight.
 */
@Stable
class TourTargets {
    private val bounds = mutableStateMapOf<TourTarget, Rect>()

    fun of(target: TourTarget): Rect? = bounds[target]

    internal fun set(target: TourTarget, rect: Rect) {
        if (bounds[target] != rect) bounds[target] = rect
    }

    internal fun clear(target: TourTarget) {
        bounds.remove(target)
    }
}

val LocalTourTargets = staticCompositionLocalOf<TourTargets?> { null }

/** Reports this element's bounds to the tour as [target]; nothing happens without a tour host above it or without a target. */
@Composable
fun Modifier.tourTarget(target: TourTarget?): Modifier {
    val registry = LocalTourTargets.current ?: return this
    if (target == null) return this
    DisposableEffect(registry, target) { onDispose { registry.clear(target) } }
    return onGloballyPositioned { registry.set(target, it.boundsInRoot()) }
}
