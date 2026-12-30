package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ViewerSession
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.ui.components.GridOrder
import com.markfoundry.gallery.ui.library.TimelineKey
import com.markfoundry.gallery.ui.library.TimelineMemo

/**
 * The viewer after the system killed the app's process (core-29). The navigation back stack comes back with the viewer's
 * route on top, but the list it pages through lived in memory. The viewer's route remembers only the id of the item it
 * shows (its own saved state, gone with the route), and the shell reopens it on that item in the order of the Photos grid,
 * or leaves for the grid without a word when the item is not in the library any more (deleted, in Trash, hidden).
 * "Open in" from the standalone viewer of another app's photo asks for the same thing by id ([request]).
 * Only the first viewer shown after the kill comes back this way: the app keeps one viewer session, so once a viewer has been
 * opened or restored, a viewer of a tab's saved stack shown later leaves for the grid instead of coming back on its photo
 * (ViewerOwner).
 */
internal object ViewerRestore {
    /** The route's saved-state key for the id of the item on screen. */
    const val KEY = "viewer-item-id"

    sealed interface Step {
        /** Nothing to do yet (not on the viewer, it has its list, or the library has not said whether the item is there). */
        data object Stay : Step

        /** The viewer has nothing to show: pop it. */
        data object Leave : Step

        /** Open the viewer on the item with this id ([session] builds its list). */
        data class Open(val id: Long) : Step
    }

    /**
     * What the shell does now. [openedBefore] is true when this process has opened a viewer already: then an empty
     * session means the user closed it (or its list ran out, or a viewer opened over it took the session and was popped:
     * ViewerOwner), never a restore. [library] is null while it is loading;
     * it may be the saved copy or a first build's first rows, so the item's absence from it is not an answer: only
     * [confirmed] (the library as MediaStore says it, null until then) says the item is gone.
     */
    /**
     * After the restore's sort off the main thread: open (or leave) only when the viewer it was for ([forEntry]) is still on top
     * ([topNow]) and no viewer was opened meanwhile ([openedSince]). "Open in" pops it and opens another, and a Back, a tab or
     * View can take it off the top first; a late open would hand its photos to whichever route is drawn next (ViewerOwner).
     */
    fun stillFor(forEntry: String?, topNow: String?, openedSince: Boolean): Boolean = forEntry != null && forEntry == topNow && !openedSince

    fun step(
        onViewer: Boolean,
        session: ViewerSession?,
        openedBefore: Boolean,
        savedId: Long?,
        library: List<MediaItem>?,
        confirmed: List<MediaItem>?,
    ): Step = when {
        !onViewer || session != null -> Step.Stay
        openedBefore -> Step.Leave
        library == null -> Step.Stay
        savedId == null -> Step.Leave
        else -> find(savedId, library, confirmed)
    }

    /**
     * Where the item with [id] is: in [library] ([Step.Open]), not known yet ([Step.Stay]: the library is still being read, or
     * [confirmed] has it and [library] is about to), or not in the library at all ([Step.Leave]).
     */
    fun find(id: Long, library: List<MediaItem>, confirmed: List<MediaItem>?): Step = when {
        library.any { it.id == id } -> Step.Open(id)
        confirmed == null -> Step.Stay
        confirmed.any { it.id == id } -> Step.Stay
        else -> Step.Leave
    }

    /** How long an "Open in" request waits for the library before it is dropped: it never opens a viewer long after the press. */
    const val REQUEST_TTL_MS = 10_000L

    /**
     * True when a pending "Open in" request should be dropped: it has waited [waitedMs] for the library, or the user has gone to
     * another screen ([now]) than the one the app showed when it arrived ([askedOn], null until a screen is up).
     */
    fun stale(askedOn: String?, now: String?, waitedMs: Long): Boolean =
        waitedMs >= REQUEST_TTL_MS || (askedOn != null && now != null && now != askedOn)

    /**
     * "Open in" asks for the item with [id] of this app's own library: only with full access to it, and never for a
     * photo of a folder marked private (the viewer shows the photo it was opened on sharp, docs/PRIVATE-BLUR.md; this is
     * checked again here because the main screen can be started with the request by any app). [Step.Stay] while the library
     * is not there yet, [Step.Leave] (drop the request) when it can never be answered.
     */
    fun request(id: Long, access: Access, library: List<MediaItem>?, confirmed: List<MediaItem>?, folders: PrivateFolders): Step = when {
        access != Access.FULL -> Step.Leave
        library == null -> Step.Stay
        else -> when (val found = find(id, library, confirmed)) {
            is Step.Open -> if (library.firstOrNull { it.id == id }?.let { folders.isMarked(Albums.keyOf(it)) } == true) Step.Leave else found
            else -> found
        }
    }

    /**
     * The viewer's list for the item with [id], as the Photos grid shows it ([key]'s sort and hidden screenshots, then the
     * grid's [direction]), so a swipe goes to the neighbour the grid has beside the tile. An item the grid does not list (a
     * screenshot it hides, opened from an album) gets the whole library in the same sort and direction. Null when the
     * library does not have it. Sorts a large library: call it off the main thread.
     */
    fun session(id: Long, library: List<MediaItem>, key: TimelineKey, direction: GridDirection, restored: Boolean = false): ViewerSession? {
        val grid = TimelineMemo.get(library, key)
        val inGrid = grid.indexOfFirst { it.id == id }
        val shown = if (inGrid >= 0) grid else TimelineMemo.build(library, key.copy(hideScreenshots = false))
        val at = if (inGrid >= 0) inGrid else shown.indexOfFirst { it.id == id }
        if (at < 0) return null
        val (list, index) = GridOrder.forViewer(shown, at, direction)
        return ViewerSession(list, index, restored)
    }

    /**
     * The photo the viewer's veil treats as "opened by the user" and shows sharp even in a blurred folder (docs/PRIVATE-BLUR.md):
     * [startId], the item the viewer starts on. After a [restored] viewer there is none: the item it comes back on is wherever
     * the user had swiped to, not one they tapped open, and the app was gone from the screen in between, so a page of a
     * blurred folder is covered again until it is tapped (and the Vault's lock agrees).
     */
    fun opened(restored: Boolean, startId: Long?): Long? = if (restored) null else startId
}
