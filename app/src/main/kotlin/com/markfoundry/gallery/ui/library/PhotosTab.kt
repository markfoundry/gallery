package com.markfoundry.gallery.ui.library

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.ClearSelectionButton
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.ScrollLabels
import com.markfoundry.gallery.ui.components.SelectionActions
import com.markfoundry.gallery.ui.components.SelectionCount
import com.markfoundry.gallery.ui.components.SettingsButton
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import java.text.NumberFormat
import java.util.Locale

/**
 * The main timeline: every photo and video, grouped by date. A large title with the count collapses
 * as the grid scrolls; while selecting, the same bar turns into the selection bar (so nothing jumps).
 * The overflow changes sort, grouping, columns and screenshot hiding through [onSettings].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PhotosTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onSettings: ((AppSettings) -> AppSettings) -> Unit = {},
) {
    val all by vm.items.collectAsStateWithLifecycle()
    val shown = remember(all, settings.hideScreenshots, settings.sortKey, settings.sortDescending) {
        val base = all.orEmpty().let { list -> if (settings.hideScreenshots) list.filterNot(Albums::isScreenshot) else list }
        Sorting.apply(base, settings.sortKey, settings.sortDescending)
    }
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val snackbar = remember { SnackbarHostState() }
    val undo = rememberTrashUndo(snackbar, actions) { all }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val summary = remember(shown) { countSummary(shown) }
    // Trashed or deleted items leave the selection even while the grid is not shown (empty state).
    LaunchedEffect(shown) { selection.retain(shown) }
    // A new order starts at the top, whichever screen changed it; the old position means nothing in it.
    val order = settings.sortKey to settings.sortDescending
    val lastOrder = remember { arrayOf(order) }
    SideEffect {
        if (lastOrder[0] != order) {
            lastOrder[0] = order
            grid.requestScrollToItem(0)
            scrollBehavior.state.heightOffset = 0f
        }
    }
    val selectedSize by remember(selection, shown) {
        derivedStateOf {
            val ids = selection.ids
            if (ids.isEmpty()) "" else ScrollLabels.formatSize(shown.sumOf { if (it.id in ids) it.sizeBytes else 0L })
        }
    }

    val swap = remember { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            val container by animateColorAsState(
                if (selecting) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
                animationSpec = tween(220),
                label = "barColor",
            )
            LargeFlexibleTopAppBar(
                title = {
                    AnimatedContent(selecting, transitionSpec = { swap }, label = "title") { sel ->
                        if (sel) SelectionCount(selection) else Text("Photos")
                    }
                },
                subtitle = {
                    AnimatedContent(selecting, transitionSpec = { swap }, label = "subtitle") { sel ->
                        Text(if (sel) selectedSize else summary)
                    }
                },
                navigationIcon = {
                    AnimatedVisibility(selecting, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
                        ClearSelectionButton(selection)
                    }
                },
                actions = {
                    AnimatedContent(selecting, transitionSpec = { swap }, label = "actions") { sel ->
                        Row {
                            if (sel) {
                                SelectionActions(selection, shown, settings, actions, onTrashed = undo::onTrashed)
                            } else {
                                ViewOptionsButton(settings = settings, onSettings = onSettings, landscape = landscape)
                                SettingsButton()
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = container,
                    scrolledContainerColor = if (selecting) container else MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        AnimatedContent(shown.isEmpty(), transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) }, label = "empty") { empty ->
            if (empty) {
                PhotosEmptyState(
                    onlyScreenshots = settings.hideScreenshots && !all.isNullOrEmpty(),
                    onShowScreenshots = { onSettings { it.copy(hideScreenshots = false) } },
                    modifier = Modifier.padding(padding),
                )
            } else {
                MediaGrid(
                    items = shown,
                    settings = settings,
                    onOpen = { onOpen(shown, it) },
                    selection = selection,
                    state = grid,
                    contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 12.dp),
                    onSettings = onSettings,
                )
            }
        }
    }
}

/** "1,204 photos · 56 videos", or just one of them. */
internal fun countSummary(items: List<MediaItem>, locale: Locale = Locale.getDefault()): String {
    val videos = items.count { it.isVideo }
    val photos = items.size - videos
    val nf = NumberFormat.getIntegerInstance(locale)
    val p = "${nf.format(photos)} ${if (photos == 1) "photo" else "photos"}"
    val v = "${nf.format(videos)} ${if (videos == 1) "video" else "videos"}"
    return when {
        items.isEmpty() -> "Nothing here yet"
        videos == 0 -> p
        photos == 0 -> v
        else -> "$p · $v"
    }
}
