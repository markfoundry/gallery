package com.markfoundry.gallery.data.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeIdsTest {
    private val ext = "content://com.android.externalstorage.documents"

    @Test
    fun theRootDocumentIdIsInTheTreePart() {
        assertEquals("primary:DCIM/Backup", TreeIds.treeDocumentId("$ext/tree/primary%3ADCIM%2FBackup"))
        assertEquals("1234-ABCD:", TreeIds.treeDocumentId("$ext/tree/1234-ABCD%3A"))
    }

    @Test
    fun aDocumentUriInsideATreeStillGivesTheTree() {
        assertEquals("1234-ABCD:Photos", TreeIds.treeDocumentId("$ext/tree/1234-ABCD%3APhotos/document/1234-ABCD%3APhotos%2Fa.jpg"))
    }

    @Test
    fun notATreeGivesNothing() {
        assertNull(TreeIds.treeDocumentId("$ext/document/primary%3Aa.jpg"))
        assertNull(TreeIds.treeDocumentId("not a uri"))
    }

    @Test
    fun theAuthorityIsTheProvider() {
        assertEquals("com.android.externalstorage.documents", TreeIds.authority("$ext/tree/primary%3A"))
        assertNull(TreeIds.authority("file:///sdcard"))
    }

    @Test
    fun volumeAndPathSplitAtTheFirstColon() {
        assertEquals("1234-ABCD", TreeIds.volumeOf("1234-ABCD:DCIM/Camera"))
        assertEquals("DCIM/Camera", TreeIds.pathOf("1234-ABCD:DCIM/Camera"))
        assertEquals("", TreeIds.pathOf("primary:"))
        assertEquals("a:b", TreeIds.pathOf("v:a:b"))
        assertEquals("raw", TreeIds.volumeOf("raw"))
        assertEquals("", TreeIds.pathOf("raw"))
    }

    @Test
    fun theNameIsTheFolderOrTheKindOfDrive() {
        assertEquals("Backup", TreeIds.defaultName("$ext/tree/primary%3ADCIM%2FBackup"))
        assertEquals("Phone storage", TreeIds.defaultName("$ext/tree/primary%3A"))
        assertEquals("Drive 1234-ABCD", TreeIds.defaultName("$ext/tree/1234-ABCD%3A"))
        assertEquals("Photos", TreeIds.defaultName("$ext/tree/1234-ABCD%3APhotos"))
        assertEquals("Drive or folder", TreeIds.defaultName("content://com.example.docs/tree/x"))
    }

    @Test
    fun onlyThePhonesOwnStorageIsPrimary() {
        assertTrue(TreeIds.isPhoneStorage("$ext/tree/primary%3ADCIM"))
        assertFalse(TreeIds.isPhoneStorage("$ext/tree/1234-ABCD%3A"))
        assertFalse(TreeIds.isPhoneStorage("content://other.provider/tree/primary%3A"))
    }

    @Test
    fun theRootIdFeedsTheFreeSpaceQuery() {
        // The roots table of the external storage provider is keyed by the volume id.
        assertEquals("1234-ABCD", TreeIds.rootIdOf("$ext/tree/1234-ABCD%3APhotos"))
        assertEquals("primary", TreeIds.rootIdOf("$ext/tree/primary%3A"))
        assertNull(TreeIds.rootIdOf("content://other.provider/tree/x"))
    }

    @Test
    fun aVolumeIsTheOneAGrantPointsAt() {
        assertTrue(TreeIds.isVolume("primary", isPrimary = true, uuid = null))
        assertFalse(TreeIds.isVolume("primary", isPrimary = false, uuid = "1234-ABCD"))
        assertTrue(TreeIds.isVolume("1234-ABCD", isPrimary = false, uuid = "1234-abcd"))
        assertFalse(TreeIds.isVolume("1234-ABCD", isPrimary = true, uuid = null))
        assertFalse(TreeIds.isVolume("1234-ABCD", isPrimary = false, uuid = null))
        assertFalse(TreeIds.isVolume("1234-ABCD", isPrimary = false, uuid = "5678-EF01"))
    }
    @Test
    fun aFilesFolderKeyIsItsRelativePathLikeTheLibrarysAlbumKey() {
        // The same "DCIM/Camera/" on the phone and on a card: the library names a folder by its path, not by its volume.
        assertEquals("DCIM/Camera/", TreeIds.folderKeyOf("$ext/tree/primary%3A", "primary:DCIM/Camera/IMG_1.jpg"))
        assertEquals("DCIM/Camera/", TreeIds.folderKeyOf("$ext/tree/1234-ABCD%3A", "1234-ABCD:DCIM/Camera/IMG_1.jpg"))
        assertEquals("Pictures/Screenshots/a/", TreeIds.folderKeyOf("$ext/tree/primary%3A", "primary:Pictures/Screenshots/a/b.png"))
    }

    @Test
    fun aFileAtTheRootOfADriveHasNoFolderKeySoNothingBlursIt() {
        assertEquals("", TreeIds.folderKeyOf("$ext/tree/1234-ABCD%3A", "1234-ABCD:IMG_1.jpg"))
        assertEquals("", TreeIds.folderKeyOf("$ext/tree/1234-ABCD%3A", "raw"))
    }

    @Test
    fun aTreePartIsPercentDecodedAsUtf8WithoutTreatingAPlusAsASpace() {
        assertEquals("primary:A+B", TreeIds.treeDocumentId("$ext/tree/primary%3AA+B"))
        assertEquals("primary:Caf\u00e9/\u5199\u771f", TreeIds.treeDocumentId("$ext/tree/primary%3ACaf%C3%A9%2F%E5%86%99%E7%9C%9F"))
        assertEquals("primary:100%", TreeIds.treeDocumentId("$ext/tree/primary%3A100%25"))
        assertEquals("1234-ABCD:", TreeIds.treeDocumentId("$ext/tree/1234-ABCD%3a"))
    }

    @Test
    fun aBrokenEscapeIsNoTree() {
        assertNull(TreeIds.treeDocumentId("$ext/tree/primary%3"))
        assertNull(TreeIds.treeDocumentId("$ext/tree/primary%zz"))
    }

    @Test
    fun aProviderWhoseIdsCarryNoPathHasNoFolderKey() {
        assertEquals("", TreeIds.folderKeyOf("content://com.example.docs/tree/abc", "abc:one/two.jpg"))
        assertEquals("", TreeIds.folderKeyOf("not a uri", "primary:DCIM/a.jpg"))
    }
}
