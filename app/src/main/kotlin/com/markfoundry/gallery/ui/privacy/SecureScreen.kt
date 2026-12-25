package com.markfoundry.gallery.ui.privacy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.vault.android.VaultSecureWindow

/**
 * When the app's window must show nothing in Recent apps (docs/PRIVATE-BLUR.md). Leaving the app blurs everything
 * again, but the Recents card is taken before the screen draws once more, so what is on screen when the user leaves
 * must already be safe: the blurred folders shown for this session, or a photo of a blurred folder open in the viewer.
 * It is the Vault's reference-counted secure window: it also blocks screenshots while it is held.
 */
object SecureScreen {
    /** The whole app: the user asked for it ("Hide app preview"), or blurred folders are shown for now. */
    fun holdsApp(hidePreview: Boolean, folders: PrivateFolders): Boolean = hidePreview || folders.revealed

    /** A viewer page showing [item] sharp although its folder is blurred ([covered]: the veil still hides it). */
    fun holdsViewerPage(folders: PrivateFolders, item: MediaItem?, covered: Boolean): Boolean =
        item != null && !covered && folders.isMarked(Albums.keyOf(item))

    /**
     * The viewer shows more than one page while the user swipes: the window is held while any page on screen is a sharp
     * photo of a marked folder, so a half-visible one is never in a screenshot or the Recents card.
     */
    fun holdsViewerPages(folders: PrivateFolders, onScreen: List<MediaItem>, covered: (MediaItem) -> Boolean): Boolean =
        onScreen.any { holdsViewerPage(folders, it, covered(it)) }
}

/** The app window's hold: [hidePreview] is the Settings > Privacy switch. */
@Composable
fun SecureAppWindow(hidePreview: Boolean) {
    if (SecureScreen.holdsApp(hidePreview, PrivateBlur.current)) VaultSecureWindow()
}

/** The viewer page's hold: [item] is the page the viewer is on, [covered] whether the veil hides it. */
@Composable
fun SecureViewerPage(item: MediaItem?, covered: Boolean) {
    if (SecureScreen.holdsViewerPage(PrivateBlur.current, item, covered)) VaultSecureWindow()
}

/**
 * The viewer's hold: [onScreen] lists the pages showing now (read inside, so a swipe does not recompose the caller),
 * [covered] says which of them the veil hides.
 */
@Composable
fun SecureViewerPages(onScreen: () -> List<MediaItem>, covered: (MediaItem) -> Boolean) {
    val pages = rememberUpdatedState(onScreen)
    val hidden = rememberUpdatedState(covered)
    // derivedStateOf follows the folders, the pager and the veil, and tells the caller only when the answer changes.
    val hold by remember { derivedStateOf { holdsNow(pages.value, hidden.value) } }
    if (hold) VaultSecureWindow()
}

private fun holdsNow(onScreen: () -> List<MediaItem>, covered: (MediaItem) -> Boolean): Boolean =
    SecureScreen.holdsViewerPages(PrivateBlur.current, onScreen(), covered)
