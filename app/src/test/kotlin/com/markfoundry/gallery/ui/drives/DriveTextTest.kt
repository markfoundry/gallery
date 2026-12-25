package com.markfoundry.gallery.ui.drives

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DriveTextTest {
    private val us = Locale.US

    @Test
    fun whereAFolderIs() {
        assertEquals("Card or USB drive", DriveText.where("content://com.android.externalstorage.documents/tree/1234-ABCD%3A"))
        assertEquals("Card or USB drive, Trips/Goa", DriveText.where("content://com.android.externalstorage.documents/tree/1234-ABCD%3ATrips%2FGoa"))
        assertEquals("Phone storage, Pictures", DriveText.where("content://com.android.externalstorage.documents/tree/primary%3APictures"))
        assertEquals("Phone storage", DriveText.where("content://com.android.externalstorage.documents/tree/primary%3A"))
        assertEquals("Folder or drive", DriveText.where("content://com.example.cloud/tree/abc"))
    }

    @Test
    fun howManyWereAdded() {
        assertEquals("Browse a USB drive, card or folder", DriveText.added(0, us))
        assertEquals("1 drive or folder", DriveText.added(1, us))
        assertEquals("3 drives and folders", DriveText.added(3, us))
    }

    @Test
    fun whatAFolderHolds() {
        assertEquals("No photos or videos", DriveText.contents(0, 0, us))
        assertEquals("1 photo", DriveText.contents(1, 0, us))
        assertEquals("2 videos", DriveText.contents(0, 2, us))
        assertEquals("1,204 photos, 1 video", DriveText.contents(1_204, 1, us))
    }

    @Test
    fun otherFilesAreSaidNotShown() {
        assertEquals("1 other file is not shown", DriveText.otherFiles(1, us))
        assertEquals("1,200 other files are not shown", DriveText.otherFiles(1_200, us))
    }

    @Test
    fun theSelectionCount() {
        assertEquals("1 selected", DriveText.selected(1, us))
        assertEquals("12 selected", DriveText.selected(12, us))
    }

    @Test
    fun theCopyProgress() {
        assertEquals("3 of 12 copied", DriveText.copyProgress(3, 12, us))
        assertEquals("1,000 of 1,200 copied", DriveText.copyProgress(1_000, 1_200, us))
    }

    @Test
    fun theCopyButton() {
        assertEquals("Copy to phone", DriveText.COPY)
    }

    @Test
    fun theLibraryToolCardLeadsWithACount() {
        assertEquals("None added", DriveText.toolLine(0, us))
        assertEquals("1 added", DriveText.toolLine(1, us))
        assertEquals("3 added", DriveText.toolLine(3, us))
    }
}
