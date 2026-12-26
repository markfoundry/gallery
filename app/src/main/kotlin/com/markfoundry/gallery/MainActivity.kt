package com.markfoundry.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.AppLibraryIndex
import com.markfoundry.gallery.icon.AppIconPolicy
import com.markfoundry.gallery.icon.AppIconSwitcher
import com.markfoundry.gallery.icon.Launcher
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.AppRoot
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.SecureAppWindow
import com.markfoundry.gallery.ui.theme.GalleryTheme

class MainActivity : ComponentActivity() {
    /** The launcher entry the app icon setting and the phone's theme want. Set from composition, applied in [onStop]. */
    @Volatile
    private var wantedLauncher: Launcher? = null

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
            // App icon (docs/ICON.md, "Light and dark"): the launcher entry the setting and the PHONE's theme want now. Only written down
            // here (uiMode is in configChanges, so a theme change reaches this without a restart); onStop applies it.
            val launcher = AppIconPolicy.target(settings.appIcon, isSystemInDarkTheme())
            SideEffect { wantedLauncher = launcher }
            GalleryTheme(settings) { AppRoot(settings, onSettings = store::update) }
        }
    }

    override fun onStop() {
        super.onStop()
        // statsblur: blurred folders that were shown for this session are blurred again once the app leaves the screen.
        PrivateBlur.global.onBackground()
        // The icon changes only now, with the app off the screen: disabling the entry that started the running task makes Android close
        // that task, so doing it in front of the user would throw them out of the app (AppIconSwitcher).
        if (!isChangingConfigurations) wantedLauncher?.let { AppIconSwitcher.syncInBackground(applicationContext, it) }
    }
}
