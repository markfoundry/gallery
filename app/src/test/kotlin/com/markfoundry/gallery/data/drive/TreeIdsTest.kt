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
}
