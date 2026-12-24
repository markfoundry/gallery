package com.markfoundry.gallery.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.compositionLocalOf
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
