package com.markfoundry.gallery.ui.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.settings.AppSettings

/** Placeholder: shows the tapped photo. The Viewer builder replaces this file. */
@Composable
fun ViewerScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    actions: MediaActions,
    onClose: () -> Unit,
) {
    val session by vm.viewer.collectAsStateWithLifecycle()
    BackHandler(onBack = onClose)
    val item = session?.let { it.items[it.index] } ?: return
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AsyncImage(model = item.uri, contentDescription = item.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    }
}
