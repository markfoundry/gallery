package com.markfoundry.gallery.ui.privacy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.PrivateFolders

/**
 * Which pages of the viewer are covered (docs/PRIVATE-BLUR.md). A page of a blurred folder is covered until the user
 * taps it, whatever "Blur also in the viewer until tapped" says, with one exception: the photo the viewer was opened on
 * ([openedId], the one the user tapped in a grid) is shown as it always was, because opening it was the deliberate act.
 * With [enabled] (the setting on) that photo is covered too. A page reached by swiping is never opened by the user, so
 * a friend who swipes on sees it blurred.
 *
 * A tap shows that one page for as long as this viewer stays open and the app stays on screen: leaving the app covers it
 * again ([PrivateBlur.backgrounds]). A page reached by swiping asks the same lock as "Show blurred folders"
 * ([needsGate]); the photo opened by tap, covered by the setting, takes a plain tap.
 */
class ViewerVeil(val enabled: Boolean, private val openedId: Long? = null, private val blur: PrivateBlur = PrivateBlur.global) {
    /** Photo id to the [PrivateBlur.backgrounds] it was tapped open at. */
    private val shown = mutableStateMapOf<Long, Int>()

    /** The viewer must not load or play [item] yet. Reads Compose state (the shown set, and the folders when defaulted). */
    fun covers(item: MediaItem, folders: PrivateFolders = PrivateBlur.current): Boolean =
        folders.isBlurred(item) && (enabled || item.id != openedId) && shown[item.id] != blur.backgrounds

    /** Showing [item] asks the Vault's lock first: it was reached by swiping, not opened by the user. */
    fun needsGate(item: MediaItem): Boolean = item.id != openedId

    fun reveal(id: Long) {
        shown[id] = blur.backgrounds
    }
}

/** [openedId]: the photo the viewer was opened on, pinned once when it opened (the session's own index moves when a photo is trashed or restored). */
@Composable
fun rememberViewerVeil(enabled: Boolean, openedId: Long?): ViewerVeil = remember(enabled, openedId) { ViewerVeil(enabled, openedId) }
