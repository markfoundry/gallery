package com.markfoundry.gallery.ui.cloudlib

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import com.markfoundry.gallery.ui.privacy.PrivateBlur

/**
 * Which pages of the Cloud viewer are covered: the page-cover rule of docs/PRIVATE-BLUR.md (`ViewerVeil`) over the bucket's object ids. The page of
 * a private entry (the backup's own flag, or its folder marked private on this phone now: [ViewerFacts.isPrivate]) is covered until it is tapped,
 * with one exception: the item the viewer was opened on by a tap ([openedId]) is shown, because opening it was the deliberate act, unless "Blur
 * also in the viewer until tapped" ([enabled]) is on. A covered page opens nothing, plays nothing and shows no Info.
 *
 * A page reached by swiping asks the Vault's lock before it shows ([needsGate]); the opened item, covered by the setting, takes a plain tap. A page
 * shown by a tap is covered again once the app has left the screen ([PrivateBlur.backgrounds]).
 *
 * Not `ViewerVeil` itself: that one asks whether a library item's folder is blurred on this phone, which cannot see the backed-up flag of an entry
 * whose folder is not here. "Show blurred folders" does not lift it either, as it does not lift the blur of the Cloud library's own tiles.
 */
@Stable
class CloudVeil(val enabled: Boolean, private val openedId: String?, private val blur: PrivateBlur = PrivateBlur.global) {
    /** Object id to the [PrivateBlur.backgrounds] it was shown at. */
    private val shown = mutableStateMapOf<String, Int>()

    /** The viewer must not open, play or describe the page of [id] yet. Reads Compose state (the shown set, the count of leaves). */
    fun covers(id: String, isPrivate: Boolean): Boolean = isPrivate && (enabled || id != openedId) && shown[id] != blur.backgrounds

    /** Showing [id] asks the Vault's lock first: it was reached by swiping, not opened by the user. */
    fun needsGate(id: String): Boolean = id != openedId

    fun reveal(id: String) {
        shown[id] = blur.backgrounds
    }

    companion object {
        /**
         * The item the user opened by a tap: the one the viewer started on, pinned when it opened. A viewer that came back after the process
         * ended ([restored]) has none: it comes back on the page the user had swiped to, and the app was gone from the screen in between.
         */
        fun opened(restored: Boolean, pinnedId: String?): String? = if (restored) null else pinnedId
    }
}

/** [openedId]: the item the viewer was opened on, pinned once when it opened ([CloudVeil.opened]). */
@Composable
fun rememberCloudVeil(enabled: Boolean, openedId: String?): CloudVeil = remember(enabled, openedId) { CloudVeil(enabled, openedId) }
