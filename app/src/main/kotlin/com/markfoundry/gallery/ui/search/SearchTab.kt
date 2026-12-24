package com.markfoundry.gallery.ui.search

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.common.CenterMessage
import com.markfoundry.gallery.ui.components.MediaGrid

/** Placeholder: name contains the text. The Search builder replaces this file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
) {
    val all by vm.items.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val results = remember(all, query) { if (query.isBlank()) emptyList() else all.orEmpty().filter { it.name.contains(query, ignoreCase = true) } }
    Scaffold(contentWindowInsets = WindowInsets(0), topBar = { TopAppBar(title = { Text("Search") }) }) { padding ->
        androidx.compose.foundation.layout.Column(Modifier.padding(padding)) {
            OutlinedTextField(query, { query = it }, label = { Text("Search by name") }, modifier = Modifier.fillMaxWidth().padding(16.dp), singleLine = true)
            if (results.isEmpty()) CenterMessage(if (query.isBlank()) "Type to search." else "No matches.")
            else MediaGrid(results, settings, onOpen = { onOpen(results, it) }, contentPadding = PaddingValues(bottom = 8.dp))
        }
    }
}
