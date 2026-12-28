package com.markfoundry.gallery.ui.open

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.cloudlib.ForegroundSweep
import com.markfoundry.gallery.ui.privacy.SecureAppWindow
import com.markfoundry.gallery.ui.theme.GalleryTheme

/**
 * "Open with" and share-in (owner request): ACTION_VIEW of a photo, video or audio file and ACTION_SEND /
 * SEND_MULTIPLE of photos and videos, from `content:` or `file:` Uris. Needs no permission of its own: it reads only
 * what the sender granted, never asks for or keeps a persistable grant, and a Uri that has died shows an error page.
 *
 * Always a standalone viewer ([OpenWithScreen]), which swipes only through what was handed over, also for a photo that is in the
 * library: it is another app's photo for as long as that app is behind it. The activity has no task affinity and every start is a
 * document of its own (see the manifest), so a start never lands on top of the app's own task or of an earlier photo's task, and Back
 * finishes this screen and shows the sender again; a finished one leaves no card in the recent-apps list. A photo that is also in the
 * library has the user's own "Open in" button on the screen, which is the one way on to the app itself ([OpenInApp]).
 */
class OpenWithActivity : ComponentActivity() {
    // cloudlib: this is the app coming to the front too, so the saved copies past their time go (docs/CLOUD_BACKUP.md 13.10).
    override fun onResume() {
        super.onResume()
        ForegroundSweep.onForeground(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val incoming = OpenRequests.items(intent.action, intent.dataString, intent.type, streams(intent), clip(intent.clipData))
        val store = SettingsStore(applicationContext)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            SecureAppWindow(settings.hideRecentsPreview) // statsblur: "Hide app preview in recent apps" covers every screen of the app
            GalleryTheme(settings) { OpenWithScreen(incoming, onClose = ::finish, blurInViewer = settings.blurInViewer) }
        }
    }

    /**
     * The Uris in EXTRA_STREAM, one or a list. [IntentCompat] reads them the same way on every Android version (the platform's typed
     * getters only from Android 14); an extra of another type, or one that holds a class this app does not have (reading it throws), counts as none.
     */
    private fun streams(intent: Intent): List<String> = runCatching {
        buildList {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { add(it.toString()) }
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.filterIsInstance<Uri>()?.forEach { add(it.toString()) }
        }
    }.getOrDefault(emptyList())

    private fun clip(clip: ClipData?): List<String> =
        if (clip == null) emptyList() else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri?.toString() }
}
