package com.markfoundry.gallery.ui.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.common.CenterMessage
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionBar
import com.markfoundry.gallery.ui.components.rememberSelectionState

/** The main timeline: every photo and video, grouped by date. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotosTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
) {
    val all by vm.items.collectAsStateWithLifecycle()
    val shown = remember(all, settings.hideScreenshots, settings.sortKey, settings.sortDescending) {
        val base = all.orEmpty().let { list -> if (settings.hideScreenshots) list.filterNot(Albums::isScreenshot) else list }
        Sorting.apply(base, settings.sortKey, settings.sortDescending)
    }
    val selection = rememberSelectionState()

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (selection.active) {
                SelectionBar(selection, shown, settings, actions)
            } else {
                TopAppBar(title = { Text("Photos") })
            }
        },
    ) { padding ->
        if (shown.isEmpty()) {
            CenterMessage("No photos or videos yet.")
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
