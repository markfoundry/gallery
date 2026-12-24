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
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.common.CenterMessage
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionBar
import com.markfoundry.gallery.ui.components.rememberSelectionState

/** Favorites, Videos, Screenshots, Recently added and Trash. The Albums builder owns this file. */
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
    val all by vm.items.collectAsStateWithLifecycle()
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val shown = remember(kind, all, trashed, settings.sortKey, settings.sortDescending) {
        val base = if (kind == CollectionKind.TRASH) trashed else Albums.collection(kind, all.orEmpty())
        Sorting.apply(base, settings.sortKey, settings.sortDescending)
    }
    val selection = rememberSelectionState()
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (selection.active) SelectionBar(selection, shown, settings, actions) else TopAppBar(
                title = { Text(kind.title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        if (shown.isEmpty()) CenterMessage("Nothing here yet.") else MediaGrid(
            items = shown, settings = settings, onOpen = { onOpen(shown, it) }, selection = selection,
            contentPadding = PaddingValues(top = padding.calculateTopPadding()),
        )
    }
}
