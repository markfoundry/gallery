package com.markfoundry.gallery.ui.viewer

import android.text.format.DateFormat
import androidx.activity.BackEventCompat
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.domain.ViewerPaging
import com.markfoundry.gallery.settings.AppSettings
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen viewer over the list in `vm.viewer`. The session is a snapshot taken when the viewer
 * opened, so every item is looked up again in the live library (or trash) by id: favourites and
 * deletes made here or elsewhere show at once, and pages that disappear are skipped.
 */
@Composable
fun ViewerScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    @Suppress("UNUSED_PARAMETER") onSettings: ((AppSettings) -> AppSettings) -> Unit,
    actions: MediaActions,
    onClose: () -> Unit,
) {
    val session by vm.viewer.collectAsStateWithLifecycle()
    val live by vm.items.collectAsStateWithLifecycle()
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val liveById = remember(live) { live.orEmpty().associateBy { it.id } }
    val trashById = remember(trashed) { trashed.associateBy { it.id } }
    val s = session ?: return
    val items = remember(s, liveById, trashById) {
        s.items.mapNotNull { if (it.expiresSec > 0) trashById[it.id] else liveById[it.id] }
    }
    val colors = viewerColors(settings.viewerBackground)
    val close by rememberUpdatedState(onClose)

    // Restored or deleted the last item of a trash session: nothing left to show.
    LaunchedEffect(items.isEmpty()) {
        if (items.isEmpty()) {
            delay(250)
            close()
        }
    }
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().background(colors.background))
        return
    }

    ViewerContent(vm, s.items, s.items.getOrNull(s.index)?.id, items, liveById, settings, colors, actions, onClose)
}

/** What the user did that only shows its result after the library reloads (or a system dialog is confirmed). */
private enum class Change { TRASHED, RESTORED, DELETED }

private class Pending(val item: MediaItem, val sessionIndex: Int, val change: Change)

private class Holder<T>(var value: T)

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ViewerContent(
    vm: LibraryViewModel,
    sessionItems: List<MediaItem>,
    startId: Long?,
    items: List<MediaItem>,
    liveById: Map<Long, MediaItem>,
    settings: AppSettings,
    colors: ViewerColors,
    actions: MediaActions,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val snackbars = remember { SnackbarHostState() }
    val locale = LocalConfiguration.current.locales[0]
    val is24h = DateFormat.is24HourFormat(context)
    fun buzz(type: HapticFeedbackType) {
        if (settings.haptics) haptic.performHapticFeedback(type)
    }
    fun say(message: String) {
        scope.launch { snackbars.showSnackbar(message) }
    }

    val startPage = remember { items.indexOfFirst { it.id == startId }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = startPage) { items.size }

    // Keep the same photo on screen when the list changes; when the shown one goes, move to the next.
    val ids = remember(items) { items.map { it.id } }
    val seenIds = remember { Holder(ids) }
    val jumpTo = remember { Holder<Long?>(null) }
    SideEffect {
        if (seenIds.value != ids) {
            val target = jumpTo.value?.let { ids.indexOf(it) }?.takeIf { it >= 0 }
                ?: ViewerPaging.reconcile(seenIds.value, pager.currentPage, ids)
            seenIds.value = ids
            jumpTo.value = null
            if (target >= 0) pager.requestScrollToPage(target)
        }
    }

    val page = pager.currentPage.coerceIn(0, items.lastIndex)
    val current = items[page]

    var chrome by rememberSaveable { mutableStateOf(true) }
    var info by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<MediaItem?>(null) }
    val toggleChrome = { if (settings.tapToHideUi) chrome = !chrome }

    SystemBarsEffect(visible = chrome || !settings.tapToHideUi, lightIcons = colors.lightIcons)
    KeepScreenOnEffect(settings.keepScreenOnInViewer)

    // One player for the whole viewer, playing the settled page only.
    val video = rememberViewerVideo(settings.videoMute, settings.videoLoop)
    val settled = items.getOrNull(pager.settledPage)
    LaunchedEffect(settled?.id) { video.bind(settled?.takeIf { it.isVideo }, settings.videoAutoplay) }
    LaunchedEffect(pager.currentPage) { if (pager.currentPage != pager.settledPage) video.pause() }
    LifecycleResumeEffect(video) { onPauseOrDispose { video.pause() } }

    // Favourite: show the tap at once; the reload brings the real value.
    var favoriteOverride by remember { mutableStateOf<Pair<Long, Boolean>?>(null) }
    LaunchedEffect(liveById) { favoriteOverride = null }
    val favorite = favoriteOverride?.takeIf { it.first == current.id }?.second ?: current.favorite

    // Trash / restore / delete forever finish when the item leaves its list (after any system dialog).
    var pending by remember { mutableStateOf<Pending?>(null) }
    var undone by remember { mutableStateOf<Pending?>(null) }
    LaunchedEffect(items) {
        val p = pending ?: return@LaunchedEffect
        if (items.none { it.id == p.item.id }) {
            pending = null
            when (p.change) {
                Change.TRASHED -> scope.launch {
                    val r = snackbars.showSnackbar("Moved to Trash", actionLabel = "Undo", duration = SnackbarDuration.Long)
                    if (r == SnackbarResult.ActionPerformed) {
                        undone = p
                        actions.restore(listOf(p.item))
                    }
                }
                Change.RESTORED -> say("Restored")
                Change.DELETED -> say("Deleted forever")
            }
        }
    }
    // Undo: once the photo is back in the library, put it back in the viewer and show it.
    LaunchedEffect(liveById, undone) {
        val u = undone ?: return@LaunchedEffect
        val back = liveById[u.item.id] ?: return@LaunchedEffect
        undone = null
        val base = vm.viewer.value?.items ?: sessionItems
        val list = ViewerPaging.reinsert(base, back, u.sessionIndex) { a, b -> a.id == b.id }
        jumpTo.value = back.id
        vm.openViewer(list, list.indexOfFirst { it.id == back.id })
    }
    fun sessionIndexOf(item: MediaItem) = (vm.viewer.value?.items ?: sessionItems).indexOfFirst { it.id == item.id }.coerceAtLeast(0)

    // Swipe down to close, up for info. [drag] follows the finger.
    var drag by remember { mutableStateOf(Offset.Zero) }
    var dragging by remember { mutableStateOf(false) }
    var height by remember { mutableFloatStateOf(1f) }
    val dismiss = (drag.y / (height * 0.4f)).coerceIn(0f, 1f)
    var back by remember { mutableFloatStateOf(0f) }
    var backEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }

    PredictiveBackHandler(enabled = !info && confirmDelete == null) { events ->
        try {
            events.collect {
                back = it.progress
                backEdge = it.swipeEdge
            }
            onClose()
        } catch (e: CancellationException) {
            scope.launch { animate(back, 0f, animationSpec = tween(200)) { v, _ -> back = v } }
            throw e
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { height = it.height.toFloat().coerceAtLeast(1f) }
            .graphicsLayer {
                // Predictive back: the viewer shrinks towards the edge the swipe came from.
                val sc = 1f - 0.1f * back
                scaleX = sc
                scaleY = sc
                translationX = (if (backEdge == BackEventCompat.EDGE_LEFT) 1f else -1f) * back * 24.dp.toPx()
                shape = RoundedCornerShape((28 * back).dp)
                clip = back > 0f
            }
            .background(colors.background.copy(alpha = colors.background.alpha * (1f - dismiss))),
    ) {
        HorizontalPager(
            state = pager,
            key = { items[it].id },
            beyondViewportPageCount = 1,
            pageSpacing = 16.dp,
            modifier = Modifier
                .fillMaxSize()
                .verticalDismiss(
                    downEnabled = settings.swipeDownToClose,
                    onStart = { dragging = true },
                    onDrag = { drag += it },
                    onEnd = { velocity ->
                        dragging = false
                        val y = drag.y
                        val flingPx = 1200f
                        when {
                            y > 0 && (y > height * 0.15f || velocity > flingPx) -> {
                                buzz(HapticFeedbackType.GestureEnd)
                                scope.launch {
                                    animate(Offset.VectorConverter, drag, Offset(drag.x, height * 0.6f), animationSpec = tween(140)) { v, _ -> drag = v }
                                    onClose()
                                }
                            }
                            else -> {
                                if (y < 0 && (-y > height * 0.08f || velocity < -flingPx)) info = true
                                scope.launch {
                                    animate(Offset.VectorConverter, drag, Offset.Zero, animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f)) { v, _ -> drag = v }
                                }
                            }
                        }
                    },
                )
                .graphicsLayer {
                    val up = drag.y < 0
                    translationX = if (up) 0f else drag.x
                    translationY = if (up) drag.y * 0.35f else drag.y
                    val sc = 1f - 0.2f * dismiss
                    scaleX = sc
                    scaleY = sc
                },
        ) { index ->
            val item = items[index]
            if (item.isVideo) {
                VideoPage(item, video, controlsVisible = chrome && !dragging, onTap = toggleChrome)
            } else {
                ZoomableImage(
                    item = item,
                    state = rememberZoomState(),
                    isCurrent = index == pager.currentPage,
                    doubleTapScale = settings.doubleTapZoomPercent / 100f,
                    onTap = toggleChrome,
                )
            }
        }

        val chromeShown = (chrome || !settings.tapToHideUi) && !dragging && back == 0f
        AnimatedVisibility(
            visible = chromeShown,
            enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { -it / 4 },
            exit = fadeOut(tween(200)) + slideOutVertically(tween(200)) { -it / 4 },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            ViewerTopBar(
                title = MediaFormat.title(current.takenMs, current.dateSource, ZoneId.systemDefault(), locale, is24h),
                subtitle = current.bucket.ifEmpty { current.relativePath.trimEnd('/').substringAfterLast('/') },
                colors = colors,
                isImage = !current.isVideo,
                onBack = onClose,
                onInfo = { info = true },
                onShare = { actions.share(listOf(current), settings.stripLocationOnShare) },
                onOpenWith = { if (!ViewerIntents.openWith(context, current)) say("No app can open this") },
                onSetAs = { if (!ViewerIntents.setAs(context, current)) say("No app can use this as a wallpaper") },
            )
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            SnackbarHost(snackbars, Modifier.padding(horizontal = 8.dp))
            AnimatedVisibility(
                visible = chromeShown,
                enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 4 },
                exit = fadeOut(tween(200)) + slideOutVertically(tween(200)) { it / 4 },
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .scrim(colors, top = false)
                        .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility)
                        .padding(top = 24.dp),
                ) {
                    if (current.isVideo && video.loadedId == current.id) VideoControls(video, colors.content)
                    if (items.size > 1) {
                        Filmstrip(items, page, colors) { i -> scope.launch { pager.scrollToPage(i) } }
                    }
                    if (current.expiresSec > 0) {
                        TrashBar(
                            expiresSec = current.expiresSec,
                            colors = colors,
                            onRestore = {
                                pending = Pending(current, sessionIndexOf(current), Change.RESTORED)
                                actions.restore(listOf(current))
                            },
                            onDeleteForever = {
                                if (settings.confirmPermanentDelete) {
                                    confirmDelete = current
                                } else {
                                    pending = Pending(current, sessionIndexOf(current), Change.DELETED)
                                    actions.deletePermanently(listOf(current))
                                }
                            },
                        )
                    } else {
                        ViewerActionBar(
                            colors = colors,
                            favorite = favorite,
                            onShare = { actions.share(listOf(current), settings.stripLocationOnShare) },
                            onFavorite = {
                                val target = !favorite
                                favoriteOverride = current.id to target
                                buzz(if (target) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                                actions.setFavorite(listOf(current), target)
                            },
                            onEdit = { if (!ViewerIntents.edit(context, current)) say("No app on this phone can edit this") },
                            onDelete = {
                                buzz(HapticFeedbackType.Confirm)
                                pending = Pending(current, sessionIndexOf(current), Change.TRASHED)
                                actions.trash(listOf(current))
                            },
                            onInfo = { info = true },
                        )
                    }
                }
            }
        }
    }

    if (info) {
        InfoSheet(
            item = current,
            onDismiss = { info = false },
            onOpenMap = { lat, lon -> if (!ViewerIntents.maps(context, lat, lon)) say("No maps app found") },
        )
    }

    confirmDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete forever?") },
            text = { Text("${if (item.isVideo) "This video" else "This photo"} will be removed from your device. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    buzz(HapticFeedbackType.Confirm)
                    pending = Pending(item, sessionIndexOf(item), Change.DELETED)
                    actions.deletePermanently(listOf(item))
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/**
 * Vertical drags that start at scale 1 (a zoomed photo consumes its own drags first). Downward ones
 * only when [downEnabled]; upward ones open the info sheet. [onEnd] gets the vertical velocity in px/s.
 */
private fun Modifier.verticalDismiss(
    downEnabled: Boolean,
    onStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onEnd: (Float) -> Unit,
): Modifier = pointerInput(downEnabled) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var over = 0f
        val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
            if (overSlop < 0 || downEnabled) {
                over = overSlop
                change.consume()
            }
        } ?: return@awaitEachGesture
        onStart()
        onDrag(Offset(0f, over))
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(start)
        drag(start.id) { change ->
            onDrag(change.positionChange())
            tracker.addPointerInputChange(change)
            change.consume()
        }
        onEnd(tracker.calculateVelocity().y)
    }
}

/** Hides the status and navigation bars with the chrome (they come back with a swipe), and keeps their icons readable. */
@Composable
private fun SystemBarsEffect(visible: Boolean, lightIcons: Boolean) {
    val view = LocalView.current
    val activity = LocalActivity.current ?: return
    val controller = remember(activity) { WindowCompat.getInsetsController(activity.window, view) }
    DisposableEffect(controller) {
        val status = controller.isAppearanceLightStatusBars
        val nav = controller.isAppearanceLightNavigationBars
        val behavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = behavior
            controller.isAppearanceLightStatusBars = status
            controller.isAppearanceLightNavigationBars = nav
        }
    }
    // Every recomposition: the app theme sets these too, and the viewer must win while it is open.
    SideEffect {
        controller.isAppearanceLightStatusBars = !lightIcons
        controller.isAppearanceLightNavigationBars = !lightIcons
    }
    LaunchedEffect(visible) {
        if (visible) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
private fun KeepScreenOnEffect(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}
