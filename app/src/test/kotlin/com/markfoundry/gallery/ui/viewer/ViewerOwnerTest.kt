package com.markfoundry.gallery.ui.viewer

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.data.ViewerSession
import com.markfoundry.gallery.data.ViewerSessions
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
 * popped, by any way out, so the viewer under it leaves for the grid instead of showing another list. The sessions are the
 * app's own ([ViewerSessions], as LibraryViewModel keeps them).
 */
class ViewerOwnerTest {
    private val library = (1L..6L).map { testItem(it) }
    private val grid = library // photo A's list: the grid
    private val cluster = library.take(2) // photo B's list: the ringed dot's photos

    /** A viewer route: its owner lives in the entry's store, which the navigation host clears on a pop and keeps on a rotation. */
    private class ViewerRoute(private val sessions: ViewerSessions, val store: ViewModelStore = ViewModelStore(), end: (Long) -> Unit = sessions::end) {
        val owner = ViewModelProvider.create(store, viewModelFactory { initializer { ViewerOwner(sessions::take, end) } })[ViewerOwner::class]

        /** One composition of the route, as the shell's VIEWER block draws it. */
        fun draw(live: ViewerSession? = sessions.session.value): ViewerSession? = ViewerPop.shows(owner.held, live, sessions.pending).also { owner.claim(live) }

        fun pop() = store.clear()
    }

    /** What the shell's restore effect does for [route] on top: it reads the route's own session, as AppRoot does. */
    private fun shellStep(route: ViewerRoute, sessions: ViewerSessions) = ViewerRestore.step(
        onViewer = true, session = ViewerPop.shows(route.owner.held, sessions.session.value, sessions.pending), openedBefore = sessions.opened,
        savedId = grid[2].id, library = library, confirmed = library,
    )

    @Test
    fun aRouteHoldsTheSessionItOpenedWithAndNeverALaterOne() {
        val sessions = ViewerSessions()
        sessions.open(grid, 2)
        val a = ViewerRoute(sessions)
        a.draw()
        assertEquals(1L, a.owner.held)
        // While the next viewer slides in, the one leaving is drawn with that viewer's session: it must not take it.
        sessions.open(cluster, 0)
        a.draw()
        assertEquals(1L, a.owner.held)
        val restored = ViewerRoute(ViewerSessions())
        restored.draw()
        assertNull("a restored route holds nothing until its session comes", restored.owner.held)
    }

    @Test
    fun aRouteShowsOnlyItsOwnSessionAlsoAfterItsListChanged() {
        val a = ViewerSession(grid, 2, opening = 1)
        assertSame(a, ViewerPop.shows(1, a, null))
        assertSame("a first composition shows the session opened for it", a, ViewerPop.shows(null, a, 1))
        assertNull("and no other", ViewerPop.shows(null, a, null))
        assertNull(ViewerPop.shows(null, a, 2))
        val trashed = a.replaced(grid.drop(1), 2) // a photo trashed, Undo, a converted copy: the same viewer
        assertSame(trashed, ViewerPop.shows(1, trashed, null))
        assertNull("never another viewer's photos", ViewerPop.shows(1, ViewerSession(cluster, 0, opening = 2), 2))
        assertNull(ViewerPop.shows(1, null, null))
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
    fun everyOpeningGetsANumberOfItsOwnAndAChangedListKeepsIt() {
        val sessions = ViewerSessions()
        assertFalse(sessions.opened)
        sessions.open(grid, 2)
        sessions.open(cluster, 1)
        val b = sessions.session.value!!
        assertEquals(2L, b.opening)
        assertTrue(sessions.opened)
        // Undo, a converted copy, a load that found a photo gone: the same viewer's session.
        sessions.replace(grid, 3)
        assertEquals(2L, sessions.session.value?.opening)
        sessions.keepOnly { it.id != grid[0].id }
        assertEquals(grid.drop(1), sessions.session.value?.items)
        assertEquals(2L, sessions.session.value?.opening)
        sessions.end(1)
        assertEquals("a pop of an older route leaves it", 2L, sessions.session.value?.opening)
        sessions.end(2)
        assertNull(sessions.session.value)
        // With no session left, a list for the viewer goes to the one opened last, the one that asks.
        sessions.replace(cluster, 0)
        assertEquals(2L, sessions.session.value?.opening)
        sessions.keepOnly { false }
        assertNull("nothing left: no session", sessions.session.value)
    }

    @Test
    fun aListForARestoredViewerWithNoSessionLeftStaysARestoredOne() {
        // docs/PRIVATE-BLUR.md: a page of a blurred folder a viewer came back on never turns into one shown sharp.
        val sessions = ViewerSessions()
        sessions.open(grid, 2, restored = true)
        sessions.end(1)
        sessions.replace(cluster, 0)
        assertEquals(true, sessions.session.value?.restored)
        assertEquals(1L, sessions.session.value?.opening)
        sessions.open(grid, 0)
        sessions.close()
        sessions.replace(cluster, 0)
        assertEquals("one the user opened stays one", false, sessions.session.value?.restored)
    }

    @Test
    fun theOwnerEndsTheSessionWhenItsEntryIsClearedNotOnARecreation() {
        val sessions = ViewerSessions()
        sessions.open(grid, 2)
        val a = ViewerRoute(sessions)
        val before = sessions.session.value
        assertSame(before, a.draw())
        // A recreated activity (a font size change) draws the route again in a new composition: the entry's store is kept, so
        // the route gets the same owner, still holding its opening, and the session stays.
        val again = ViewerRoute(sessions, a.store)
        assertSame(a.owner, again.owner)
        assertSame(before, again.draw())
        assertSame(before, sessions.session.value)
        a.pop()
        assertNull("popped: the session ends", sessions.session.value)
    }

    @Test
    fun aRouteThatNeverShowedASessionEndsNothing() {
        val sessions = ViewerSessions()
        val ended = ArrayList<Long>()
        // A route restored after the process was killed, whose item has gone: it leaves without ever having a session.
        val gone = ViewerRoute(sessions, end = { ended += it; sessions.end(it) })
        assertNull(gone.draw())
        sessions.open(grid, 0)
        val next = sessions.session.value
        ViewerRoute(sessions).draw()
        gone.pop()
        assertEquals("it ends nothing at all", emptyList<Long>(), ended)
        assertSame(next, sessions.session.value)
    }

    @Test
    fun aSystemBackThroughAPhotoOpenedFromTheMapLeavesTheFirstViewerForTheGrid() {
        val sessions = ViewerSessions()
        sessions.open(grid, 2) // photo A
        val a = ViewerRoute(sessions)
        assertEquals(grid, a.draw()?.items)
        // Details > location row > the Map (A's route waits under it) > the ringed dot > photo B.
        sessions.open(cluster, 1)
        val b = ViewerRoute(sessions)
        assertEquals(cluster, b.draw()?.items)
        assertNull("A's route, drawn while B slides in, keeps away from B's list", a.draw())
        // A quick second Back: A's route is drawn before B's owner is cleared (the pop's transition still runs).
        assertNull("never B's photos in A's viewer", a.draw())
        assertEquals("and it leaves at once", ViewerRestore.Step.Leave, shellStep(a, sessions))
        // System Back: the navigation host pops B's entry, so its owner is cleared.
        b.pop()
        assertNull(sessions.session.value)
        // Back from the Map: A's route has no session, so the shell leaves it for the grid at once.
        assertNull(a.draw())
        assertEquals(ViewerRestore.Step.Leave, shellStep(a, sessions))
    }

    @Test
    fun aViewerWhoseSessionAnotherLiveViewerTookLeavesAtOnce() {
        // Photos: A > Map; the rail's Library keeps that stack, A's route and owner with it. An album > C > Map; the rail's
        // Photos brings A's stack back while C's route, kept in the Library stack, still holds the session. Back from the Map.
        val sessions = ViewerSessions()
        sessions.open(grid, 2)
        val a = ViewerRoute(sessions)
        a.draw()
        sessions.open(cluster, 0)
        val c = ViewerRoute(sessions)
        c.draw()
        assertNull("not C's photos", a.draw())
        assertEquals("not the loading look until Back either", ViewerRestore.Step.Leave, shellStep(a, sessions))
        a.pop()
        assertEquals("C's viewer keeps its own when its stack comes back", ViewerRestore.Step.Stay, shellStep(c, sessions))
    }

    @Test
    fun backFromTheMapWithNoPhotoOpenedThereStillReturnsToThePhoto() {
        val sessions = ViewerSessions()
        sessions.open(grid, 2)
        val a = ViewerRoute(sessions)
        a.draw()
        // The Map opened and closed over A: no viewer route was popped.
        assertEquals(grid, a.draw()?.items)
        assertEquals(ViewerRestore.Step.Stay, shellStep(a, sessions))
    }

    @Test
    fun aViewerDrawnFirstAfterTheProcessWasKilledNeverTakesAnotherViewersSession() {
        // Review viewer-pop P2-1, on the rail: Photos A > Map; Library > Recently added > C > Map2; the process is killed. Owners
        // live in memory, so every viewer entry comes back with a new one, those of the saved tab stacks too.
        val sessions = ViewerSessions()
        val c = ViewerRoute(sessions)
        assertNull(c.draw())
        // Back from Map2: the shell restores C, and C takes the session opened for it.
        assertEquals(ViewerRestore.Step.Open(grid[2].id), ViewerRestore.step(true, ViewerPop.shows(c.owner.held, null, sessions.pending), sessions.opened, grid[2].id, library, library))
        sessions.open(cluster, 0, restored = true)
        assertEquals(cluster, c.draw()?.items)
        // C > Details > Map2 again; the rail's Photos brings A's stack back with C's session live. Back from the Map draws A
        // for the first time.
        val a = ViewerRoute(sessions)
        assertNull("never C's photos in A", a.draw())
        assertNull("nor later", a.draw())
        assertEquals("A leaves for the grid at once", ViewerRestore.Step.Leave, shellStep(a, sessions))
        a.pop()
        assertEquals("C's viewer keeps its own when its stack comes back", cluster, c.draw()?.items)
        assertEquals(ViewerRestore.Step.Stay, shellStep(c, sessions))
    }

    @Test
    fun aQuickDoubleBackAfterTheProcessWasKilledNeverShowsTheRestoredPhotoInTheViewerUnderIt() {
        // A > Map > B; the process is killed with B on top, and B comes back on its own photo. Back, Back quickly: A is drawn for
        // the first time while B's pop still runs, so B's owner is not cleared yet.
        val sessions = ViewerSessions()
        val b = ViewerRoute(sessions)
        sessions.open(cluster, 1, restored = true)
        assertEquals(cluster, b.draw()?.items)
        val a = ViewerRoute(sessions)
        assertNull("not B's photo, not for a frame", a.draw())
        assertEquals(ViewerRestore.Step.Leave, shellStep(a, sessions))
        b.pop()
        assertNull(sessions.session.value)
        assertNull(a.draw())
        assertEquals(ViewerRestore.Step.Leave, shellStep(a, sessions))
    }

    @Test
    fun aViewerRestoredAfterTheProcessWasKilledTakesTheSessionOpenedForIt() {
        val sessions = ViewerSessions()
        val a = ViewerRoute(sessions)
        assertNull(a.draw())
        assertEquals(ViewerRestore.Step.Open(grid[2].id), shellStep(a, sessions))
        sessions.open(grid, 2, restored = true)
        // The shell's effect may run before the route is drawn with the session: it waits for it, it does not pop the route.
        assertEquals(ViewerRestore.Step.Stay, shellStep(a, sessions))
        val restored = sessions.session.value
        assertSame(restored, a.draw())
        assertSame(restored, a.draw())
        assertEquals(ViewerRestore.Step.Stay, shellStep(a, sessions))
    }

    @Test
    fun aViewerStillDrawnLeavesTheNextOpeningToTheViewerOpenedForIt() {
        // "Open in" opens a viewer while the old one fades out, and the editor's View opens one over A: the old route, drawn
        // again before the new one, must not take the opening that waits for the new viewer.
        val sessions = ViewerSessions()
        sessions.open(grid, 2)
        val a = ViewerRoute(sessions)
        a.draw()
        sessions.open(listOf(grid[5]), 0)
        assertNull(a.draw())
        val copy = ViewerRoute(sessions)
        assertEquals(listOf(grid[5]), copy.draw()?.items)
        assertEquals(ViewerRestore.Step.Stay, shellStep(copy, sessions))
        copy.pop()
        assertEquals("Back from it: A leaves for the grid", ViewerRestore.Step.Leave, shellStep(a, sessions))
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
        assertTrue("the viewer gets the route's own session", route.contains("session = ViewerPop.shows(owner.held, live, vm.pendingOpening)"))
        val owner = SourceScan.code(SourceScan.files().first { it.first == "ui/viewer/ViewerOwner.kt" }.second)
        assertTrue("scoped to the route's entry", owner.contains("viewModel(entry) { ViewerOwner(vm::takeOpening, vm::endViewer) }"))
        // The shell's restore effect decides Stay or Leave from the top viewer's own session, not the app's.
        assertTrue(root.contains("val top = backStack?.takeIf { route == Route.VIEWER && it.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED) }?.let { viewerOwner(it, vm) }"))
        assertTrue(root.contains("ViewerRestore.step(route == Route.VIEWER, ViewerPop.shows(top?.held, session, vm.pendingOpening),"))
        assertTrue("it runs again when one viewer replaces another on top", root.contains("LaunchedEffect(session, backStack?.id, route, items, confirmed)"))
        val viewer = SourceScan.code(SourceScan.files().first { it.first == "ui/viewer/ViewerScreen.kt" }.second)
        assertFalse("the viewer does not read the app's session for what it draws", viewer.contains("vm.viewer.collectAsState"))
        // A viewer covered by the Map or a person page is not left: nothing but the user's ways out ends its session. A close on
        // the route's disposal would end A's session whenever the Map covers it, and on every recreation.
        assertFalse("no end on the route's disposal: $route", route.contains("DisposableEffect") || route.contains("onDispose"))
        assertEquals("the arrow and drag-down, Show in folder", 2, Regex("""\bvm\.closeViewer\(\)""").findAll(route).count())
        val ends = SourceScan.files().filter { it.first != "data/LibraryViewModel.kt" }
            .associate { (path, file) -> path to Regex("""\b(closeViewer|endViewer)\b""").findAll(SourceScan.code(file)).map { it.value }.toList() }
            .filterValues { it.isNotEmpty() }
        assertEquals("the route's two, Open in's, and the owner's pop", mapOf("ui/AppRoot.kt" to List(3) { "closeViewer" }, "ui/viewer/ViewerOwner.kt" to listOf("endViewer")), ends)
        // PLAN.md, Editor: View on a saved copy opens a viewer of its own, so Back from it leaves the edited photo's for the grid.
        val editorAt = root.indexOf("screen(Route.EDITOR")
        val editor = root.substring(editorAt, SourceScan.close(root, root.indexOf('{', SourceScan.close(root, editorAt + "screen".length))))
        assertTrue(editor, editor.contains("vm.items.value?.firstOrNull { it.id == copy.id }?.let { open(listOf(it), 0) }"))
        assertFalse(editor.contains("replaceViewer"))
        // LibraryViewModel's viewer calls are ViewerSessions', tested above.
        val vm = SourceScan.code(SourceScan.files().first { it.first == "data/LibraryViewModel.kt" }.second)
        for (call in listOf("val viewer: StateFlow<ViewerSession?> = sessions.session", "= sessions.open(items, index, restored)", "= sessions.replace(items, index)", "= sessions.close()", "= sessions.end(opening)", "get() = sessions.opened", "get() = sessions.pending", "= sessions.take(opening)", "sessions.keepOnly { it.id in ids || it.expiresSec > 0 }")) {
            assertTrue(call, vm.contains(call))
        }
    }
}
