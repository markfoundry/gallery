package com.markfoundry.gallery.ui.cloudlib

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two cloud routes: there only with a bucket set up, and only object ids between the list and the viewer. */
class CloudRoutesTest {
    private val ids = listOf("a1", "b2", "c3")

    @Test
    fun theLibraryIsThereOnlyWithABucketAsTheDestinationAndItsKeyOnThisPhone() {
        assertTrue(CloudLibraryGate.shown(isCloud = true, hasKey = true))
        assertFalse("a bucket whose key is not on this phone cannot be read", CloudLibraryGate.shown(isCloud = true, hasKey = false))
        assertFalse("a drive backup has no cloud library", CloudLibraryGate.shown(isCloud = false, hasKey = true))
        assertFalse(CloudLibraryGate.shown(isCloud = false, hasKey = false))
    }

    @Test
    fun theViewerOpensOnItsSavedIdInTheListItCameFrom() {
        assertEquals(ids to 1, CloudViewerStart.of(ids, "b2"))
        assertEquals(ids to 2, CloudViewerStart.of(ids, "c3"))
    }

    @Test
    fun afterTheProcessEndedTheViewerComesBackOnItsOneSavedId() {
        // The list of ids is not in saved state (thousands of them would not fit): only the object id of the page shown is.
        assertEquals(listOf("b2") to 0, CloudViewerStart.of(null, "b2"))
        assertEquals("an id the list no longer has", listOf("z9") to 0, CloudViewerStart.of(ids, "z9"))
        assertNull("nothing saved, nothing to show", CloudViewerStart.of(ids, null))
    }

    private fun source(path: String) = File("src/main/kotlin/com/markfoundry/gallery/$path").readText()

    @Test
    fun theLibraryRouteChecksForABucketBeforeItBuildsAVisitAndGoesBackWithoutOne() {
        // Any app can ask the exported main screen for this route (AppLaunch.ROUTES): the screen itself must be invisible without a cloud.
        val routes = source("ui/cloudlib/CloudRoutes.kt")
        val entry = routes.substringAfter("fun CloudLibraryEntry(").substringBefore("\nfun CloudViewerEntry(")
        val gate = entry.indexOf("CloudLibraryGate.shownNow(context)")
        assertTrue("the gate is asked", gate >= 0)
        assertTrue("before the visit is built", gate < entry.indexOf("viewModel(entry)"))
        assertTrue("no bucket: back at once", entry.contains("false -> LaunchedEffect(Unit) { nav.popFrom(entry) }"))
        assertTrue("the visit only once the gate said yes", entry.substringBefore("true -> {").contains("viewModel(").not())
    }

    @Test
    fun theVisitsRestoreQueueCountsFromTheRowsOfTheVisit() {
        assertTrue(source("ui/cloudlib/CloudRoutes.kt").contains("PhoneRestoreQueue(app, library::details) { CloudViewerModel.rowsOf(library.state.value) }"))
    }

    @Test
    fun onlyObjectIdsGoIntoSavedState() {
        val routes = source("ui/cloudlib/CloudRoutes.kt")
        val saved = Regex("""savedStateHandle(?:\?)?(?:\.set\(|\[)\s*(\w+)""").findAll(routes).map { it.groupValues[1] }.toSet()
        assertEquals("the viewer's object id, nothing else is written", setOf("CLOUD_VIEWER_ID"), saved)
        assertTrue(routes.contains("savedStateHandle[CLOUD_VIEWER_ID] = it }"))
    }
}
