package com.markfoundry.gallery.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val ThumbWidth = 40.dp
private val ThumbHeight = 52.dp
private val TouchWidth = 56.dp

/**
 * The thumb on the right edge that jumps through a whole library, with a bubble saying where you are
 * ("December 2026"). It appears while the grid scrolls and fades out when idle; when hidden it is not
 * composed, so it never steals a tap from the tiles under it.
 *
 * [viewportPx] is the grid's height minus its content padding; [itemLabel] maps an item index to the bubble text.
 */
@Composable
internal fun FastScroller(
    state: LazyGridState,
    geometry: GridGeometry,
    viewportPx: Int,
    topPadding: Dp,
    bottomPadding: Dp,
    itemLabel: (Int) -> String,
    yearMarks: (minGap: Float) -> List<TrackMark>,
    haptics: Boolean,
    onDragging: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    val latestGeometry by rememberUpdatedState(geometry)
    val latestViewport by rememberUpdatedState(viewportPx)
    val latestOnDragging by rememberUpdatedState(onDragging)
    val latestLabel by rememberUpdatedState(itemLabel)
    val latestMarks by rememberUpdatedState(yearMarks)
    var marks by remember { mutableStateOf(emptyList<TrackMark>()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress || dragging }.collectLatest { busy ->
            if (busy) {
                shown = true
            } else {
                delay(1500)
                shown = false
            }
        }
    }

    // Kept after the drag ends so the bubble does not go blank while it fades out.
    val label by remember {
        derivedStateOf { latestGeometry.itemAt(dragFraction, latestViewport).let { if (it >= 0) latestLabel(it) else "" } }
    }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(label) {
        if (dragging && haptics && label.isNotEmpty()) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    BoxWithConstraints(modifier.fillMaxSize().padding(top = topPadding, bottom = bottomPadding)) {
        val density = LocalDensity.current
        val thumbPx = with(density) { ThumbHeight.toPx() }
        val travel = (constraints.maxHeight - thumbPx).coerceAtLeast(1f)
        val markGap = with(density) { 30.dp.toPx() } / travel

        // Years along the track while dragging; the thumb slides over them.
        AnimatedVisibility(
            visible = dragging && marks.isNotEmpty(),
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(250)),
        ) {
            Box(Modifier.fillMaxHeight()) {
                for (mark in marks) {
                    Text(
                        text = mark.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset { IntOffset(0, (mark.fraction * travel + thumbPx / 2 - 9.dp.toPx()).roundToInt()) }
                            .padding(end = 8.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = shown,
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(tween(150)) + slideInHorizontally(tween(200)) { it / 3 },
            exit = fadeOut(tween(250)) + slideOutHorizontally(tween(250)) { it / 3 },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.offset {
                    val f = if (dragging) dragFraction else latestGeometry.fractionOf(
                        state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, latestViewport,
                    )
                    IntOffset(0, (f * travel).roundToInt())
                },
            ) {
                AnimatedVisibility(
                    visible = dragging && label.isNotEmpty(),
                    enter = fadeIn(tween(120)) + scaleIn(tween(160), initialScale = 0.85f, transformOrigin = TransformOrigin(1f, 0.5f)),
                    exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.9f, transformOrigin = TransformOrigin(1f, 0.5f)),
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shadowElevation = 6.dp,
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        )
                    }
                }
                val grow by animateFloatAsState(if (dragging) 1.08f else 1f, spring(stiffness = 800f), label = "thumb")
                Box(
                    contentAlignment = Alignment.CenterEnd,
                    modifier = Modifier
                        .size(TouchWidth, ThumbHeight)
                        .semantics { contentDescription = "Fast scroll" }
                        .pointerInput(state) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                dragFraction = latestGeometry.fractionOf(
                                    state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, latestViewport,
                                )
                                marks = latestMarks(markGap)
                                dragging = true
                                latestOnDragging(true)
                                // Grabbing the thumb stops a fling, or the two would fight over the position.
                                scope.launch { state.stopScroll() }
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        val dy = change.position.y - change.previousPosition.y
                                        change.consume()
                                        if (dy != 0f) {
                                            dragFraction = (dragFraction + dy / travel).coerceIn(0f, 1f)
                                            val t = latestGeometry.targetAt(dragFraction, latestViewport)
                                            state.requestScrollToItem(t.row, t.offset)
                                        }
                                    }
                                } finally {
                                    dragging = false
                                    latestOnDragging(false)
                                }
                            }
                        },
                ) {
                    Surface(
                        shape = RoundedCornerShape(topStart = 26.dp, bottomStart = 26.dp, topEnd = 8.dp, bottomEnd = 8.dp),
                        color = if (dragging) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = if (dragging) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .size(ThumbWidth, ThumbHeight)
                            .graphicsLayer {
                                scaleX = grow
                                scaleY = grow
                                transformOrigin = TransformOrigin(1f, 0.5f)
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.UnfoldMore, contentDescription = null, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * A small chip at the top that names the date under the top edge while the grid scrolls by finger
 * or fling ("3 December 2026"). [label] gets the item index; null hides the chip (non-date sorts).
 */
@Composable
internal fun ScrollDateChip(
    state: LazyGridState,
    geometry: GridGeometry,
    suppressed: Boolean,
    topPadding: Dp,
    label: (Int) -> String?,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collectLatest { scrolling ->
            if (scrolling) {
                shown = true
            } else {
                delay(900)
                shown = false
            }
        }
    }
    val text by remember(geometry, label) {
        derivedStateOf {
            val first = state.firstVisibleItemIndex
            if (geometry.rowCount == 0 || first >= geometry.rowCount) {
                null
            } else {
                var row = first
                while (row < geometry.rowCount - 1 && geometry.isHeader(row)) row++
                geometry.itemIndex(row).takeIf { it >= 0 }?.let(label)
            }
        }
    }
    val atTop by remember { derivedStateOf { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < 8 } }
    Box(modifier.fillMaxSize().padding(top = topPadding + 12.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = shown && !suppressed && !atTop && text != null,
            enter = fadeIn(tween(150)) + slideInVertically(tween(200)) { -it / 2 },
            exit = fadeOut(tween(220)) + slideOutVertically(tween(220)) { -it / 2 },
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shadowElevation = 3.dp,
            ) {
                Text(
                    text = text.orEmpty(),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}
