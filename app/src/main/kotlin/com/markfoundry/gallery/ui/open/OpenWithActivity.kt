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
import com.markfoundry.gallery.MainActivity
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.settings.SettingsStore
import com.markfoundry.gallery.ui.privacy.SecureAppWindow
import com.markfoundry.gallery.ui.theme.GalleryTheme

/**
 * "Open with" and share-in (owner request): ACTION_VIEW of a photo, video or audio file and ACTION_SEND /
 * SEND_MULTIPLE of photos and videos, from `content:` or `file:` Uris. Needs no permission of its own: it reads only
 * what the sender granted, never asks for or keeps a persistable grant, and a Uri that has died shows an error page.
 *
 * A single MediaStore photo or video, while the app sees the whole library, opens in the library's own viewer
 * ([PendingOpen]); everything else in [OpenWithScreen], which swipes only through what was handed over.
 */
class OpenWithActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val incoming = OpenRequests.items(intent.action, intent.dataString, intent.type, streams(intent), clip(intent.clipData))
        if (savedInstanceState == null && handOver(incoming)) return
        val store = SettingsStore(applicationContext)
        setContent {
            val settings by store.flow.collectAsStateWithLifecycle()
            SecureAppWindow(settings.hideRecentsPreview) // statsblur: "Hide app preview in recent apps" covers every screen of the app
            GalleryTheme(settings) { OpenWithScreen(incoming, onClose = ::finish, blurInViewer = settings.blurInViewer) }
        }
    }

    /** A library item goes to the main screen's pager; true when it did (this activity is then done). */
    private fun handOver(incoming: List<Incoming>): Boolean {
        if (intent.action != Intent.ACTION_VIEW || incoming.size != 1 || runCatching { intent.getBooleanExtra(EXTRA_STANDALONE, false) }.getOrDefault(false)) return false
        val item = incoming.single()
        val id = OpenRequests.mediaStoreId(item.uri) ?: return false
        if (MediaAccess.current(this) != Access.FULL) return false
        PendingOpen.request(id, item.uri, item.mime)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
        return true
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

    companion object {
        /** Set when the main screen found the item outside its library: show it here, do not hand it back. */
        const val EXTRA_STANDALONE = "com.markfoundry.gallery.extra.STANDALONE"
    }
}
