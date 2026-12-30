package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsGatesTest {
    @Test
    fun theTitleOpensDetailsOnlyForALivePhotoWhereItIsOfferedAndNotAlreadyOpen() {
        assertTrue(DetailsGates.titleOpensDetails(offersDetails = true, inTrash = false, sheetOpen = false))
        assertFalse(DetailsGates.titleOpensDetails(offersDetails = false, inTrash = false, sheetOpen = false))
        assertFalse(DetailsGates.titleOpensDetails(offersDetails = true, inTrash = true, sheetOpen = false))
        assertFalse(DetailsGates.titleOpensDetails(offersDetails = true, inTrash = false, sheetOpen = true))
    }

    @Test
    fun theDateAndAPersonChipDoNothingFromTrash() {
        assertTrue(DetailsGates.dateEditable(inTrash = false))
        assertFalse(DetailsGates.dateEditable(inTrash = true))
        assertTrue(DetailsGates.personPageOpens(inTrash = false))
        assertFalse(DetailsGates.personPageOpens(inTrash = true))
    }

    @Test
    fun theViewerAsksTheGatesForEachOfThem() {
        val viewer = SourceScan.code(File(SourceScan.main, "ui/viewer/ViewerScreen.kt"))
        val info = SourceScan.code(File(SourceScan.main, "ui/viewer/InfoSheet.kt"))
        assertTrue(viewer.contains("onTitle = if (DetailsGates.titleOpensDetails(offers(PageAction.DETAILS), trashItem, sheet.isOpen))"))
        assertTrue(viewer.contains("onOpenPerson = if (!DetailsGates.personPageOpens(current.expiresSec > 0)) null"))
        assertTrue(viewer.contains("onEditDate = if (!DetailsGates.dateEditable(current.expiresSec > 0)) null"))
        // The details sheet itself is only composed for a page that offers Details, and the date tap needs the callback.
        assertTrue(viewer.contains("if (sheet.isOpen && offers(PageAction.DETAILS)) {"))
        assertTrue(info.contains("Column(Modifier.dateTap(onEditDate))"))
    }
}
