package com.markfoundry.gallery.ui.albums

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionBar
import com.markfoundry.gallery.ui.components.rememberSelectionState

/** Favorites, Videos, Screenshots, Recently added and Trash (which has its own screen with restore). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    kind: CollectionKind,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
) {
    if (kind == CollectionKind.TRASH) {
        TrashScreen(vm, settings, actions, onOpen, onBack)
        return
    }
    val all by vm.items.collectAsStateWithLifecycle()
    val shown = remember(kind, all, settings.sortKey, settings.sortDescending) {
        val base = Albums.collection(kind, all.orEmpty())
        // "Recently added" is about when items arrived, whatever the library's sort.
        if (kind == CollectionKind.RECENT) Sorting.apply(base, SortKey.ADDED, descending = true)
        else Sorting.apply(base, settings.sortKey, settings.sortDescending)
    }
    val details = remember(shown) {
        listOfNotNull("${SizeFormat.items(shown.size)} · ${SizeFormat.bytes(shown.sumOf { it.sizeBytes })}", Albums.spanLabel(Albums.dateSpan(shown)))
    }
    val selection = rememberSelectionState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BackHandler(enabled = selection.active) { selection.clear() }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            when {
                selection.active -> SelectionBar(selection, shown, settings, actions)
                shown.isEmpty() -> TopAppBar(
                    title = { Text(kind.title) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                )
                else -> CollapsingHeader(kind.title, scroll.state, onBack) {
                    PhotoHero(shown.first(), kind.icon(), kind.title, details)
                }
            }
        },
    ) { padding ->
        if (shown.isEmpty()) {
            val (icon, title, body) = emptyCopy(kind)
            EmptyState(icon, title, body, modifier = Modifier.padding(top = padding.calculateTopPadding()))
        } else {
            MediaGrid(
                items = shown,
                settings = settings,
                onOpen = { onOpen(shown, it) },
                selection = selection,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 8.dp),
                // Date headers only make sense when the list is in capture order.
                grouped = kind != CollectionKind.RECENT,
            )
        }
    }
}

private fun emptyCopy(kind: CollectionKind) = when (kind) {
    CollectionKind.FAVORITES -> Triple(Icons.Outlined.FavoriteBorder, "No favorites yet", "Tap the heart on a photo or video to keep it here.")
    CollectionKind.VIDEOS -> Triple(Icons.Outlined.Videocam, "No videos yet", "Videos you record or save show up here.")
    CollectionKind.SCREENSHOTS -> Triple(Icons.Outlined.Screenshot, "No screenshots", "Screenshots you take show up here.")
    CollectionKind.RECENT -> Triple(Icons.Outlined.Schedule, "Nothing new lately", "Photos and videos added in the last ${Albums.RECENT_DAYS} days show up here.")
    CollectionKind.TRASH -> Triple(kind.icon(), "Trash is empty", "")
}
