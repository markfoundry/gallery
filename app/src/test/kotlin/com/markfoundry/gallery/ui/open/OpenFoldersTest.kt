package com.markfoundry.gallery.ui.open

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which library folder a handed-over file is in, when its Uri says (so a blurred folder's photo is covered in Open with too). */
class OpenFoldersTest {
    @Test
    fun theFilesProviderNamesTheFolderInTheDocumentId() {
        assertEquals("Pictures/Diary/", OpenFolders.ofDocument("com.android.externalstorage.documents", "primary:Pictures/Diary/a.jpg"))
        assertEquals("DCIM/Camera/", OpenFolders.ofDocument("com.android.externalstorage.documents", "primary:DCIM/Camera/IMG_1.jpg"))
        assertEquals("1234-ABCD sd card is its own volume: the path inside it", "Pictures/", OpenFolders.ofDocument("com.android.externalstorage.documents", "1234-ABCD:Pictures/a.jpg"))
    }

    @Test
    fun aFileAtTheTopOfAVolumeHasNoFolder() {
        assertNull(OpenFolders.ofDocument("com.android.externalstorage.documents", "primary:a.jpg"))
    }

    @Test
    fun otherProvidersAndOddIdsSayNothing() {
        assertNull(OpenFolders.ofDocument("com.whatsapp.provider.media", "primary:Pictures/Diary/a.jpg"))
        assertNull(OpenFolders.ofDocument("com.android.externalstorage.documents", "raw-without-colon"))
        assertNull(OpenFolders.ofDocument("com.android.externalstorage.documents", null))
        assertNull(OpenFolders.ofDocument(null, "primary:Pictures/a.jpg"))
    }

    @Test
    fun aRelativeFolderGetsItsTrailingSlashLikeMediaStoreWritesIt() {
        assertEquals("Pictures/Diary/", OpenFolders.normalized("Pictures/Diary"))
        assertEquals("Pictures/Diary/", OpenFolders.normalized("Pictures/Diary/"))
        assertEquals("", OpenFolders.normalized(null))
        assertEquals("", OpenFolders.normalized(""))
    }
}
