package com.markfoundry.gallery.ui.viewer

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ViewerSession
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review r19 P2-1: a photo opened from the Map or a person page replaces the app's one viewer session while the first viewer
 * waits under that page. Each viewer route shows only the session it opened with, and ends it when the route is really
 * popped, by any way out, so the viewer under it leaves for the grid instead of showing another list.
 */
class ViewerOwnerTest {
    private val library = (1L..6L).map { testItem(it) }
    private val grid = library // photo A's list: the grid
    private val cluster = library.take(2) // photo B's list: the ringed dot's photos

    /** The shell's side: one session for the app, numbered per opening as LibraryViewModel numbers it. */
    private class Shell {
        var live: ViewerSession? = null
        private var openings = 0L

        fun open(items: List<MediaItem>, index: Int) {
            live = ViewerSession(items, index, opening = ++openings)
        }

        fun end(opening: Long) {
            live = live?.afterPop(opening)
        }
    }

    /** A viewer route: its owner lives in the entry's store, which the navigation host clears on a pop and keeps on a rotation. */
    private class ViewerRoute(shell: Shell) {
        val store = ViewModelStore()
        val owner = ViewModelProvider.create(store, viewModelFactory { initializer { ViewerOwner(shell::end) } })[ViewerOwner::class]

        /** One composition of the route, as the shell's VIEWER block draws it. */
        fun draw(live: ViewerSession?): ViewerSession? = ViewerPop.shows(owner.held, live).also { owner.claim(live) }

        fun pop() = store.clear()
    }

    /** What the shell's restore effect does for [route] on top: it reads the route's own session, as AppRoot does. */
    private fun shellStep(route: ViewerRoute, live: ViewerSession?) =
        ViewerRestore.step(onViewer = true, session = ViewerPop.shows(route.owner.held, live), openedBefore = true, savedId = grid[2].id, library = library, confirmed = library)

    @Test
    fun aRouteHoldsTheSessionItOpenedWithAndNeverALaterOne() {
        val a = ViewerSession(grid, 2, opening = 1)
        val b = ViewerSession(cluster, 0, opening = 2)
        assertEquals(1L, ViewerPop.held(null, a))
        // While the next viewer slides in, the one leaving is drawn with that viewer's session: it must not take it.
        assertEquals(1L, ViewerPop.held(1, b))
        assertNull("a restored route holds nothing until its session comes", ViewerPop.held(null, null))
    }

    @Test
    fun aRouteShowsOnlyItsOwnSessionAlsoAfterItsListChanged() {
        val a = ViewerSession(grid, 2, opening = 1)
        assertSame(a, ViewerPop.shows(1, a))
        assertSame("a first composition shows the session it opened with", a, ViewerPop.shows(null, a))
        val trashed = a.replaced(grid.drop(1), 2) // a photo trashed, Undo, a converted copy: the same viewer
        assertSame(trashed, ViewerPop.shows(1, trashed))
        assertNull("never another viewer's photos", ViewerPop.shows(1, ViewerSession(cluster, 0, opening = 2)))
        assertNull(ViewerPop.shows(1, null))
    }

    @Test
    fun aPopEndsOnlyThatRoutesSession() {
        val a = ViewerSession(grid, 2, opening = 1)
        assertNull(a.afterPop(1))
        assertNull("its list changed, it is still that route's", a.replaced(grid.take(3), 1).afterPop(1))
        // "Open in" closes the old viewer and opens a new one before the old route's owner is cleared; so does a tap on a
        // tile while the closed viewer still fades out.
        val newer = ViewerSession(grid, 4, opening = 2)
        assertSame(newer, newer.afterPop(1))
    }

    @Test
    fun theOwnerEndsTheSessionWhenItsEntryIsClearedNotOnARotation() {
        val shell = Shell()
        shell.open(grid, 2)
        val a = ViewerRoute(shell)
        assertSame(shell.live, a.draw(shell.live))
        // A rotation recreates the activity and draws the route again; its store is kept, so the owner and the session stay.
        val before = shell.live
        assertSame(before, a.draw(shell.live))
        assertSame(before, shell.live)
        a.pop()
        assertNull("popped: the session ends", shell.live)
    }

    @Test
    fun aRouteThatNeverShowedASessionEndsNothing() {
        val shell = Shell()
        // A route restored after the process was killed, whose item has gone: it leaves without ever having a session.
        val gone = ViewerRoute(shell)
        assertNull(gone.draw(null))
        shell.open(grid, 0)
        val next = shell.live
        ViewerRoute(shell).draw(next)
        gone.pop()
        assertSame(next, shell.live)
    }

    @Test
    fun aSystemBackThroughAPhotoOpenedFromTheMapLeavesTheFirstViewerForTheGrid() {
        val shell = Shell()
        shell.open(grid, 2) // photo A
        val a = ViewerRoute(shell)
        assertEquals(grid, a.draw(shell.live)?.items)
        // Details > location row > the Map (A's route waits under it) > the ringed dot > photo B.
        shell.open(cluster, 1)
        val b = ViewerRoute(shell)
        assertEquals(cluster, b.draw(shell.live)?.items)
        assertNull("A's route, drawn while B slides in, keeps away from B's list", a.draw(shell.live))
        // A quick second Back: A's route is drawn before B's owner is cleared (the pop's transition still runs).
        assertNull("never B's photos in A's viewer", a.draw(shell.live))
        assertEquals("and it leaves at once", ViewerRestore.Step.Leave, shellStep(a, shell.live))
        // System Back: the navigation host pops B's entry, so its owner is cleared.
        b.pop()
        assertNull(shell.live)
        // Back from the Map: A's route has no session, so the shell leaves it for the grid at once.
        assertNull(a.draw(shell.live))
        assertEquals(ViewerRestore.Step.Leave, shellStep(a, shell.live))
    }

    @Test
    fun aViewerWhoseSessionAnotherLiveViewerTookLeavesAtOnce() {
        // Photos: A > Map; the rail's Library keeps that stack, A's route and owner with it. An album > C > Map; the rail's
        // Photos brings A's stack back while C's route, kept in the Library stack, still holds the session. Back from the Map.
        val shell = Shell()
        shell.open(grid, 2)
        val a = ViewerRoute(shell)
        a.draw(shell.live)
        shell.open(cluster, 0)
        val c = ViewerRoute(shell)
        c.draw(shell.live)
        assertNull("not C's photos", a.draw(shell.live))
        assertEquals("not the loading look until Back either", ViewerRestore.Step.Leave, shellStep(a, shell.live))
        a.pop()
        assertEquals("C's viewer keeps its own when its stack comes back", ViewerRestore.Step.Stay, shellStep(c, shell.live))
    }

    @Test
    fun backFromTheMapWithNoPhotoOpenedThereStillReturnsToThePhoto() {
        val shell = Shell()
        shell.open(grid, 2)
        val a = ViewerRoute(shell)
        a.draw(shell.live)
        // The Map opened and closed over A: no viewer route was popped.
        assertEquals(grid, a.draw(shell.live)?.items)
        assertEquals(ViewerRestore.Step.Stay, shellStep(a, shell.live))
    }

    @Test
    fun theShellWiresTheOwnerIntoTheViewerRouteAndTheViewerDrawsOnlyWhatItIsGiven() {
        val root = SourceScan.code(SourceScan.files().first { it.first == "ui/AppRoot.kt" }.second)
        val at = root.indexOf("screen(Route.VIEWER)")
        assertTrue("the route is there", at >= 0)
        val open = root.indexOf('{', at)
        val route = root.substring(open, SourceScan.close(root, open) + 1)
        assertTrue("the route's owner: $route", route.contains("val owner = viewerOwner(entry, vm)"))
        assertTrue("claimed after the composition", route.contains("SideEffect { owner.claim(live) }"))
        assertTrue("the viewer gets the route's own session", route.contains("session = ViewerPop.shows(owner.held, live)"))
        val owner = SourceScan.code(SourceScan.files().first { it.first == "ui/viewer/ViewerOwner.kt" }.second)
        assertTrue("scoped to the route's entry", owner.contains("viewModel(entry) { ViewerOwner(vm::endViewer) }"))
        // The shell's restore effect decides Stay or Leave from the top viewer's own session, not the app's.
        assertTrue(root.contains("val top = backStack?.takeIf { route == Route.VIEWER && it.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED) }?.let { viewerOwner(it, vm) }"))
        assertTrue(root.contains("ViewerRestore.step(route == Route.VIEWER, ViewerPop.shows(top?.held, session),"))
        assertTrue("it runs again when one viewer replaces another on top", root.contains("LaunchedEffect(session, backStack?.id, route, items, confirmed)"))
        val viewer = SourceScan.code(SourceScan.files().first { it.first == "ui/viewer/ViewerScreen.kt" }.second)
        assertFalse("the viewer does not read the app's session for what it draws", viewer.contains("vm.viewer.collectAsState"))
        val library = SourceScan.code(SourceScan.files().first { it.first == "data/LibraryViewModel.kt" }.second)
        assertTrue("every opening gets a number of its own", library.contains("opening = ++openings"))
        assertTrue("a pop ends only that route's session", library.contains("_viewer.update { it?.afterPop(opening) }"))
    }
}
