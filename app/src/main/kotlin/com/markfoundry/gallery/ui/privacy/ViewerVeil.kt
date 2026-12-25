package com.markfoundry.gallery.ui.privacy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.PrivateFolders

/**
 * "Blur also in the viewer until tapped" (Settings > Privacy, docs/PRIVATE-BLUR.md). While [enabled], the viewer shows a
 * photo of a blurred folder as its blurred tile until the user taps it. A tap shows that one photo, for as long as this
 * viewer stays open and the app stays on screen: leaving the app covers it again ([PrivateBlur.backgrounds]). With the
 * setting off the viewer opens everything as before: the user chose that photo.
 */
class ViewerVeil(val enabled: Boolean, private val blur: PrivateBlur = PrivateBlur.global) {
    /** Photo id to the [PrivateBlur.backgrounds] it was tapped open at. */
    private val shown = mutableStateMapOf<Long, Int>()

    /** The viewer must not load or play [item] yet. Reads Compose state (the shown set, and the folders when defaulted). */
    fun covers(item: MediaItem, folders: PrivateFolders = PrivateBlur.current): Boolean =
        enabled && folders.isBlurred(item) && shown[item.id] != blur.backgrounds

    fun reveal(id: Long) {
        shown[id] = blur.backgrounds
    }
}

@Composable
fun rememberViewerVeil(enabled: Boolean): ViewerVeil = remember(enabled) { ViewerVeil(enabled) }
