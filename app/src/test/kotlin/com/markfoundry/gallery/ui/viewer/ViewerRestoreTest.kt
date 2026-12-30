package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ViewerSession
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.privacy.ViewerVeil
import com.markfoundry.gallery.ui.library.TimelineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** core-29: a viewer route that comes back after the process was killed reopens on its item, in the grid's order, or leaves quietly. */
class ViewerRestoreTest {
    private val library = (1L..5L).map { testItem(it) } // newest first, as the library is
    private val live = ViewerSession(library, 2)
    private val photos = TimelineKey(hideScreenshots = false, sortKey = SortKey.TAKEN, descending = true)

    private fun step(savedId: Long?, library: List<MediaItem>?, confirmed: List<MediaItem>?, openedBefore: Boolean = false) =
        ViewerRestore.step(onViewer = true, session = null, openedBefore = openedBefore, savedId = savedId, library = library, confirmed = confirmed)

    private fun ids(s: ViewerSession) = s.items.map { it.id }

    @Test
    fun aRestoreActsOnlyForTheViewerStillOnTopWithNoViewerOpenedMeanwhile() {
        // Review viewer-restore P2-1: the restore sorts the library off the main thread; the screen may have moved on by then.
        assertTrue(ViewerRestore.stillFor("v", "v", openedSince = false))
        assertFalse("Open in popped it and pushed another viewer", ViewerRestore.stillFor("v", "v2", openedSince = true))
        assertFalse("a Back or a tab took it off the top", ViewerRestore.stillFor("v", "map", openedSince = false))
        assertFalse("a viewer was opened meanwhile", ViewerRestore.stillFor("v", "v", openedSince = true))
        assertFalse("no entry to act for", ViewerRestore.stillFor(null, null, openedSince = false))
    }

    @Test
    fun aKilledProcessReopensOnTheSavedItem() {
        assertEquals(ViewerRestore.Step.Open(4), step(4, library, library))
        val s = ViewerRestore.session(4, library, photos, GridDirection.TOP_DOWN)!!
        assertEquals(listOf(1L, 2, 3, 4, 5), ids(s))
        assertEquals(4L, s.items[s.index].id)
    }

    @Test
    fun theRestoredListFollowsTheGridsSortAndDirectionNotTheLibrarysOrder() {
        // Size, biggest first: the grid shows 5 4 3 2 1 although the library holds 1 2 3 4 5.
        val bySize = TimelineKey(hideScreenshots = false, sortKey = SortKey.SIZE, descending = true)
        val s = ViewerRestore.session(4, library, bySize, GridDirection.TOP_DOWN)!!
        assertEquals(listOf(5L, 4, 3, 2, 1), ids(s))
        assertEquals(1, s.index)
        // A grid that grows upward lays the list out reversed, and the viewer pages in that order.
        val up = ViewerRestore.session(4, library, photos, GridDirection.BOTTOM_UP)!!
        assertEquals(listOf(5L, 4, 3, 2, 1), ids(up))
        assertEquals(4L, up.items[up.index].id)
        assertEquals(1, up.index)
        // The oldest first.
        val oldestFirst = ViewerRestore.session(4, library, photos.copy(descending = false), GridDirection.TOP_DOWN)!!
        assertEquals(listOf(5L, 4, 3, 2, 1), ids(oldestFirst))
    }

    @Test
    fun aScreenshotTheGridHidesStillReopensInTheSameOrder() {
        val shot = testItem(3).copy(relativePath = "Pictures/Screenshots/", bucket = "Screenshots")
        val withShot = library.map { if (it.id == 3L) shot else it }
        val hiding = photos.copy(hideScreenshots = true)
        // Another photo: the grid's list, without the screenshot.
        assertEquals(listOf(1L, 2, 4, 5), ids(ViewerRestore.session(4, withShot, hiding, GridDirection.TOP_DOWN)!!))
        // The screenshot itself (opened from an album): the whole library in the same sort and direction, on it.
        val s = ViewerRestore.session(3, withShot, hiding, GridDirection.TOP_DOWN)!!
        assertEquals(listOf(1L, 2, 3, 4, 5), ids(s))
        assertEquals(2, s.index)
        val up = ViewerRestore.session(3, withShot, hiding, GridDirection.BOTTOM_UP)!!
        assertEquals(listOf(5L, 4, 3, 2, 1), ids(up))
        assertEquals(3L, up.items[up.index].id)
    }

    @Test
    fun aLibraryWithoutTheItemGivesNoSession() {
        assertNull(ViewerRestore.session(99, library, photos, GridDirection.TOP_DOWN))
    }

    @Test
    fun anItemThatMediaStoreSaysIsGoneLeavesForTheGridWithoutReopening() {
        assertEquals(ViewerRestore.Step.Leave, step(99, library, library))
        assertEquals(ViewerRestore.Step.Leave, step(4, emptyList(), emptyList()))
        // Nothing was saved (the route never showed an item): the same quiet way out.
        assertEquals(ViewerRestore.Step.Leave, step(null, library, library))
    }

    @Test
    fun aLibraryThatIsOnlyPartlyKnownWaitsInsteadOfGivingUp() {
        // The saved copy or a first build's first rows: item 5 may simply not have been read yet.
        val firstRows = library.take(2)
        assertEquals(ViewerRestore.Step.Stay, step(5, firstRows, confirmed = null))
        // Once MediaStore has been asked and still has no item 5, it is gone.
        assertEquals(ViewerRestore.Step.Leave, step(5, firstRows, confirmed = library.take(4)))
        // Confirmed has it and the shown list is about to: wait for that one, do not leave.
        assertEquals(ViewerRestore.Step.Stay, step(5, firstRows, confirmed = library))
        // An item that is already in the shown list opens at once.
        assertEquals(ViewerRestore.Step.Open(2), step(2, firstRows, confirmed = null))
    }

    @Test
    fun theLibraryNotBeingThereYetWaits() {
        assertEquals(ViewerRestore.Step.Stay, step(4, library = null, confirmed = null))
        assertEquals(ViewerRestore.Step.Stay, step(4, library = null, confirmed = library))
    }

    @Test
    fun aViewerThatWasClosedInThisProcessIsNeverReopened() {
        // The user closed it (or the last photo went): the saved id is still on the route for a moment, and must not bring it back.
        assertEquals(ViewerRestore.Step.Leave, step(4, library, library, openedBefore = true))
        assertEquals(ViewerRestore.Step.Leave, step(null, library, library, openedBefore = true))
    }

    @Test
    fun aLiveViewerOrAnotherScreenIsLeftAlone() {
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(true, live, true, 4, library, library))
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(true, live, false, 4, library, library))
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(false, null, false, 4, library, library))
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(false, null, true, 4, library, library))
    }

    @Test
    fun theFirstAndTheLastItemOfTheLibraryRestoreToo() {
        assertEquals(0, ViewerRestore.session(1, library, photos, GridDirection.TOP_DOWN)!!.index)
        assertEquals(4, ViewerRestore.session(5, library, photos, GridDirection.TOP_DOWN)!!.index)
        assertEquals(4, ViewerRestore.session(1, library, photos, GridDirection.BOTTOM_UP)!!.index)
    }

    @Test
    fun aRestoredSessionIsFlaggedAndATappedOneIsNot() {
        assertTrue(ViewerRestore.session(4, library, photos, GridDirection.TOP_DOWN, restored = true)!!.restored)
        assertFalse(ViewerRestore.session(4, library, photos, GridDirection.TOP_DOWN)!!.restored)
        assertFalse(ViewerSession(library, 0).restored)
    }

    @Test
    fun aRestoredViewerHasNoOpenedPhotoSoAPageOfABlurredFolderStaysCovered() {
        val diary = testItem(7).copy(relativePath = "Pictures/Diary/", bucket = "Diary")
        val folders = PrivateFolders().blur("Pictures/Diary/")
        // Opened by a tap in a grid: the photo is shown as it always was.
        assertFalse(ViewerVeil(enabled = false, openedId = ViewerRestore.opened(restored = false, startId = 7)).covers(diary, folders))
        // Restored on that very page (the user had swiped to it, or tapped it before the app was killed): covered until tapped, behind the lock.
        val restored = ViewerVeil(enabled = false, openedId = ViewerRestore.opened(restored = true, startId = 7))
        assertTrue(restored.covers(diary, folders))
        assertTrue(restored.needsGate(diary))
        assertNull(ViewerRestore.opened(restored = true, startId = null))
    }

    @Test
    fun aSessionThatReplacesARestoredOneIsRestoredToo() {
        // The prune after a load, Undo and a converted copy all give the open viewer another list; none may turn a restored viewer into a tapped-open one.
        val restored = ViewerSession(library, 3, restored = true)
        val pruned = restored.replaced(library.filter { it.id != 1L }, 3)
        assertTrue(pruned.restored)
        assertEquals(listOf(2L, 3, 4, 5), pruned.items.map { it.id })
        assertEquals(3, pruned.index)
        // The index stays inside the new list.
        assertEquals(1, ViewerSession(library, 4, restored = true).replaced(library.take(2), 4).index)
        assertFalse(ViewerSession(library, 0).replaced(library, 0).restored)
        // And the pin of the viewer over such a session stays null: the blurred page it came back on stays covered.
        val diary = testItem(7).copy(relativePath = "Pictures/Diary/", bucket = "Diary")
        val folders = PrivateFolders().blur("Pictures/Diary/")
        val again = pruned.replaced(listOf(diary), 0)
        val veil = ViewerVeil(enabled = false, openedId = ViewerRestore.opened(again.restored, startId = diary.id))
        assertTrue(veil.covers(diary, folders))
    }

    // --- "Open in" from the standalone viewer: the same lookup, with the checks of a request that any app may send ---

    private fun request(id: Long, access: Access = Access.FULL, library: List<MediaItem>? = this.library, confirmed: List<MediaItem>? = this.library, folders: PrivateFolders = PrivateFolders()) =
        ViewerRestore.request(id, access, library, confirmed, folders)

    @Test
    fun aRequestForALibraryItemOpensIt() {
        assertEquals(ViewerRestore.Step.Open(4), request(4))
        // The item is in the shown list: no need to wait for the confirmed one.
        assertEquals(ViewerRestore.Step.Open(2), request(2, library = library.take(2), confirmed = null))
    }

    @Test
    fun aRequestWithoutFullAccessIsDropped() {
        assertEquals(ViewerRestore.Step.Leave, request(4, access = Access.PARTIAL))
        assertEquals(ViewerRestore.Step.Leave, request(4, access = Access.NONE))
    }

    @Test
    fun aRequestForAnItemThatIsNotThereIsDroppedOnlyOnceTheLibraryIsConfirmed() {
        assertEquals(ViewerRestore.Step.Stay, request(4, library = null, confirmed = null))
        assertEquals(ViewerRestore.Step.Stay, request(5, library = library.take(2), confirmed = null))
        assertEquals(ViewerRestore.Step.Leave, request(99))
    }

    @Test
    fun aRequestForAPhotoOfAPrivateFolderIsDroppedWhoeverSendsIt() {
        val private = library.map { if (it.id == 4L) it.copy(relativePath = "DCIM/Private/", bucket = "Private") else it }
        val folders = PrivateFolders(keys = setOf("DCIM/Private/"))
        assertEquals(ViewerRestore.Step.Leave, request(4, library = private, confirmed = private, folders = folders))
        assertEquals(ViewerRestore.Step.Leave, request(4, library = private, confirmed = private, folders = folders.reveal(true)))
        assertEquals(ViewerRestore.Step.Open(3), request(3, library = private, confirmed = private, folders = folders))
    }

    @Test
    fun aRequestThatWaitsForTheLibraryIsDroppedAfterAWhileOrOnceTheUserWentElsewhere() {
        val ttl = ViewerRestore.REQUEST_TTL_MS
        assertEquals(10_000L, ttl)
        // Still waiting, still on the screen it arrived on (or no screen yet).
        assertFalse(ViewerRestore.stale(askedOn = "photos", now = "photos", waitedMs = 0))
        assertFalse(ViewerRestore.stale(askedOn = null, now = null, waitedMs = ttl - 1))
        assertFalse(ViewerRestore.stale(askedOn = null, now = "photos", waitedMs = 5))
        // Too old, whatever the screen.
        assertTrue(ViewerRestore.stale("photos", "photos", ttl))
        assertTrue(ViewerRestore.stale(null, null, ttl + 1))
        // The user opened another tab or a screen: the press is over.
        assertTrue(ViewerRestore.stale("photos", "albums", 100))
        assertTrue(ViewerRestore.stale("photos", "settings", 0))
    }

    @Test
    fun aViewerWaitingForTheLibraryShowsTheLoadingLookNotAnEmptyScreen() {
        val source = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/viewer/ViewerScreen.kt").readText()
        val start = source.indexOf("val s = session ?: latch.value ?: run {")
        assertTrue("the no-session branch exists", start >= 0)
        val branch = source.substring(start, source.indexOf("}", start) + 1)
        assertTrue(branch.contains("LibraryLoading()"))
        assertTrue(branch.contains("return"))
        // The pending-request timer and the screen watch are on the shell's side of it.
        val shell = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/AppRoot.kt").readText()
        assertTrue(shell.contains("delay(ViewerRestore.REQUEST_TTL_MS)"))
        assertTrue(shell.contains("ViewerRestore.stale(askedOn[0], route, 0L)"))
    }
}
