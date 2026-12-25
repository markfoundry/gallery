package com.markfoundry.gallery.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one rule the date and album stores use to tell that a MediaStore row is still the file they recorded. */
class SameFileTest {
    private val name = "IMG_1.jpg"
    private val path = "Download/"
    private val size = 1_000L

    private fun byId(itemName: String, itemPath: String, itemSize: Long, recordedPath: String = path) =
        SameFile.byId(name, recordedPath, size, itemName, itemPath, itemSize)

    @Test
    fun theSameIdIsTheSameFileAfterAMoveARenameOrAnEditInPlace() {
        assertTrue("moved: new folder, same size", byId(name, "Pictures/Trip/", size))
        assertTrue("renamed on a collision: same size", byId("IMG_1 (1).jpg", "Pictures/Trip/", size))
        assertTrue("edited in place: same name and folder", byId(name, path, size + 37))
    }

    @Test
    fun anIdMediaStoreGaveToAnotherFileIsRejected() {
        assertFalse("same generic name in another folder, another size", byId(name, "Pictures/Telegram/", 4_242))
        assertFalse("another name, another size", byId("Screenshot_1.png", path, 999))
    }

    @Test
    fun aBlankRecordedFolderIsUnknownSoTheNameAloneMatches() {
        assertTrue(byId(name, "Pictures/Telegram/", 4_242, recordedPath = ""))
        assertTrue(SameFile.byPrint(name, "", size, name, "DCIM/Camera/", size))
    }

    @Test
    fun anotherIdNeedsFolderNameAndSizeAndFoldersIgnoreCase() {
        assertTrue(SameFile.byPrint(name, path, size, name, path, size))
        assertTrue(SameFile.byPrint(name, path, size, name, "download/", size))
        assertFalse(SameFile.byPrint(name, path, size, name, "Pictures/", size))
        assertFalse(SameFile.byPrint(name, path, size, name, path, size + 1))
        assertFalse(SameFile.byPrint(name, path, size, "IMG_2.jpg", path, size))
    }
}
