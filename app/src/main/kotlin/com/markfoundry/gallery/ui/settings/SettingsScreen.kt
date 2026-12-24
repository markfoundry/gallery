package com.markfoundry.gallery.ui.settings

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.settings.AppSettings

/** Placeholder. The Settings builder replaces this file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    vm: LibraryViewModel,
) {
    Scaffold(contentWindowInsets = WindowInsets(0), topBar = { TopAppBar(title = { Text("Settings") }) }) { padding ->
        Text("Settings come here.", modifier = Modifier.padding(padding).padding(16.dp))
    }
}
