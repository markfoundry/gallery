package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.settings.AppSettings

/** Placeholder list; the Albums builder replaces this file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    onOpenAlbum: (key: String) -> Unit,
    onOpenCollection: (CollectionKind) -> Unit,
) {
    val albums by vm.albums.collectAsStateWithLifecycle()
    Scaffold(contentWindowInsets = WindowInsets(0), topBar = { TopAppBar(title = { Text("Albums") }) }) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            items(CollectionKind.entries) { kind ->
                Text(kind.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().clickable { onOpenCollection(kind) }.padding(16.dp))
            }
            items(albums, key = { it.key }) { album ->
                Column(Modifier.fillMaxWidth().clickable { onOpenAlbum(album.key) }.padding(16.dp)) {
                    Text(album.name, style = MaterialTheme.typography.titleMedium)
                    Text("${album.count} items", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
