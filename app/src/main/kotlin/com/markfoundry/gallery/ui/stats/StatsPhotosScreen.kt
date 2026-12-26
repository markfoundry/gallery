package com.markfoundry.gallery.ui.stats

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.domain.StatsCompute
import com.markfoundry.gallery.domain.StatsSlice
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.SelectionActionsHost
import com.markfoundry.gallery.ui.albums.aboveBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.rememberSubtitleFade
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.openInGridOrder
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.theme.Spacing
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The photos behind one number of the Stats screen: a day, a year, a folder, a format, an hour. The same grid, viewer
 * and selection actions as an album; the list is picked off the main thread, newest first, from what the library shows
 * (hidden albums stay out, like in the numbers).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatsPhotosScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    slice: StatsSlice,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val prefs by remember(context) { OrganizeStores.albumPrefs(context) }.flow.collectAsStateWithLifecycle()
    val allState = vm.items.collectAsStateWithLifecycle()
    val all by allState
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(zone) { StatsCompute.epochDayOf(System.currentTimeMillis(), zone) }
    val shown by produceState<List<MediaItem>?>(null, slice, all, prefs.hidden) {
        val library = all ?: return@produceState
        value = withContext(Dispatchers.Default) {
            Sorting.apply(slice.pick(Albums.visibleItems(library, prefs.hidden), zone, today), SortKey.TAKEN, descending = true)
        }
    }
    val gridSettings = remember(settings) { settings.copy(sortKey = SortKey.TAKEN, sortDescending = true) }
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val undo = rememberTrashUndo(snackbar, actions, allState)
    val items = shown.orEmpty()

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            BarOrSelection(selection, items) {
                PushedTopBar(
                    title = slice.title(zone),
                    onBack = onBack,
                    scroll = scroll,
                    subtitle = shown?.let { SizeFormat.items(it.size) },
                    subtitleFade = rememberSubtitleFade(grid),
                )
            }
        },
    ) { padding ->
        when {
            shown == null -> EmptyState(Icons.Outlined.PhotoLibrary, "Finding photos", Modifier.padding(padding).appear(), tone = EmptyTone.WORKING)
            items.isEmpty() -> EmptyState(
                Icons.Outlined.PhotoLibrary,
                "Nothing here",
                Modifier.padding(padding).appear(),
                body = "No photos are left in this part of your library.",
            )
            else -> MediaGrid(
                items = items,
                settings = gridSettings,
                onOpen = { openInGridOrder(items, it, settings.gridDirection, onOpen) },
                selection = selection,
                state = grid,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = barClearance() + Spacing.m),
                fastScroll = settings.fastScroller,
                direction = settings.gridDirection,
            )
        }
    }
    SelectionActionsHost(selection, items, settings, actions, snackbar, onTrashed = undo::onTrashed)
}
