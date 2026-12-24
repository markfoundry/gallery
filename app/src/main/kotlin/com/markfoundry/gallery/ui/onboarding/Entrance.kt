package com.markfoundry.gallery.ui.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** When each item of a staggered entrance starts: the first at [baseMs], then one every [stepMs] (design 7.7 and 5.1). */
object Stagger {
    fun delayMs(index: Int, baseMs: Long, stepMs: Long): Long = baseMs + index * stepMs

    /** When the last of [count] items has finished, for keeping a whole entrance inside the 400 ms rule (design 7). */
    fun endMs(count: Int, baseMs: Long, stepMs: Long, itemMs: Long): Long =
        if (count <= 0) 0L else delayMs(count - 1, baseMs, stepMs) + itemMs
}

/**
 * [count] entrance progresses (0 hidden, 1 in place), started one after another by [Stagger] when this first composes,
 * each with [spec]. With [play] false they start at 1 (already shown, e.g. after a rotation). Cancelled with the
 * composition, so it never holds anything up.
 */
@Composable
internal fun rememberEntrance(
    count: Int,
    baseMs: Long,
    stepMs: Long,
    spec: FiniteAnimationSpec<Float>,
    play: Boolean = true,
): List<Animatable<Float, AnimationVector1D>> {
    val items = remember(count) { List(count) { Animatable(if (play) 0f else 1f) } }
    LaunchedEffect(items) {
        if (!play) return@LaunchedEffect
        items.forEachIndexed { i, item ->
            launch {
                delay(Stagger.delayMs(i, baseMs, stepMs))
                item.animateTo(1f, spec)
            }
        }
    }
    return items
}

/** Fades in while rising [risePx] into place as [progress] goes 0 to 1; read while drawing, so no recomposition per frame. */
internal fun Modifier.entering(progress: () -> Float, risePx: Float): Modifier = graphicsLayer {
    val p = progress()
    alpha = p.coerceIn(0f, 1f)
    translationY = (1f - p) * risePx
}
