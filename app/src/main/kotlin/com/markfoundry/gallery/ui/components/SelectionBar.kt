package com.markfoundry.gallery.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings

/** Replaces the screen's top bar while photos are selected. [items] is the list the selection was made in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBar(
    selection: SelectionState,
    items: List<MediaItem>,
    settings: AppSettings,
    actions: MediaActions,
    modifier: Modifier = Modifier,
) {
    val chosen = selection.selected(items)
    TopAppBar(
        modifier = modifier,
        title = { Text("${selection.count} selected") },
        navigationIcon = {
            IconButton(onClick = { selection.clear() }) { Icon(Icons.Filled.Close, contentDescription = "Clear selection") }
        },
        actions = {
            IconButton(onClick = { selection.selectAll(items) }) { Icon(Icons.Outlined.SelectAll, contentDescription = "Select all") }
            IconButton(onClick = { actions.share(chosen, settings.stripLocationOnShare) }) {
                Icon(Icons.Filled.Share, contentDescription = "Share")
            }
            IconButton(onClick = {
                // All favourite already: remove the heart, otherwise add it.
                actions.setFavorite(chosen, favorite = !chosen.all { it.favorite })
                selection.clear()
            }) { Icon(Icons.Filled.Favorite, contentDescription = "Favorite") }
            IconButton(onClick = {
                actions.trash(chosen)
                selection.clear()
            }) { Icon(Icons.Filled.Delete, contentDescription = "Move to trash") }
        },
    )
}
