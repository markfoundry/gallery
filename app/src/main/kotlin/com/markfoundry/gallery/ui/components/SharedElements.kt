package com.markfoundry.gallery.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Scaffolding for the grid-to-viewer shared element (design 7.1). The shell wraps its navigation in a
 * `SharedTransitionLayout` and provides it here; every route provides its own animated visibility scope in
 * [LocalNavAnimatedVisibilityScope]. A tile and the viewer page that use the same key (`sharedMediaKey(id)`) with
 * `Modifier.sharedBounds(rememberSharedContentState(key), animatedVisibilityScope)` inside
 * `with(LocalSharedTransitionScope.current!!) { ... }` fly between the two routes. Both are null in previews and
 * tests, so callers fall back to no shared element.
 */
val LocalSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** The current route's enter/exit scope, from the shell's navigation host. */
val LocalNavAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** The one key format both sides use, so the grid and the viewer always agree. */
fun sharedMediaKey(id: Long): String = "media-$id"

/**
 * The one photo whose tile and viewer page share bounds right now (design 10.4 risk 1: only that one registers a
 * shared state, so a 50k grid pays nothing). The grid sets [id] on tap; the viewer updates it on every page change so
 * the flight back lands on the tile of the photo the user ended on. null = no shared element (previews, tests).
 */
class SharedMediaTarget {
    var id: Long? by mutableStateOf(null)
}

/** Provided once by the shell; read by `MediaTile` (grid side) and the viewer page (viewer side). */
val LocalSharedMediaTarget = staticCompositionLocalOf { SharedMediaTarget() }
