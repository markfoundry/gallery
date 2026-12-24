package com.markfoundry.gallery.ui.albums

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PushPin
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionBar
import com.markfoundry.gallery.ui.components.rememberSelectionState

/** One device folder: a cover header with its size and dates, then its photos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    albumKey: String,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val album = albums.firstOrNull { it.key == albumKey }
    val shown = remember(album, settings.sortKey, settings.sortDescending) {
        Sorting.apply(album?.items.orEmpty(), settings.sortKey, settings.sortDescending)
    }
    val details = remember(album) {
        album?.let { listOfNotNull("${SizeFormat.items(it.count)} · ${SizeFormat.bytes(it.totalBytes)}", Albums.spanLabel(Albums.dateSpan(it.items))) }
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
                album == null -> TopAppBar(
                    title = { Text("Folder") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                )
                else -> CollapsingHeader(
                    title = album.name,
                    state = scroll.state,
                    onBack = onBack,
                    actions = {
                        val pinned = prefs.isPinned(album.key)
                        IconButton(onClick = { store.update { if (pinned) it.unpin(album.key) else it.pin(album.key) } }) {
                            Icon(
                                if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                                contentDescription = if (pinned) "Unpin folder" else "Pin folder to top",
                            )
                        }
                    },
                ) {
                    PhotoHero(album.cover, Icons.Outlined.FolderOpen, album.name, details.orEmpty())
                }
            }
        },
    ) { padding ->
        if (shown.isEmpty()) {
            EmptyState(
                Icons.Outlined.FolderOpen,
                "This folder is empty",
                "Its photos and videos were moved or deleted.",
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
                actionLabel = "Back to Albums",
                onAction = onBack,
            )
        } else {
            MediaGrid(
                items = shown,
                settings = settings,
                onOpen = { onOpen(shown, it) },
                selection = selection,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 8.dp),
            )
        }
    }
}
