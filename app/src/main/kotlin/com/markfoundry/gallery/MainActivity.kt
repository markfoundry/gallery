package com.markfoundry.gallery

import android.content.Intent
import android.content.IntentSender
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.AppLibraryIndex
import com.markfoundry.gallery.icon.AppIconPolicy
import com.markfoundry.gallery.icon.AppIconSwitcher
import com.markfoundry.gallery.icon.Launcher
import com.markfoundry.gallery.log.LogFile
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.AppRoot
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.SecureAppWindow
import com.markfoundry.gallery.ui.theme.GalleryTheme

class MainActivity : ComponentActivity() {
    /** The launcher entry the app icon setting and the phone's theme want. Set from composition, applied in [onStop]. */
    @Volatile
    private var wantedLauncher: Launcher? = null

    /**
     * This activity started another one (a chooser, a picker, a system dialog, another app) and has not been in front since. Such a
     * stop is the app handing the user on, not the user leaving it, even when the other activity runs in a task of its own and
     * MainActivity is then the top of its own task: the icon is not switched (docs/ICON.md). Set by the two `start...ForResult`
     * paths every launch goes through, cleared when the activity is resumed again (never on start).
     */
    @Volatile
    private var handedOff = false

    /** The screen a notification asked for, until the app has opened it ([AppLaunch.routeIn]); never asked again after a recreation. */
    private var launchRoute by mutableStateOf<String?>(null)

    /** The library item "Open in" asked the viewer for ([AppLaunch.viewerIn]), until the app has opened it or dropped it. */
    private var launchViewer by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // The saved library index is read while the activity and its first frame are built (docs/PERFORMANCE.md).
        AppLibraryIndex.preload(applicationContext)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            launchRoute = AppLaunch.routeIn(intent)
            launchViewer = AppLaunch.viewerIn(intent)
        }
        val store = SettingsStore(applicationContext)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            // statsblur: Settings > Privacy, "Hide app preview in recent apps", and while blurred folders are shown. The
            // Vault's reference-counted flag, so a vault screen closing never clears it.
            SecureAppWindow(settings.hideRecentsPreview)
            // "Keep a log file": the writer asks the saved choice itself at start; a change made here is told to it.
            LaunchedEffect(settings.keepLogFile) { LogFile.setEnabled(settings.keepLogFile) }
            // App icon (docs/ICON.md, "Light and dark"): the launcher entry the setting and the PHONE's theme want now. Only written down
            // here (uiMode is in configChanges, so a theme change reaches this without a restart); onStop applies it.
            val launcher = AppIconPolicy.target(settings.appIcon, isSystemInDarkTheme())
            SideEffect { wantedLauncher = launcher }
            GalleryTheme(settings) {
                AppRoot(
                    settings,
                    onSettings = store::update,
                    launchRoute = launchRoute,
                    onLaunchRouteOpened = { launchRoute = null },
                    viewerRequest = launchViewer,
                    onViewerRequestHandled = { launchViewer = null },
                )
            }
        }
    }

    // A tap on a notification of a running app arrives here, not in onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AppLaunch.routeIn(intent)?.let { launchRoute = it }
        AppLaunch.viewerIn(intent)?.let { launchViewer = it }
    }

    // The hand-off is forgotten on RESUME only, never on start: onStart also runs when the user returns to this task while the share
    // sheet or chooser this activity opened is still on top (no resume follows), and a later pick of a target that opens its own task
    // would then stop this activity with the flag clear and let the switch remove the gallery task. (A switch waiting out its grace is
    // dropped by any of the app's activities starting: AppIconSwitcher.watchActivityStarts, called from GalleryApp.)
    override fun onResume() {
        super.onResume()
        handedOff = false
    }

    // startActivity, the Compose result launchers (ActivityCompat) and `Activity.startActivity(intent, options)` all end here.
    @Deprecated("The framework's own entry point; every launch goes through it.")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        handedOff = true
        try {
            super.startActivityForResult(intent, requestCode, options)
        } catch (e: RuntimeException) {
            handedOff = false // nothing was started (no app for it): this is still the app in front
            throw e
        }
    }

    // The system dialogs of MediaStore write requests (trash, delete, favourite) and PendingIntents.
    @Deprecated("The framework's own entry point; every launch goes through it.")
    override fun startIntentSenderForResult(
        intent: IntentSender,
        requestCode: Int,
        fillInIntent: Intent?,
        flagsMask: Int,
        flagsValues: Int,
        extraFlags: Int,
        options: Bundle?,
    ) {
        handedOff = true
        try {
            super.startIntentSenderForResult(intent, requestCode, fillInIntent, flagsMask, flagsValues, extraFlags, options)
        } catch (e: IntentSender.SendIntentException) {
            handedOff = false
            throw e
        } catch (e: RuntimeException) {
            handedOff = false
            throw e
        }
    }

    override fun onStop() {
        super.onStop()
        // statsblur: blurred folders that were shown for this session are blurred again once the app leaves the screen.
        PrivateBlur.global.onBackground()
        // The icon changes only when the user has left the app: disabling the entry that started the running task makes Android remove
        // that whole task (a picker on top of it too), so doing it in front of the user would throw them out of the app (AppIconSwitcher).
        wantedLauncher?.let { AppIconSwitcher.onActivityStopped(this, it, handedOff) }
    }
}
