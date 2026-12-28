package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ViewerSession

/**
 * The viewer after the system killed the app's process (core-29). The navigation back stack comes back with the viewer's
 * route on top, but the list it pages through lived in memory. The viewer's route remembers only the id of the item it
 * shows (its own saved state, gone with the route), and the shell reopens it on that item in the library's order, or
 * leaves for the grid without a word when the item is not in the library any more (deleted, in Trash, hidden).
 */
internal object ViewerRestore {
    /** The route's saved-state key for the id of the item on screen. */
    const val KEY = "viewer-item-id"

    sealed interface Step {
        /** Nothing to do (not on the viewer, it has its list, or the library is not there yet). */
        data object Stay : Step

        /** The viewer has nothing to show: pop it. */
        data object Leave : Step

        data class Reopen(val session: ViewerSession) : Step
    }

    /**
     * What the shell does now. [openedBefore] is true when this process has opened a viewer already: then an empty
     * session means the user closed it (or its list ran out), never a restore. [library] is null while it is loading.
     */
    fun step(onViewer: Boolean, session: ViewerSession?, openedBefore: Boolean, savedId: Long?, library: List<MediaItem>?): Step = when {
        !onViewer || session != null -> Step.Stay
        openedBefore -> Step.Leave
        library == null -> Step.Stay
        else -> reopen(savedId, library)?.let { Step.Reopen(it) } ?: Step.Leave
    }

    private fun reopen(savedId: Long?, library: List<MediaItem>): ViewerSession? {
        val index = if (savedId == null) -1 else library.indexOfFirst { it.id == savedId }
        return if (index < 0) null else ViewerSession(library, index)
    }
}
