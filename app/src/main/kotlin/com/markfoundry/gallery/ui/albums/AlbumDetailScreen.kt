package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.common.CenterMessage
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionBar
import com.markfoundry.gallery.ui.components.rememberSelectionState

/** One device folder. The Albums builder owns this file. */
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
    val albums by vm.albums.collectAsStateWithLifecycle()
    val album = albums.firstOrNull { it.key == albumKey }
    val shown = remember(album, settings.sortKey, settings.sortDescending) {
        Sorting.apply(album?.items.orEmpty(), settings.sortKey, settings.sortDescending)
    }
    val selection = rememberSelectionState()
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (selection.active) SelectionBar(selection, shown, settings, actions) else TopAppBar(
                title = { Text(album?.name ?: "Album") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        if (shown.isEmpty()) CenterMessage("This folder is empty.") else MediaGrid(
            items = shown, settings = settings, onOpen = { onOpen(shown, it) }, selection = selection,
            contentPadding = PaddingValues(top = padding.calculateTopPadding()),
        )
    }
}
