package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.MarksPending
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The viewer's Delete: one captured item, off when the bulk action is off, and a plain confirm for that path only. */
class CloudViewerDeleteTest {
    private val list = rowsOf(row(0), row(1, size = 7, onPhone = true), row(2, lost = true, private = true))
    private fun ready(rows: LibraryRows = list, fresh: Boolean = true) = LibraryState.Ready(rows, LibraryHealth(objects = ObjectsCheck.CHECKED), 1L, fresh)
    private val id1 = list.id(1)

    @Test
    fun theSheetIsHandedTheOneItemOnScreenAsItsRowShowsIt() {
        val bin = CloudViewerDelete.bin(ready(), id1)
        assertNull(bin.off)
        assertEquals(DeleteItem(id1, 7, isVideo = false, onPhone = true, takenMs = list.takenMs(1), isPrivate = false), bin.item)
        assertEquals(3, bin.librarySize)
        assertNotNull("a lost or private item can be deleted in bulk, so here too", CloudViewerDelete.bin(ready(), list.id(2)).item)
    }

    @Test
    fun itIsOffExactlyWhenTheBulkBinIsOff() {
        val states = listOf(
            LibraryState.Idle,
            LibraryState.Reading(1, 3, list, 1L),
            ready(),
            ready(fresh = false),
            ready(MarksPending(list)),
            LibraryState.Offline(list, 1L),
        )
        for (state in states) {
            val page = CloudLibraryPage.of(state)
            val bin = CloudViewerDelete.bin(state, id1)
            assertEquals("$state", CloudLibraryPage.binOn(page, page.rows, chosen = true), bin.item != null)
            assertEquals("$state", CloudLibraryPage.binOff(page, page.rows), bin.off)
        }
        assertEquals(DeleteText.OFF_LIST, CloudViewerDelete.bin(ready(fresh = false), id1).off)
        assertEquals(DeleteText.OFF_PHONE, CloudViewerDelete.bin(ready(MarksPending(list)), id1).off)
        assertNull("an id the list does not name", CloudViewerDelete.bin(ready(), "ff").item)
        assertNull(CloudViewerDelete.bin(ready(), null).item)
        val screen = source("CloudLibraryScreen.kt")
        assertTrue(screen.contains("enabled = CloudLibraryPage.binOn(page, tiles.rows, selection.ids.isNotEmpty()), destructive = true)"))
    }

    @Test
    fun onlyTheSingleItemPathDropsTheTypedCount() {
        val one = listOf(DeleteItem("a", 1, isVideo = false, onPhone = false))
        val plain = DeleteSheetPage.of(one, 10, firstDelete = false, locale = Locale.UK, askCount = false)
        assertFalse(plain.asksCount)
        assertTrue(plain.mayConfirm(""))
        assertEquals("Confirm", plain.button)
        assertTrue("it says it is not on this phone", plain.warnings.any { "not on this phone" in it })
        assertTrue("and what happens", plain.facts.any { "30 days" in it } && plain.facts.any { "permanent" in it })
        // The library's bulk sheet, with one item chosen, still asks for the number.
        val bulk = DeleteSheetPage.of(one, 10, firstDelete = false, locale = Locale.UK)
        assertTrue(bulk.asksCount)
        assertFalse(bulk.mayConfirm(""))
        assertTrue(bulk.mayConfirm("1"))
        val two = DeleteSheetPage.of(one + DeleteItem("b", 1, false, true), 10, firstDelete = false, locale = Locale.UK, askCount = false)
        assertTrue("never two items without it", two.asksCount && !two.mayConfirm(""))

        val callers = File("src/main").walkTopDown().filter { it.extension == "kt" && "askCount = false" in SourceScan.code(it) }.map { it.name }.toList()
        assertEquals(listOf("CloudViewer.kt"), callers)
        assertFalse("askCount" in source("CloudLibraryScreen.kt"))
    }

    @Test
    fun aCancelOrBackAsksNothingAndTheIdIsTheOneCapturedAtTheTap() {
        val viewer = source("CloudViewer.kt")
        // The tap keeps the bin as it is; the sheet is built from that, never from the page shown now.
        assertTrue(viewer.contains("{ deleting = bin }, enabled = bin.item != null, destructive = true)"))
        assertTrue(viewer.contains("val doomed = asked?.item") && viewer.contains("deletes, listOf(doomed), librarySize = asked.librarySize,"))
        assertTrue("Cancel and Back only close", viewer.contains("onDismiss = { deleting = null },"))
        // The viewer queues nothing itself: only the sheet's red button does (DeleteFromCloudEntryPointsTest).
        assertFalse("deletes.delete(" in viewer)
        assertTrue(source("CloudRoutes.kt").contains("deletes = visit.deletes.takeIf { parentRoute == Route.CLOUD_LIBRARY }"))
    }

    @Test
    fun afterConfirmingTheNeighbourIsShownOrTheViewerCloses() {
        val pages = listOf("a", "b", "c")
        assertEquals("the next one", 0, CloudViewerDelete.pageAfter(pages, "a"))
        assertEquals(1, CloudViewerDelete.pageAfter(pages, "b"))
        assertEquals("the one before", 1, CloudViewerDelete.pageAfter(pages, "c"))
        assertNull(CloudViewerDelete.pageAfter(listOf("a"), "a"))
        assertNull(CloudViewerDelete.pageAfter(pages, "z"))
    }

    private fun source(name: String) = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/$name"))
}
