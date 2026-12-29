package com.markfoundry.gallery.ui.components

import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.collection.IntList
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.markfoundry.gallery.ui.components.dot.DotBubble
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.Spacing
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val ThumbWidth = 28.dp
private val ThumbHeight = 52.dp
private val DotThumbWidth = 26.dp
private val TouchWidth = 48.dp
private val TouchHeight = 72.dp
private val EdgeInset = 2.dp
private val ThumbIcon = 20.dp
private val BubbleGap = Spacing.s
private val SlideIn = Spacing.m

/** At most one year label per this much track (design 5.5). */
private val RailGap = 40.dp
private val BubbleShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 4.dp, bottomStart = 18.dp)
private const val IDLE_HIDE_MS = 1_500L
private const val HINT_MS = 3_000L
private const val GROW = 1.15f

/** The months the scroller's accessibility node steps through: item indices where a month starts, and how to say one. */
internal class ScrollerMonths(val starts: () -> IntList, val spoken: (itemIndex: Int) -> String?)

/**
 * The thumb on the end edge that jumps through a whole library (design 5.5 and 7.3): a 28 x 52 `primary` capsule
 * with a 48 x 72 touch area. It appears while the grid scrolls and leaves 1.5 s after; when hidden it is not composed,
 * so it never steals a tap from the tiles under it (with TalkBack on it stays, as the one adjustable node).
 *
 * Dragging is direct ([LazyGridState.requestScrollToItem] through [geometry]'s prefix sums, so the thumb travels with
 * the content): a bubble names the month ([label]), a year rail fades in along the edge, and each new month ticks.
 * On release the grid lands where [landing] says (the first row of the shown month at the top); with [keepsFarEnd] (end
 * content after the photos) a TOP_DOWN grid let go at the far end of the track stays there ([GridOrder.staysAtFarEnd];
 * a BOTTOM_UP grid has its end content past the newest photos, so it lands on them). A BOTTOM_UP [direction] starts
 * at the bottom: the bubble names the row at the bottom edge, next to where the thumb starts.
 *
 * While the thumb moves, [loads] is paused (design 5.5: the grid may show placeholders during a drag): every frame
 * shows a new page of tiles, and loading each page's thumbnails only to drop them a frame later kept the main thread
 * waiting on garbage collection (docs/PERFORMANCE.md, round 4). Once the thumb rests for [REST_MS] or lets go, the
 * tiles on screen load a few a frame ([ThumbLoads.resume]), and so does the page a landing jumps to.
 */
@Composable
internal fun FastScroller(
    state: LazyGridState,
    geometry: GridGeometry,
    viewportPx: Int,
    topPadding: Dp,
    bottomPadding: Dp,
    label: (itemIndex: Int) -> String,
    yearMarks: (minGap: Float) -> List<TrackMark>,
    landing: (itemIndex: Int) -> ScrollTarget,
    months: ScrollerMonths,
    modifier: Modifier = Modifier,
    direction: GridDirection = GridDirection.TOP_DOWN,
    loads: ThumbLoads? = null,
    keepsFarEnd: Boolean = false,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val context = LocalContext.current
    val talkBack = rememberTouchExploration(context)
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    // Dot: which way the bubble's characters roll (7.D6), +1 while dragging towards the end.
    var roll by remember { mutableIntStateOf(1) }
    val shown by rememberHeldVisible(state) { state.isScrollInProgress || dragging }
    val latestGeometry by rememberUpdatedState(geometry)
    val latestViewport by rememberUpdatedState(viewportPx)
    val latestLabel by rememberUpdatedState(label)
    val latestMarks by rememberUpdatedState(yearMarks)
    val latestLanding by rememberUpdatedState(landing)
    val latestDirection by rememberUpdatedState(direction)
    val latestKeepsFarEnd by rememberUpdatedState(keepsFarEnd)
    var marks by remember { mutableStateOf(emptyList<TrackMark>()) }
    val scope = rememberCoroutineScope()
    val hint = rememberScrollerHint(context, shown)

    fun currentFraction() = latestGeometry.fractionOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, latestViewport)

    /** The item the bubble names at [fraction]: the top row's, or a bottom-up grid's bottom row's. */
    fun itemAt(fraction: Float): Int {
        val g = latestGeometry
        return GridOrder.probeItem(g, g.scrollAt(fraction, latestViewport), latestViewport, latestDirection)
    }

    // Kept after the drag ends so the bubble does not go blank while it fades out.
    val dragLabel by remember {
        derivedStateOf { itemAt(dragFraction).let { if (it >= 0) latestLabel(it) else "" } }
    }
    LaunchedEffect(dragLabel) { if (dragging && dragLabel.isNotEmpty()) haptics.perform(HapticFeedbackType.SegmentFrequentTick) }
    // What TalkBack reads: the month at the top of the screen (at the bottom for a bottom-up grid).
    val topItem by remember {
        derivedStateOf {
            val g = latestGeometry
            GridOrder.probeItem(g, g.scrollOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset), latestViewport, latestDirection)
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().padding(top = topPadding, bottom = bottomPadding)) {
        val density = LocalDensity.current
        val thumbPx = with(density) { ThumbHeight.toPx() }
        val travel = (constraints.maxHeight - thumbPx).coerceAtLeast(1f)
        val markGap = with(density) { RailGap.toPx() } / travel
        val touchLift = with(density) { ((TouchHeight - ThumbHeight) / 2).toPx() }

        // Years along the track while dragging; the thumb slides over them.
        AnimatedVisibility(
            visible = dragging && marks.isNotEmpty(),
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(motion.effects()),
            exit = fadeOut(motion.effectsSlow()),
        ) {
            Box(Modifier.fillMaxHeight()) {
                for (mark in marks) {
                    Text(
                        text = mark.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset { IntOffset(0, (mark.fraction * travel + thumbPx / 2 - Spacing.s.toPx()).roundToInt()) }
                            .padding(end = Spacing.xs)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh, GalleryShape.full)
                            .padding(horizontal = Spacing.s - Spacing.xs / 2),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = shown || talkBack,
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(motion.effects()) + slideInHorizontally(motion.spatial()) { with(density) { SlideIn.roundToPx() } },
            exit = fadeOut(motion.effectsSlow()) + slideOutHorizontally(motion.spatial()) { with(density) { SlideIn.roundToPx() } },
        ) {
            Box(
                modifier = Modifier
                    .height(TouchHeight)
                    .offset {
                        val f = if (dragging) dragFraction else currentFraction()
                        IntOffset(0, (f * travel - touchLift).roundToInt())
                    },
            ) {
                val bubble = if (hint.value && !dragging) HINT else dragLabel
                AnimatedVisibility(
                    visible = (dragging && dragLabel.isNotEmpty()) || hint.value,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = EdgeInset + ThumbWidth + BubbleGap),
                    enter = fadeIn(motion.effectsFast()) + scaleIn(motion.spatialFast(), initialScale = 0.6f, transformOrigin = TransformOrigin(1f, 0.5f)),
                    exit = fadeOut(motion.effects()) + scaleOut(motion.spatialFast(), targetScale = 0.6f, transformOrigin = TransformOrigin(1f, 0.5f)),
                ) {
                    if (LocalUiStyle.current.isDot) {
                        DotBubble(bubble, roll)
                        return@AnimatedVisibility
                    }
                    Surface(
                        shape = BubbleShape,
                        color = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        shadowElevation = if (LocalThemeFlags.current.amoled) 0.dp else FLOATING_SHADOW,
                    ) {
                        Text(
                            text = bubble,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = Spacing.sm + Spacing.xs / 2, vertical = Spacing.s - 1.dp),
                        )
                    }
                }
                val grow by animateFloatAsState(if (dragging) GROW else 1f, motion.spatialFast(), label = "thumb")
                Box(
                    contentAlignment = Alignment.CenterEnd,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(TouchWidth, TouchHeight)
                        .semantics {
                            contentDescription = "Scroll position"
                            val m = months
                            val starts = m.starts()
                            if (starts.size < 2) return@semantics
                            val now = monthOf(starts, topItem)
                            m.spoken(topItem)?.let { stateDescription = it }
                            progressBarRangeInfo = ProgressBarRangeInfo(now.toFloat(), 0f..(starts.size - 1).toFloat(), steps = starts.size - 2)
                            setProgress { v ->
                                val i = v.roundToInt().coerceIn(0, starts.size - 1)
                                val t = latestLanding(starts[i])
                                state.requestScrollToItem(t.row, t.offset)
                                true
                            }
                        }
                        .pointerInput(state) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                hint.value = false
                                dragFraction = currentFraction()
                                marks = latestMarks(markGap)
                                dragging = true
                                // Grabbing the thumb stops a fling, or the two would fight over the position.
                                scope.launch { state.stopScroll() }
                                var lastMove = 0L
                                val rest = loads?.let { l ->
                                    scope.launch {
                                        while (true) {
                                            delay(REST_POLL_MS)
                                            if (l.paused && SystemClock.uptimeMillis() - lastMove >= REST_MS) l.resume { visibleRows(state) }
                                        }
                                    }
                                }
                                var released = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            released = true
                                            break
                                        }
                                        val dy = change.position.y - change.previousPosition.y
                                        change.consume()
                                        if (dy != 0f) {
                                            lastMove = SystemClock.uptimeMillis()
                                            if (loads != null && !loads.paused) loads.pause()
                                            val r = if (dy > 0f) 1 else -1
                                            if (r != roll) roll = r
                                            dragFraction = (dragFraction + dy / travel).coerceIn(0f, 1f)
                                            val t = latestGeometry.targetAt(dragFraction, latestViewport)
                                            state.requestScrollToItem(t.row, t.offset)
                                        }
                                    }
                                } finally {
                                    rest?.cancel()
                                    // Land on the first row of the month the bubble showed (design 5.5).
                                    if (released && !GridOrder.staysAtFarEnd(dragFraction, latestDirection, latestKeepsFarEnd)) {
                                        val item = itemAt(dragFraction)
                                        if (item >= 0) latestLanding(item).let {
                                            // A landing that moves the grid shows a new page, which loads in steps too.
                                            if (it.row != state.firstVisibleItemIndex || it.offset != state.firstVisibleItemScrollOffset) loads?.pause()
                                            state.requestScrollToItem(it.row, it.offset)
                                        }
                                    }
                                    loads?.resume { visibleRows(state) }
                                    dragging = false
                                }
                            }
                        },
                ) {
                    val amoled = LocalThemeFlags.current.amoled
                    Surface(
                        shape = GalleryShape.full,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shadowElevation = if (amoled) 0.dp else FLOATING_SHADOW,
                        modifier = Modifier
                            .padding(end = EdgeInset)
                            .size(if (LocalUiStyle.current.isDot) DotThumbWidth else ThumbWidth, ThumbHeight)
                            .graphicsLayer {
                                scaleX = grow
                                scaleY = grow
                                transformOrigin = TransformOrigin(1f, 0.5f)
                            }
                            .then(if (amoled) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, GalleryShape.full) else Modifier),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.UnfoldMore, contentDescription = null, modifier = Modifier.size(ThumbIcon))
                        }
                    }
                }
            }
        }
    }
}

private const val HINT = "Drag to jump through time"

/** The lazy-grid rows on screen now, or null when none are. */
private fun visibleRows(state: LazyGridState): IntRange? =
    state.layoutInfo.visibleItemsInfo.let { if (it.isEmpty()) null else it.first().index..it.last().index }

/** The thumb counts as resting (its page loads) after this long without moving. */
internal const val REST_MS = 150L
private const val REST_POLL_MS = 50L

/** Index in [starts] of the month that holds [item]. */
internal fun monthOf(starts: IntList, item: Int): Int {
    if (starts.isEmpty()) return 0
    var lo = 0
    var hi = starts.size - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (starts[mid] <= item) lo = mid else hi = mid - 1
    }
    return lo
}

/** True while [busy] holds, and for 1.5 s after it stops (so the thumb fades out a moment later). */
@Composable
private fun rememberHeldVisible(key: Any, busy: () -> Boolean): State<Boolean> {
    val visible = remember { mutableStateOf(false) }
    val latestBusy by rememberUpdatedState(busy)
    LaunchedEffect(key) {
        snapshotFlow { latestBusy() }.collectLatest { now ->
            if (now) {
                visible.value = true
            } else {
                delay(IDLE_HIDE_MS)
                visible.value = false
            }
        }
    }
    return visible
}

/**
 * "Drag to jump through time", shown in the bubble the first time the thumb ever appears (design 5.5), then never
 * again. The flag is a private preference, not a setting.
 */
@Composable
private fun rememberScrollerHint(context: Context, shown: Boolean): androidx.compose.runtime.MutableState<Boolean> {
    val prefs = remember(context) { context.getSharedPreferences(HINT_PREFS, Context.MODE_PRIVATE) }
    val hint = remember { mutableStateOf(false) }
    LaunchedEffect(shown) {
        if (shown && !prefs.getBoolean(HINT_KEY, false)) {
            prefs.edit().putBoolean(HINT_KEY, true).apply()
            hint.value = true
            delay(HINT_MS)
            hint.value = false
        }
    }
    return hint
}

private const val HINT_PREFS = "grid_hints"
private const val HINT_KEY = "scrollerHintShown"

/** TalkBack or another touch-exploration service is on: the thumb then stays, so it can be found and adjusted. */
@Composable
private fun rememberTouchExploration(context: Context): Boolean {
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    LifecycleResumeEffect(manager) {
        on = manager?.isTouchExplorationEnabled == true
        onPauseOrDispose {}
    }
    return on
}
