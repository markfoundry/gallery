package com.markfoundry.gallery.ui.vault

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.android.VaultHolder
import com.markfoundry.gallery.vault.android.VaultLifecycleEffect
import com.markfoundry.gallery.vault.android.VaultSecureWindow

/**
 * Entry to the vault for the app shell. PLACEHOLDER UI: plain screens that exercise the engine; the designed
 * screens (DESIGN 5.28 to 5.33) replace everything in `ui/vault` except [VaultCopy], keeping this signature.
 *
 * [library] is what "Add" can pick from (the shell passes `LibraryViewModel.items`). The vault locks when
 * this leaves the screen, when the app goes to the background (after the vault's lock delay), and on "Lock".
 */
@Composable
fun VaultEntry(library: List<MediaItem>, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { VaultController(VaultHolder.get(context), scope) }
    VaultScreens(controller, library, onClose, modifier)
}

@Composable
fun VaultScreens(controller: VaultController, library: List<MediaItem>, onClose: () -> Unit, modifier: Modifier = Modifier) {
    VaultSecureWindow()
    VaultLifecycleEffect(controller.vault)
    DisposableEffect(controller) { onDispose { controller.lock() } }
    BackHandler(onBack = onClose)
    val state by controller.state.collectAsStateWithLifecycle()
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (val s = state) {
            VaultState.NotSetUp -> PlainSetup(controller, onClose)
            is VaultState.Locked -> PlainUnlock(controller, s, onClose)
            is VaultState.Open -> if (s.mustChangePin) PlainNewPin(controller) else PlainHome(controller, s, library, onClose)
        }
    }
}
