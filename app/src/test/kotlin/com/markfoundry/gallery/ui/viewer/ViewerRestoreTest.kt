package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.ViewerSession
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** core-29: a viewer route that comes back after the process was killed reopens on its item, or leaves quietly. */
class ViewerRestoreTest {
    private val library = (1L..5L).map { testItem(it) }
    private val live = ViewerSession(library, 2)

    @Test
    fun aKilledProcessReopensOnTheSavedItemInTheLibrarysOrder() {
        val step = ViewerRestore.step(onViewer = true, session = null, openedBefore = false, savedId = 4, library = library)
        assertEquals(ViewerRestore.Step.Reopen(ViewerSession(library, 3)), step)
    }

    @Test
    fun anItemThatIsGoneLeavesForTheGridWithoutReopening() {
        assertEquals(ViewerRestore.Step.Leave, ViewerRestore.step(true, null, false, savedId = 99, library = library))
        assertEquals(ViewerRestore.Step.Leave, ViewerRestore.step(true, null, false, savedId = 4, library = emptyList()))
        // Nothing was saved (the route never showed an item): the same quiet way out.
        assertEquals(ViewerRestore.Step.Leave, ViewerRestore.step(true, null, false, savedId = null, library = library))
    }

    @Test
    fun theLibraryNotBeingThereYetWaits() {
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(true, null, false, savedId = 4, library = null))
    }

    @Test
    fun aViewerThatWasClosedInThisProcessIsNeverReopened() {
        // The user closed it (or the last photo went): the saved id is still on the route for a moment, and must not bring it back.
        assertEquals(ViewerRestore.Step.Leave, ViewerRestore.step(true, null, true, savedId = 4, library = library))
        assertEquals(ViewerRestore.Step.Leave, ViewerRestore.step(true, null, true, savedId = null, library = library))
    }

    @Test
    fun aLiveViewerOrAnotherScreenIsLeftAlone() {
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(true, live, true, savedId = 4, library = library))
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(true, live, false, savedId = 4, library = library))
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(false, null, false, savedId = 4, library = library))
        assertEquals(ViewerRestore.Step.Stay, ViewerRestore.step(false, null, true, savedId = 4, library = library))
    }

    @Test
    fun theFirstAndTheLastItemOfTheLibraryRestoreToo() {
        assertEquals(0, (ViewerRestore.step(true, null, false, 1, library) as ViewerRestore.Step.Reopen).session.index)
        assertEquals(4, (ViewerRestore.step(true, null, false, 5, library) as ViewerRestore.Step.Reopen).session.index)
    }
}
