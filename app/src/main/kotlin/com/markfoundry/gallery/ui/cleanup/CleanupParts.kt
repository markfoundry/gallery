package com.markfoundry.gallery.ui.cleanup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.ui.components.FLOATING_SHADOW
import com.markfoundry.gallery.ui.components.RollingNumber
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.components.trashMessage
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Cleanup screens' floating toolbar (5.35, 5.36): one filled button that always states what it moves, "Move 117 to
 * Trash, 1.1 GB"; the count rolls digit by digit and the size slides when it changes (7.8). Standard toolbar colours
 * (`surfaceContainerHigh`, design 6.3), the level-3 shadow, or a 1 dp border in pure black. The foundation's
 * `ScreenToolbar` draws text buttons only, so this one is built on the same Material toolbar. Dot: the inverted capsule
 * of the selection toolbar (`primaryContainer`, its button inverted again), no shadow, mono capitals.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoveToTrashToolbar(count: Int, bytes: Long, onClick: () -> Unit) {
    val amoled = LocalThemeFlags.current.amoled
    val motion = LocalMotion.current
    val roomy = LocalDensity.current.fontScale < LARGE_FONT
    val dot = LocalUiStyle.current.isDot
    val scheme = MaterialTheme.colorScheme
    HorizontalFloatingToolbar(
        expanded = true,
        colors = if (dot) {
            FloatingToolbarDefaults.vibrantFloatingToolbarColors(toolbarContainerColor = scheme.primaryContainer)
        } else {
            FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = scheme.surfaceContainerHigh)
        },
        shape = GalleryShape.full,
        expandedShadowElevation = if (amoled || dot) 0.dp else FLOATING_SHADOW,
        modifier = if (amoled && !dot) Modifier.border(1.dp, scheme.outlineVariant, GalleryShape.full) else Modifier,
    ) {
        val spoken = CleanupText.moveSpoken(count, bytes)
        Button(
            onClick = onClick,
            contentPadding = if (roomy) ButtonDefaults.ButtonWithIconContentPadding else ButtonDefaults.ContentPadding,
            colors = if (dot) {
                ButtonDefaults.buttonColors(containerColor = scheme.onPrimaryContainer, contentColor = scheme.primaryContainer)
            } else {
                ButtonDefaults.buttonColors()
            },
            modifier = Modifier.semantics { contentDescription = spoken },
        ) {
            if (roomy) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Box(Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
            val style = LocalTextStyle.current.copy(fontFeatureSettings = TABULAR)
            Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
                Text(dotCase("Move "), style = style, maxLines = 1)
                RollingNumber(count, style)
                Text(dotCase(" to Trash, "), style = style, maxLines = 1)
                AnimatedContent(
                    targetState = CleanupFormat.size(bytes),
                    transitionSpec = {
                        if (motion.reduced) {
                            fadeIn(motion.effects()) togetherWith fadeOut(motion.effects())
                        } else {
                            (slideInVertically(motion.spatialFast()) { it / 2 } + fadeIn(motion.effects())) togetherWith
                                (slideOutVertically(motion.spatialFast()) { -it / 2 } + fadeOut(motion.effects()))
                        }
                    },
                    label = "moveSize",
                ) { Text(it, style = style, maxLines = 1) }
            }
        }
    }
}

/** Above this font scale the toolbar drops its icon so the label keeps its room (design 8). */
private const val LARGE_FONT = 1.3f

/** Numbers that change in place use tabular figures (design 2.4). */
internal const val TABULAR = "tnum"

/**
 * The check on a photo (design 2.9): a 22 dp filled `primary` check that pops in from half size when chosen, or a 20 dp
 * white ring (2 dp stroke, 1 dp black 25% outer line) when not. Decorative: the tile says its state. Standard only: Dot
 * tiles draw their own check (`drawDotSelection`).
 */
@Composable
internal fun PhotoCheck(selected: Boolean, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val pop by animateFloatAsState(if (selected) 1f else 0f, motion.spatialFast(), label = "check")
    Box(modifier.size(CleanupSpec.check), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(CleanupSpec.emptyRing)
                .graphicsLayer { alpha = 1f - pop }
                .border(1.dp, Color.Black.copy(alpha = RING_SHADOW), CircleShape)
                .border(CleanupSpec.emptyStroke, Color.White, CircleShape),
        )
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = pop.coerceIn(0f, 1f)
                    val s = if (motion.reduced) 1f else CHECK_FROM + (1f - CHECK_FROM) * pop
                    scaleX = s
                    scaleY = s
                }
                .background(MaterialTheme.colorScheme.onPrimary, CircleShape),
        )
    }
}

/**
 * The trailing check circle of a list row: an `outline` ring, or a filled `primary` circle with a check that pops in.
 * Dot: the ring is 18 dp and dotted, the tick Outlined.
 */
@Composable
internal fun RowCheck(selected: Boolean, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val pop by animateFloatAsState(if (selected) 1f else 0f, motion.spatialFast(), label = "rowCheck")
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    Box(modifier.size(Spacing.icon), contentAlignment = Alignment.Center) {
        if (dot) {
            Box(Modifier.size(DotSizes.checkRing).dottedBorder(scheme.outline, CircleShape))
        } else {
            Box(Modifier.fillMaxSize().border(CleanupSpec.emptyStroke, scheme.outline, CircleShape))
        }
        Box(
            Modifier
                .then(if (dot) Modifier.size(DotSizes.check) else Modifier.fillMaxSize())
                .graphicsLayer {
                    alpha = pop.coerceIn(0f, 1f)
                    val s = if (motion.reduced) 1f else CHECK_FROM + (1f - CHECK_FROM) * pop
                    scaleX = s
                    scaleY = s
                }
                .background(scheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (dot) Icons.Outlined.Check else Icons.Filled.Check, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.size(if (dot) DotSizes.checkTick else Spacing.m))
        }
    }
}

private const val CHECK_FROM = 0.5f
private const val RING_SHADOW = 0.25f

/** A system thumbnail filling its box on the tonal placeholder (design 2.9), with a play glyph for videos. */
@Composable
internal fun CleanupThumb(item: MediaItem, size: Dp, shape: Shape, modifier: Modifier = Modifier, fit: Boolean = false) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    // Dot: a photo is cut square, on the tile placeholder role (DESIGN-DOT 3.3, 5).
    val dot = LocalUiStyle.current.isDot
    val thumbShape = photoShape(shape)
    val placeholder = if (dot) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerHighest
    Box(modifier.size(size).graphicsLayer { clip = true; this.shape = thumbShape }.background(placeholder)) {
        AsyncImage(
            model = MediaThumb(item.uri, px.coerceAtLeast(MIN_THUMB_PX)),
            contentDescription = null,
            contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (item.isVideo) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(CleanupSpec.pillInset)
                    .background(Color.Black.copy(alpha = PILL_ALPHA), CircleShape)
                    .padding(Spacing.xs / 2)
                    .size(Spacing.sm + Spacing.xs),
            )
        }
    }
}

/**
 * The "Keep" and "Best" pills of 5.35: `tertiaryContainer`, labelSmall. Dot: a mono capsule like the Dot badges, white
 * on black 70% (it sits on a photo, or on the black compare view).
 */
@Composable
internal fun KeepPill(text: String, modifier: Modifier = Modifier) {
    if (LocalUiStyle.current.isDot) {
        Text(
            dotCase(text),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = modifier
                .background(Color.Black.copy(alpha = DOT_PILL_ALPHA), GalleryShape.full)
                .padding(horizontal = Spacing.s, vertical = Spacing.xs / 2),
        )
        return
    }
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = modifier
            .background(MaterialTheme.colorScheme.tertiaryContainer, GalleryShape.full)
            .padding(horizontal = Spacing.s, vertical = Spacing.xs / 2),
    )
}

/** Dot badges are black 70% (DESIGN-DOT 5, "Badges"). */
private const val DOT_PILL_ALPHA = 0.7f

/** Black 55%: the lightest pill white text may sit on over a photo (design 2.9). */
internal const val PILL_ALPHA = 0.55f
private const val MIN_THUMB_PX = 96

/** A placeholder block in the final layout (design 5.46: loading shows the layout, no spinner). Dot: square. */
@Composable
internal fun Placeholder(modifier: Modifier, shape: Shape = GalleryShape.s) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer, photoShape(shape)))
}

/** A horizontal shake for a refused tap (design 7.9 pairs it with the Reject haptic); none under reduced motion. */
@Stable
internal class Shake {
    val offset = Animatable(0f)

    suspend fun run(px: Float, reduced: Boolean) {
        if (reduced) return
        offset.animateTo(
            0f,
            keyframes {
                durationMillis = SHAKE_MS
                -px at SHAKE_MS / 6
                px at SHAKE_MS / 2
                -px / 2 at SHAKE_MS * 5 / 6
            },
        )
    }

    private companion object {
        const val SHAKE_MS = 300
    }
}

/**
 * The snackbars after Cleanup moves something (design 5.35, 5.46): it waits until the library really shows the change
 * (without media management the system dialog may be cancelled; then nothing is said), then "Moved 117 items to
 * Trash" with Undo for 6 s. Undo restores the items through [MediaActions] and calls the screen's own [onUndo] (which
 * puts its selection back). [notice] is a plain one with an optional action ("Ignored this set", Undo).
 */
@Stable
internal class CleanupUndo(
    private val host: SnackbarHostState,
    private val scope: CoroutineScope,
    private val actions: () -> MediaActions,
    private val library: () -> List<MediaItem>?,
) {
    private var job: Job? = null

    fun onTrashed(items: List<MediaItem>, onUndo: () -> Unit) {
        if (items.isEmpty()) return
        val ids = items.mapTo(HashSet(items.size)) { it.id }
        job?.cancel()
        job = scope.launch {
            withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { snapshotFlow { library() }.first { list -> list != null && list.none { it.id in ids } } } ?: return@launch
            if (show(trashMessage(items.size), "Undo") == SnackbarResult.ActionPerformed) {
                actions().restore(items)
                onUndo()
            }
        }
    }

    fun notice(message: String, action: String? = null, onAction: () -> Unit = {}) {
        job?.cancel()
        job = scope.launch { if (show(message, action) == SnackbarResult.ActionPerformed) onAction() }
    }

    /** Design 5.46: 4 s without an action, 6 s with one. */
    private suspend fun show(message: String, action: String?): SnackbarResult = coroutineScope {
        host.currentSnackbarData?.dismiss()
        val timer = launch {
            delay(if (action == null) PLAIN_MS else WITH_ACTION_MS)
            host.currentSnackbarData?.takeIf { it.visuals.message == message }?.dismiss()
        }
        try {
            host.showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Indefinite)
        } finally {
            timer.cancel()
        }
    }

    private companion object {
        const val CONFIRM_TIMEOUT_MS = 60_000L
        const val PLAIN_MS = 4_000L
        const val WITH_ACTION_MS = 6_000L
    }
}

/** [library] must read snapshot state (a collected StateFlow) so the wait sees the reload. */
@Composable
internal fun rememberCleanupUndo(host: SnackbarHostState, actions: MediaActions, library: () -> List<MediaItem>?): CleanupUndo {
    val scope = rememberCoroutineScope()
    val latestActions = rememberUpdatedState(actions)
    val latestLibrary = rememberUpdatedState(library)
    return remember(host, scope) { CleanupUndo(host, scope, { latestActions.value }, { latestLibrary.value() }) }
}
