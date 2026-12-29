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
 * A viewer whose session has gone leaves for the grid (ViewerRestore.step).
 */
internal class ViewerOwner(private val end: (Long) -> Unit) : ViewModel() {
    /** The opening of this route's session, once it has been drawn with one. */
    var held: Long? = null
        private set

    /** After a composition: the first session the route is drawn with is its own (the one it opened with, or a restored one). */
    fun claim(now: ViewerSession?) {
        held = ViewerPop.held(held, now)
    }

    override fun onCleared() {
        held?.let(end)
    }
}

/** The owner of the viewer route [entry]: the route and the shell's restore effect get the same one. */
@Composable
internal fun viewerOwner(entry: NavBackStackEntry, vm: LibraryViewModel): ViewerOwner = viewModel(entry) { ViewerOwner(vm::endViewer) }

internal object ViewerPop {
    /** What a route holds after it is drawn with [now]: what it held, else the opening of its first session. */
    fun held(held: Long?, now: ViewerSession?): Long? = held ?: now?.opening

    /** What a route that holds [held] draws of [now]: its own session, never another viewer's (null: it has gone, the route leaves). */
    fun shows(held: Long?, now: ViewerSession?): ViewerSession? = now?.takeIf { it.opening == held(held, it) }
}
