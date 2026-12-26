package com.markfoundry.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.AppLibraryIndex
import com.markfoundry.gallery.icon.AppIconPolicy
import com.markfoundry.gallery.icon.AppIconSwitcher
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
            // App icon (docs/ICON.md, "Light and dark"): the launcher entry for the setting and the PHONE's theme. Keyed on the entry, so it
            // runs at the start, when the phone's theme changes while the app is open (uiMode is in configChanges: no restart) and when the
            // setting changes, and a Dark icon never reacts to the theme. The switcher does the package manager's work off the main thread.
            val launcher = AppIconPolicy.target(settings.appIcon, isSystemInDarkTheme())
            LaunchedEffect(launcher) { AppIconSwitcher.sync(applicationContext, launcher) }
            GalleryTheme(settings) { AppRoot(settings, onSettings = store::update) }
        }
    }

    override fun onStop() {
        super.onStop()
        // statsblur: blurred folders that were shown for this session are blurred again once the app leaves the screen.
        PrivateBlur.global.onBackground()
    }
}
