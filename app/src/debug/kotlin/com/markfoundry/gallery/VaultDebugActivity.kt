package com.markfoundry.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.theme.GalleryTheme
import com.markfoundry.gallery.ui.vault.VaultEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Debug-only harness: opens [VaultEntry] directly (`am start -n com.markfoundry.gallery/.VaultDebugActivity`). */
class VaultDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = SettingsStore(applicationContext)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            var library by remember { mutableStateOf(emptyList<MediaItem>()) }
            LaunchedEffect(Unit) { library = withContext(Dispatchers.IO) { MediaSource.load(applicationContext) } }
            GalleryTheme(settings) { VaultEntry(library, onClose = ::finish) }
        }
    }
}
