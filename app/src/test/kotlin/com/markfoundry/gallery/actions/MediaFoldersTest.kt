package com.markfoundry.gallery.actions

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Copy to folder into Download/ failed through the photos table; Move hides these folders (found on the emulator). */
class MediaFoldersTest {
    @Test
    fun downloadAndDocumentsTakeAnyFileThroughTheFilesTable() {
        for (folder in listOf("Download/", "Download/Trips/", "download", "Documents/Scans/", "/Download/")) {
            assertTrue(folder, MediaFolders.anyType(folder))
        }
    }

    @Test
    fun mediaFoldersStayInTheirOwnTable() {
        for (folder in listOf("DCIM/Camera/", "Pictures/WhatsApp/", "Movies/", "Pictures/Download/", "Downloads/", "")) {
            assertFalse(folder, MediaFolders.anyType(folder))
        }
    }
}
