package com.markfoundry.gallery.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.ui.albums.AlbumOptionsHost
import com.markfoundry.gallery.ui.albums.ShowOrganizeNotices
import com.markfoundry.gallery.ui.albums.rememberAlbumNotify
import com.markfoundry.gallery.ui.components.GridStart
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.TabTitle
import com.markfoundry.gallery.ui.components.dot.dotBarHairline
import com.markfoundry.gallery.ui.components.dot.scrolledBarColor
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.cloudgrid.CloudHiddenStore
import com.markfoundry.gallery.cloudgrid.GridFilter
import com.markfoundry.gallery.ui.cloudgrid.CloudGridRules
import com.markfoundry.gallery.ui.cloudgrid.CloudGridSession
import com.markfoundry.gallery.ui.cloudgrid.CloudGridText
import com.markfoundry.gallery.ui.cloudgrid.CloudSelectionChrome
import com.markfoundry.gallery.ui.cloudgrid.EmptyFilterLine
import com.markfoundry.gallery.ui.cloudgrid.GridFilterChips
import com.markfoundry.gallery.ui.cloudgrid.GridOpen
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.components.LocalBarClearance
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.OnTabReselected
import com.markfoundry.gallery.ui.components.SelectionChrome
import com.markfoundry.gallery.ui.components.SelectionTopBar
import com.markfoundry.gallery.ui.components.SettingsButton
import com.markfoundry.gallery.ui.components.TileActions
import com.markfoundry.gallery.ui.components.openInGridOrder
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.components.scrollToStart
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.theme.isDot
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private enum class Content { LOADING, ERROR, EMPTY, GRID }

/** A refresh slower than this shows the 2 dp progress line under the top bar (design 5.46). */
private const val SLOW_SYNC_MS = 400L

/** A scroll to the top from further away jumps to this many screens from the top first, then animates. */
private const val JUMP_SCREENS = 2

/**
 * The Photos timeline (design 5.4): every photo and video, newest first, under a large "Photos" title that collapses
 * as the grid scrolls, with the gear as its only action. The grid draws under the floating bar. Selecting swaps the
 * title for the selection bar and the navigation bar for the selection toolbar. Sort and grouping live in Settings
 * and in a long press on any header, written through [onSettings]. Tapping the Photos tab again scrolls to the top.
 * [topContent] goes above the first section (the partial-access banner, the memory strip). After the last photo come
 * the Albums, Collections and a short Utilities part ([PhotosEndContent], layout A); the album button in the top bar
 * goes straight there. With `gridDirection` bottom to top the timeline mirrors, as in iOS Photos: newest at the bottom
 * where the grid opens, [topContent] under them, and the Albums below that, just past the bottom edge, so scrolling on
 * down from the newest photos reaches them; the tab tapped again goes back to the newest photos, not the Albums.
 * [onOpenAlbum], [onOpenCollection] and [onOpenRoute] open what those parts lead to.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotosTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onSettings: ((AppSettings) -> AppSettings) -> Unit = {},
    topContent: (@Composable () -> Unit)? = null,
    onOpenAlbum: (key: String) -> Unit = {},
    onOpenCollection: (CollectionKind) -> Unit = {},
    onOpenRoute: (route: String) -> Unit = {},
    onOpenCloud: (ids: List<String>, index: Int) -> Unit = { _, _ -> },
) {
    val allState = vm.items.collectAsStateWithLifecycle()
    // The photos this phone moved to the cloud show among the phone's (docs/CLOUD_GRID.md). With none moved and no filter on, the list is the
    // library itself, read as it always was.
    val timeline by vm.timeline.collectAsStateWithLifecycle()
    val all = if (timeline.active) timeline.shown else allState.value
    // The bucket's session (to open the kept thumbnails) is held only while this grid is on and has cloud tiles.
    val hasCloudTiles = timeline.tiles.items.isNotEmpty()
    androidx.lifecycle.compose.LifecycleStartEffect(hasCloudTiles) {
        // Time passed while Photos was away: the records are read again at every start (cheap; a first read that failed is tried again),
        // and with moved photos shown, what Android did to the files in Trash is settled first.
        vm.lookAtMoved(settle = hasCloudTiles)
        if (hasCloudTiles) CloudGridSession.started()
        onStopOrDispose { if (hasCloudTiles) CloudGridSession.stopped() }
    }
    // Their pictures: asked for when Photos comes on and when the moved photos change while it is on (Free up space moved more).
    androidx.lifecycle.compose.LifecycleStartEffect(timeline.tiles) {
        if (hasCloudTiles) vm.keepPreviews()
        onStopOrDispose { }
    }
    val access by vm.access.collectAsStateWithLifecycle()
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    val index by vm.indexStatus.collectAsStateWithLifecycle()
    // Sorted and grouped off the main thread, and kept while the tab is away (Timeline.kt, docs/PERFORMANCE.md).
    val shown = rememberTimeline(all.orEmpty(), settings)
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val start = remember { GridStart() }
    val snackbar = remember { SnackbarHostState() }
    val snackbars = rememberTrashUndo(snackbar, actions, allState)
    val direction = settings.gridDirection
    val bottomUp = direction == GridDirection.BOTTOM_UP
    // A bottom-up grid opens at its newest end with photos under the bar, so the title starts collapsed (tinted); so does a short
    // window (landscape on a phone), where the large title and the memory strip would leave a sliver of the grid (core-12).
    val short = shortWindow(LocalConfiguration.current.screenHeightDp)
    val startCollapsed = bottomUp || short
    val collapsePx = with(LocalDensity.current) { Spacing.xl.toPx() }
    val barState = rememberTopAppBarState(initialHeightOffsetLimit = -collapsePx, initialHeightOffset = if (startCollapsed) -collapsePx else 0f)
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(barState)
    // The bar learns its real collapse distance when it first lays out (a little more than the guess): settle a bar
    // that opened collapsed on it, or it stays part-expanded and part-tinted.
    LaunchedEffect(barState) {
        snapshotFlow { barState.heightOffsetLimit }.collect { limit ->
            if (abs(barState.heightOffset + collapsePx) < 0.5f) barState.heightOffset = limit
        }
    }
    // Turning the phone to landscape collapses the title too; turning back leaves it as the user has it.
    LaunchedEffect(short) {
        if (short) barState.heightOffset = barState.heightOffsetLimit
    }
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val tokens = LocalLookTokens.current
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }
    val slowSync by produceState(false, syncing) {
        if (syncing) {
            delay(SLOW_SYNC_MS)
            value = true
        } else {
            value = false
        }
    }
    // index3: a first build shows its first rows while it reads the rest; the line under the title counts them
    // (design 5.4), only once the read takes longer than the slow-sync delay.
    val firstBuild = index.reading != null && !index.rebuilding
    val slowRead by produceState(false, firstBuild) {
        if (firstBuild) {
            delay(SLOW_SYNC_MS)
            value = true
        } else {
            value = false
        }
    }
    val plainTop: (@Composable () -> Unit)? = if (slowRead) {
        {
            ReadingLine(index.reading)
            topContent?.invoke()
        }
    } else {
        topContent
    }
    val filter = timeline.filter
    // Which files are backed up: the State is handed on and read where it is drawn (a tile's draw pass, the chip's label), never here,
    // so a backup that runs composes neither this screen nor a tile. Only whether there are marks at all is read here.
    val backupMarks = vm.backupMarks.collectAsStateWithLifecycle()
    val marksActive by remember { derivedStateOf { backupMarks.value.active } }
    val chips = CloudGridRules.chips(hasCloudTiles, marksActive, filter)
    val gridTop: (@Composable () -> Unit)? = if (chips.isNotEmpty() || timeline.unshown > 0) {
        {
            // One under the other (the grid's top slot stacks what it is given): the strip and banners, then the chips next to the first section.
            Column {
                plainTop?.invoke()
                if (timeline.unshown > 0) com.markfoundry.gallery.ui.cloudgrid.UnshownLine(timeline.unshown) { onOpenRoute(com.markfoundry.gallery.ui.Route.BACKUP) }
                if (chips.isNotEmpty()) {
                    GridFilterChips(filter, chips, backupMarks, onChoose = { vm.gridFilter.value = it })
                    if (all?.isEmpty() == true) EmptyFilterLine(filter)
                }
            }
        }
    } else {
        plainTop
    }

    // Trashed or deleted items leave the selection even while the grid is not shown (empty state).
    LaunchedEffect(shown) { selection.retain(shown) }
    // A new order starts at the start edge, whichever screen changed it; the old position means nothing in it.
    // Saved as a string, so a change made while Photos was off screen is still seen when it comes back. The grid
    // goes there itself (its startKey); the newest end of a bottom-up grid is under the bar, so the title collapses.
    val order = "${settings.sortKey.name}:${settings.sortDescending}"
    val lastOrder = rememberSaveable { arrayOf(order) }
    val lastDirection = rememberSaveable { arrayOf(direction.name) }
    SideEffect {
        if (lastOrder[0] != order) {
            lastOrder[0] = order
            if (!bottomUp) grid.requestScrollToItem(0)
            scrollBehavior.state.heightOffset = if (bottomUp) scrollBehavior.state.heightOffsetLimit else 0f
        }
        if (lastDirection[0] != direction.name) {
            lastDirection[0] = direction.name
            if (bottomUp) scrollBehavior.state.heightOffset = scrollBehavior.state.heightOffsetLimit
        }
    }
    OnTabReselected(Route.PHOTOS) { scrollToStartEdge(grid, scrollBehavior, direction, motion.reduced, start) }

    // Layout A: a long press on an album after the last photo opens its options here, with the tab's snackbars.
    val haptics = LocalHaptics.current
    var sheetKey by remember { mutableStateOf<String?>(null) }
    val notify = rememberAlbumNotify(snackbar)
    val revealGate = rememberRevealGate(onOpenVault = { onOpenRoute(Route.VAULT) }, say = { notify(it, null) })
    // Hiding or deleting an album from its own screen, opened from the Albums here, comes back with Undo.
    ShowOrganizeNotices(notify)
    val endContent: @Composable () -> Unit = {
        PhotosEndContent(
            vm, bottomUp, onOpenAlbum, onOpenCollection, onOpenRoute,
            onOptions = { album ->
                haptics.perform(HapticFeedbackType.LongPress)
                sheetKey = album.key
            },
        )
    }

    // The grid draws under the floating bar (design 2.7, 6.2): its last row clears the bar by the host's clearance,
    // and the shell leaves this route unpadded (Route.PHOTOS in padsItsOwnBottom).
    val clearance = LocalBarClearance.current
    val albumsOffsetPx = with(LocalDensity.current) { PhotosEnd.albumsOffset(bottomUp, clearance).roundToPx() }
    // The album button is a jump inside this tab, not a screen: Back takes it back once, while the Albums are still shown.
    var jumpedFrom by remember { mutableStateOf<JumpOrigin?>(null) }
    val albumsShown by remember {
        derivedStateOf { grid.layoutInfo.let { PhotosEnd.backReturns(true, it.visibleItemsInfo.lastOrNull()?.index ?: -1, it.totalItemsCount) } }
    }
    fun noteJump() {
        if (!albumsShown) jumpedFrom = JumpOrigin(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset, scrollBehavior.state.heightOffset)
    }
    // Forgotten once the Albums were reached and then left by hand: reaching them again by scrolling has nowhere to go back to.
    LaunchedEffect(jumpedFrom) {
        if (jumpedFrom == null) return@LaunchedEffect
        snapshotFlow { albumsShown }.first { it }
        snapshotFlow { albumsShown }.first { !it }
        jumpedFrom = null
    }
    BackHandler(enabled = jumpedFrom != null && albumsShown) {
        val from = jumpedFrom ?: return@BackHandler
        jumpedFrom = null
        scope.launch {
            grid.scrollToItem(from.index, from.offset)
            scrollBehavior.state.heightOffset = from.barOffset
        }
    }
    val tileActions = remember(actions, snackbars, settings.stripLocationOnShare) {
        TileActions(
            share = { actions.share(listOf(it), settings.stripLocationOnShare) },
            trash = {
                actions.trash(listOf(it))
                snackbars.onTrashed(listOf(it))
            },
            setFavorite = { item, favorite ->
                actions.setFavorite(listOf(item), favorite)
                snackbars.onFavorite(listOf(item), favorite)
            },
        )
    }
    val content = when {
        all == null && index.failed -> Content.ERROR
        all == null -> Content.LOADING
        // A filter that shows nothing keeps the grid, so its chips stay to take it off again.
        shown.isEmpty() && filter == GridFilter.ALL -> Content.EMPTY
        else -> Content.GRID
    }
    // Cold start ends at the first frame with the grid (or the empty state): `Fully drawn` in logcat, and what a
    // startup benchmark reads as time to full display (docs/PERFORMANCE.md).
    ReportDrawnWhen { content != Content.LOADING }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = (clearance - Spacing.xs).coerceAtLeast(0.dp))) },
        topBar = {
            var barHeight by remember { mutableIntStateOf(0) }
            // Next to the rail (any width but compact) the rail already covers a start cutout, so the bars skip that
            // inset and the title lines up with the headers. Integrator request: consume it in the shell instead.
            val barInsets = if (LocalWidthClass.current != WidthClass.COMPACT) {
                TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.End)
            } else {
                TopAppBarDefaults.windowInsets
            }
            val density = LocalDensity.current
            Box {
                LargeTopAppBar(
                    title = { TabTitle("Photos") },
                    actions = {
                        when (PhotosEnd.albumButton(grid = content == Content.GRID, empty = content == Content.EMPTY)) {
                            AlbumButton.JUMP -> ToolbarIconButton(ToolbarAction(ALBUMS_BUTTON, Icons.Outlined.PhotoAlbum, { noteJump(); scope.launch { jumpToAlbums(grid, scrollBehavior, motion.reduced, albumsOffsetPx) } }))
                            AlbumButton.ALL_ALBUMS -> ToolbarIconButton(ToolbarAction(ALBUMS_BUTTON, Icons.Outlined.PhotoAlbum, { onOpenRoute(Route.ALL_ALBUMS) }))
                            null -> Unit
                        }
                        SettingsButton()
                    },
                    collapsedHeight = tokens.topBarHeight,
                    expandedHeight = tokens.topBarHeight + Spacing.xl,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = scrolledBarColor(MaterialTheme.colorScheme.surfaceContainer),
                    ),
                    windowInsets = barInsets,
                    scrollBehavior = scrollBehavior,
                    // Dot: the canvas colour with a hairline along the bottom once the title has collapsed.
                    modifier = Modifier
                        .onSizeChanged { barHeight = it.height }
                        .dotBarHairline { scrollBehavior.state.collapsedFraction }
                        // While selecting, the selection bar is the one top bar: the title and the gear under it are not read (core-23).
                        .then(if (selecting) Modifier.clearAndSetSemantics { } else Modifier),
                )
                // Same height as the title bar under it, so nothing below moves when selection starts.
                AnimatedVisibility(
                    selecting,
                    enter = fadeIn(motion.effects()) + slideInVertically(motion.spatialFast()) { -it / 4 },
                    exit = fadeOut(motion.effectsFast()) + slideOutVertically(motion.spatialFast()) { -it / 4 },
                ) {
                    Box(
                        contentAlignment = Alignment.BottomStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(with(density) { barHeight.toDp() })
                            .background(scrolledBarColor(MaterialTheme.colorScheme.surfaceContainer)),
                    ) {
                        SelectionTopBar(selection, shown, windowInsets = barInsets)
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(content, transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast()) }, label = "photos") { c ->
                when (c) {
                    Content.LOADING -> PhotosLoading(Modifier.padding(top = padding.calculateTopPadding()), index.reading)
                    Content.ERROR -> PhotosReadError(
                        onRebuild = vm::rebuildIndex,
                        modifier = Modifier.padding(top = padding.calculateTopPadding(), bottom = clearance),
                    )
                    Content.EMPTY -> PhotosEmptyState(
                        onlyScreenshots = settings.hideScreenshots && !all.isNullOrEmpty(),
                        partialAccess = access == Access.PARTIAL,
                        onChoosePhotos = { request.launch(MediaAccess.permissionsToRequest()) },
                        onShowScreenshots = { onSettings { it.copy(hideScreenshots = false) } },
                        modifier = Modifier.padding(top = padding.calculateTopPadding(), bottom = clearance),
                    )
                    Content.GRID -> MediaGrid(
                        items = shown,
                        settings = settings,
                        onOpen = {
                            if (!timeline.active) {
                                openInGridOrder(shown, it, direction, onOpen)
                            } else {
                                // A phone file opens the main viewer among the phone's files; a moved photo the Cloud viewer among the moved ones.
                                openInGridOrder(shown, it, direction) { list, at ->
                                    when (val open = CloudGridRules.open(list, at, timeline.tiles)) {
                                        is GridOpen.Phone -> onOpen(open.items, open.index)
                                        is GridOpen.Cloud -> onOpenCloud(open.ids, open.index)
                                        null -> Unit
                                    }
                                }
                            }
                        },
                        selection = selection,
                        state = grid,
                        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = clearance),
                        onSettings = onSettings,
                        topContent = gridTop,
                        backupMarks = CloudGridRules.marksFor(settings.showBackupMarks, backupMarks),
                        tileActions = tileActions,
                        direction = direction,
                        startKey = order,
                        endContent = endContent,
                        start = start,
                    )
                }
            }
            AnimatedVisibility(
                slowSync && all != null,
                enter = fadeIn(motion.effects()),
                exit = fadeOut(motion.effectsSlow()),
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
            ) {
                // Dot: no fixed height, it would clip the 7 dp dots.
                LinearProgressIndicator(Modifier.fillMaxWidth().then(if (LocalUiStyle.current.isDot) Modifier else Modifier.height(Spacing.xs / 2)))
            }
        }
    }

    // With a moved photo among the chosen the bar is the cloud one: the usual actions need the file on the phone.
    val chosenCloud by remember(selection, shown, timeline) {
        // A cloud tile's id is negative: the chosen items are looked up only when one is among them, not at every tick of a drag.
        derivedStateOf { CloudGridRules.cloudSelection(timeline.active, selection.ids) { selection.selected(shown) } }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val cloudChosen = chosenCloud
    if (cloudChosen == null) {
        SelectionChrome(
            selection = selection,
            items = shown,
            settings = settings,
            actions = actions,
            snackbars = snackbars,
            onMessage = { scope.launch { snackbar.showSnackbar(it) } },
        )
    } else {
        CloudSelectionChrome(
            selected = cloudChosen,
            visible = true,
            onRemove = { chosen ->
                val ids = chosen.mapNotNull { timeline.tiles.objectOf(it.id) }
                val store = CloudHiddenStore.of(context)
                store.update { it.with(ids) }
                selection.clear()
                scope.launch {
                    val undo = snackbar.showSnackbar(CloudGridText.removed(ids.size, anyLost = chosen.any { it.cloud?.lost == true }), actionLabel = CloudGridText.UNDO)
                    if (undo == androidx.compose.material3.SnackbarResult.ActionPerformed) store.update { it.without(ids) }
                }
            },
            onMessage = { scope.launch { snackbar.showSnackbar(it) } },
        )
    }
    AlbumOptionsHost(sheetKey, vm, settings, actions, snackbars, revealGate, notify, onDismiss = { sheetKey = null })
}

/** Where the grid stood when the album button was pressed: its first row and scroll, and the top bar's collapse. */
private class JumpOrigin(val index: Int, val offset: Int, val barOffset: Float)

/** The album button's name (its tooltip and what TalkBack says). */
internal const val ALBUMS_BUTTON = "Albums"

/**
 * The album button (layout A): to the Albums ([PhotosEnd.albumsRow], [offsetPx] in: past a bottom-up grid's space above
 * them), by [PhotosEnd.jump]: from far away a jump, close by an animated scroll. The large title collapses on the way,
 * as it would scrolling there.
 */
@OptIn(ExperimentalMaterial3Api::class)
private suspend fun jumpToAlbums(grid: LazyGridState, bar: TopAppBarScrollBehavior, reduced: Boolean, offsetPx: Int) {
    val info = grid.layoutInfo
    if (info.totalItemsCount == 0) return
    val target = PhotosEnd.albumsRow(info.totalItemsCount)
    val shown = info.visibleItemsInfo
    val step = PhotosEnd.jump(target, shown.firstOrNull()?.index ?: 0, shown.lastOrNull()?.index ?: 0, shown.size, reduced)
    val to = bar.state.heightOffsetLimit
    if (step == JumpStep.JUMP) {
        grid.scrollToItem(target, offsetPx)
        bar.state.heightOffset = to
    } else {
        grid.animateScrollToItem(target, offsetPx)
        animate(bar.state.heightOffset, to) { v, _ -> bar.state.heightOffset = v }
    }
}

/**
 * Design 4.4: the selected tab tapped again scrolls to the start: the top, or a bottom-up grid's newest end at the
 * bottom ([start]: above the Albums); already there it does nothing. From further than [JUMP_SCREENS] screens it jumps there first (counted in
 * what is on screen now, so it is the same at every density); reduced motion jumps straight there. The large title
 * expands only at the top (expanded, the bar is transparent); at a bottom-up grid's end, with photos under it, it
 * collapses.
 */
@OptIn(ExperimentalMaterial3Api::class)
private suspend fun scrollToStartEdge(grid: LazyGridState, bar: TopAppBarScrollBehavior, direction: GridDirection, reduced: Boolean, start: GridStart) {
    if (!grid.scrollToStart(direction, reduced, JUMP_SCREENS, start.newestEnd())) return
    val to = if (direction == GridDirection.BOTTOM_UP) bar.state.heightOffsetLimit else 0f
    if (reduced) bar.state.heightOffset = to else animate(bar.state.heightOffset, to) { v, _ -> bar.state.heightOffset = v }
}

/** Windows shorter than this many dp (a phone in landscape) start with the large title collapsed. */
internal const val SHORT_WINDOW_DP = 480

internal fun shortWindow(heightDp: Int): Boolean = heightDp < SHORT_WINDOW_DP
