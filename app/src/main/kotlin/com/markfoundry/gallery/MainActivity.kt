package com.markfoundry.gallery

import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.AppLibraryIndex
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.AppRoot
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.SecureAppWindow
import com.markfoundry.gallery.ui.theme.GalleryTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // The saved library index is read while the activity and its first frame are built (docs/PERFORMANCE.md).
        AppLibraryIndex.preload(applicationContext)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = SettingsStore(applicationContext)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            // statsblur: Settings > Privacy, "Hide app preview in recent apps", and while blurred folders are shown. The
            // Vault's reference-counted flag, so a vault screen closing never clears it.
            SecureAppWindow(settings.hideRecentsPreview)
            GalleryTheme(settings) { AppRoot(settings, onSettings = store::update) }
        }
    }

    /** A finger on the app slows any running scan to a trickle (perf/ScanBudget), so a scroll is never janked. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        Perf.noteInput()
        return super.dispatchTouchEvent(ev)
    }

    override fun onStop() {
        super.onStop()
        // statsblur: blurred folders that were shown for this session are blurred again once the app leaves the screen.
        PrivateBlur.global.onBackground()
    }
}
