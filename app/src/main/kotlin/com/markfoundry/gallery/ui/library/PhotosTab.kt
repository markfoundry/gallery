package com.markfoundry.gallery.ui.library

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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.components.LocalBarHost
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.OnTabReselected
import com.markfoundry.gallery.ui.components.SelectionChrome
import com.markfoundry.gallery.ui.components.SelectionTopBar
import com.markfoundry.gallery.ui.components.SettingsButton
import com.markfoundry.gallery.ui.components.TileActions
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Content { LOADING, EMPTY, GRID }

/** A refresh slower than this shows the 2 dp progress line under the top bar (design 5.46). */
private const val SLOW_SYNC_MS = 400L

/** A scroll to the top from further away jumps to this many screens from the top first, then animates. */
private const val JUMP_SCREENS = 2

/**
 * The Photos timeline (design 5.4): every photo and video, newest first, under a large "Photos" title that collapses
 * as the grid scrolls, with the gear as its only action. The grid draws under the floating bar. Selecting swaps the
 * title for the selection bar and the navigation bar for the selection toolbar. Sort and grouping live in Settings
 * and in a long press on any header, written through [onSettings]. Tapping the Photos tab again scrolls to the top.
 * [topContent] goes above the first section (the partial-access banner, the memory strip).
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
) {
    val all by vm.items.collectAsStateWithLifecycle()
    val access by vm.access.collectAsStateWithLifecycle()
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    val shown = remember(all, settings.hideScreenshots, settings.sortKey, settings.sortDescending) {
        val base = all.orEmpty().let { list -> if (settings.hideScreenshots) list.filterNot(Albums::isScreenshot) else list }
        Sorting.apply(base, settings.sortKey, settings.sortDescending)
    }
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val snackbar = remember { SnackbarHostState() }
    val snackbars = rememberTrashUndo(snackbar, actions) { all }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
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

    // Trashed or deleted items leave the selection even while the grid is not shown (empty state).
    LaunchedEffect(shown) { selection.retain(shown) }
    // A new order starts at the top, whichever screen changed it; the old position means nothing in it.
    // Saved as a string, so a change made while Photos was off screen is still seen when it comes back.
    val order = "${settings.sortKey.name}:${settings.sortDescending}"
    val lastOrder = rememberSaveable { arrayOf(order) }
    SideEffect {
        if (lastOrder[0] != order) {
            lastOrder[0] = order
            grid.requestScrollToItem(0)
            scrollBehavior.state.heightOffset = 0f
        }
    }
    OnTabReselected(Route.PHOTOS) { scrollToTop(grid, scrollBehavior) }

    // The grid draws under the floating bar (design 2.7, 6.2): its last row clears the bar by the host's clearance,
    // and the shell leaves this route unpadded (Route.PHOTOS in padsItsOwnBottom).
    val clearance = LocalBarHost.current.clearance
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
        all == null -> Content.LOADING
        shown.isEmpty() -> Content.EMPTY
        else -> Content.GRID
    }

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
                    title = { Text("Photos", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
                    actions = { SettingsButton() },
                    collapsedHeight = tokens.topBarHeight,
                    expandedHeight = tokens.topBarHeight + Spacing.xl,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    windowInsets = barInsets,
                    scrollBehavior = scrollBehavior,
                    modifier = Modifier.onSizeChanged { barHeight = it.height },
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
                            .background(MaterialTheme.colorScheme.surfaceContainer),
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
                    Content.LOADING -> PhotosLoading(Modifier.padding(top = padding.calculateTopPadding()))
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
                        onOpen = { onOpen(shown, it) },
                        selection = selection,
                        state = grid,
                        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = clearance),
                        onSettings = onSettings,
                        topContent = topContent,
                        tileActions = tileActions,
                    )
                }
            }
            AnimatedVisibility(
                slowSync && all != null,
                enter = fadeIn(motion.effects()),
                exit = fadeOut(motion.effectsSlow()),
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
            ) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(Spacing.xs / 2))
            }
        }
    }

    SelectionChrome(
        selection = selection,
        items = shown,
        settings = settings,
        actions = actions,
        snackbars = snackbars,
        onMessage = { scope.launch { snackbar.showSnackbar(it) } },
    )
}

/**
 * Design 4.4: the selected tab tapped again scrolls to the top; at the top it does nothing. From further than
 * [JUMP_SCREENS] screens it jumps there first (counted in what is on screen now, so it is the same at every density).
 * The large title expands only once the grid is at the top: expanded, the bar is transparent.
 */
@OptIn(ExperimentalMaterial3Api::class)
private suspend fun scrollToTop(grid: LazyGridState, bar: TopAppBarScrollBehavior) {
    if (grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0) return
    val jump = grid.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1) * JUMP_SCREENS
    if (grid.firstVisibleItemIndex > jump) grid.scrollToItem(jump)
    grid.animateScrollToItem(0)
    animate(bar.state.heightOffset, 0f) { v, _ -> bar.state.heightOffset = v }
}
