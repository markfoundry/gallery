package com.markfoundry.gallery

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.cleanup.CleanupScreen
import com.markfoundry.gallery.ui.editor.EditorScreen
import com.markfoundry.gallery.ui.theme.GalleryTheme

/**
 * Debug-only entry to the engines until the shell routes exist:
 * `adb shell am start -n com.markfoundry.gallery/.EnginesHarnessActivity --es screen editor --el id <media id>`
 * or `--es screen cleanup`. Saved copies are logged under the tag "EnginesHarness".
 */
class EnginesHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = SettingsStore(applicationContext)
        val screen = intent.getStringExtra("screen") ?: "editor"
        val id = intent.getLongExtra("id", -1L)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            GalleryTheme(settings) {
                val vm: LibraryViewModel = viewModel()
                val items by vm.items.collectAsStateWithLifecycle()
                val actions = rememberMediaActions(onChanged = vm::refresh)
                if (screen == "cleanup") {
                    CleanupScreen(vm, actions, onBack = ::finish)
                } else {
                    val item = items?.let { list -> list.firstOrNull { it.id == id } ?: list.firstOrNull { !it.isVideo } }
                    if (item != null) {
                        EditorScreen(item, onClose = ::finish, onSaved = { copy ->
                            Log.i(TAG, "EnginesHarness: saved original=${item.id} copy=${copy.id} name=${copy.name} folder=${copy.relativePath} notes=${copy.notes}")
                            Toast.makeText(this, "Saved as a copy", Toast.LENGTH_SHORT).show()
                            vm.refresh()
                        })
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "EnginesHarness"
    }
}
