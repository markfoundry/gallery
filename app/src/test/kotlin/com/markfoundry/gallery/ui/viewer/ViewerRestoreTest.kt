package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ViewerSession
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.library.TimelineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
