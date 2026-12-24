package com.markfoundry.gallery

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.components.BarHost
import com.markfoundry.gallery.ui.components.LocalBarHost
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.rememberBarHostState
import com.markfoundry.gallery.ui.components.rememberHaptics
import com.markfoundry.gallery.ui.theme.GalleryTheme
import com.markfoundry.gallery.ui.vault.VaultEntry
import com.markfoundry.gallery.vault.Argon2Params
import com.markfoundry.gallery.vault.Argon2id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Debug-only harness: opens [VaultEntry] directly (`am start -n com.markfoundry.gallery/.VaultDebugActivity`).
 * With `--ez bench true` it also logs Argon2id timings on this device under the tag `VaultKdfBench`.
 */
class VaultDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("bench", false)) Thread(::benchmark).start()
        val store = SettingsStore(applicationContext)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            var library by remember { mutableStateOf(emptyList<MediaItem>()) }
            LaunchedEffect(Unit) { library = withContext(Dispatchers.IO) { MediaSource.load(applicationContext) } }
            GalleryTheme(settings) {
                // The shell's bottom slot and haptics, which vault pages use for their toolbars and keypad.
                val barHost = rememberBarHostState()
                CompositionLocalProvider(LocalBarHost provides barHost, LocalHaptics provides rememberHaptics(settings.haptics)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.fillMaxSize()) {
                            VaultEntry(library, onClose = ::finish, settings = settings)
                            BarHost(barHost, navBar = null, docked = false, hideOnScroll = false, modifier = Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
    }

    private fun benchmark() {
        val sets = listOf(Argon2Params.DEFAULT, Argon2Params.LOW_MEMORY, Argon2Params(46 * 1024, 1), Argon2Params(19 * 1024, 2))
        Argon2id.derive("000000".toByteArray(), ByteArray(16), Argon2Params(8 * 1024, 1)) // warm up
        for (p in sets) {
            val times = List(3) {
                val t = System.nanoTime()
                Argon2id.derive("135790".toByteArray(), ByteArray(16) { i -> i.toByte() }, p)
                (System.nanoTime() - t) / 1_000_000
            }
            Log.i("VaultKdfBench", "m=${p.memoryKiB / 1024}MiB t=${p.iterations} p=${p.parallelism}: $times ms (heap limit ${Runtime.getRuntime().maxMemory() shr 20} MiB)")
        }
    }
}
