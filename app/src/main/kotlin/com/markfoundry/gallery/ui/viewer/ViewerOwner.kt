package com.markfoundry.gallery.ui.viewer

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.ViewerSession

/**
 * One viewer route's hold on the app's one viewer session. A photo opened from the Map or a person page replaces that session
 * while the first viewer waits under the page, so each route shows only the session it was opened with ([ViewerPop]).
 * Scoped to the route's back stack entry: [onCleared] runs when the route is really popped (the arrow, a drag down, a system
 * Back, a pop to the tab's root) and ends the session if it is still the route's. A rotation or a recreated activity keeps
 * the entry's view models, so it ends nothing (the entry's ON_DESTROY would, and the viewer coming back would find no session).
 * A route takes only the session opened for it (LibraryViewModel.pendingOpening): one drawn first later, such as a viewer of a
 * tab's saved stack after the process was killed, finds nothing waiting and holds nothing; it draws the grid's loading look
 * until the shell pops it. A viewer whose session has gone, or was never its own, leaves for the grid (ViewerRestore.step).
 */
internal class ViewerOwner(private val take: (Long) -> Boolean, private val end: (Long) -> Unit) : ViewModel() {
    /** The opening of this route's session, once it has been drawn with one. */
    var held: Long? = null
        private set

    /** After a composition: the route holds the session opened for it (or restored for it) the first time it is drawn with it. */
    fun claim(now: ViewerSession?) {
        if (held == null) held = now?.opening?.takeIf(take)
    }

    override fun onCleared() {
        held?.let(end)
    }
}

/** The owner of the viewer route [entry]: the route and the shell's restore effect get the same one. */
@Composable
internal fun viewerOwner(entry: NavBackStackEntry, vm: LibraryViewModel): ViewerOwner = viewModel(entry) { ViewerOwner(vm::takeOpening, vm::endViewer) }

internal object ViewerPop {
    /**
     * What a route that holds [held] draws of [now]: its own session, never another viewer's (null: it has gone, the route
     * leaves). Until it holds one, only the session opened for it, the [pending] opening.
     */
    fun shows(held: Long?, now: ViewerSession?, pending: Long?): ViewerSession? = now?.takeIf { it.opening == (held ?: pending) }
}
