package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.domain.BackupConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeUpRowTest {
    private val storage = "content://com.android.externalstorage.documents/tree/"

    private fun shown(tree: String?) = FreeUpRow.shown(BackupConfig(treeUri = tree))

    @Test
    fun theBackUpPageLeadsToFreeUpSpaceForADriveAndACard() {
        assertTrue(shown(storage + "37ED-1911%3AFreeUpProbe"))
        assertTrue(shown(storage + "37ED-1911%3A"))
        // A destination the page can still put right: another provider, which Free up space tells the user it does not know.
        assertTrue(shown("content://com.example.cloud.documents/tree/root"))
    }

    @Test
    fun itDoesNotForAFolderOnThePhoneItselfOrInAndroidsOwnFolders() {
        assertFalse(shown(storage + "primary%3ADocuments%2FPhotoBackup"))
        assertFalse(shown(storage + "home%3APhotoBackup"))
        assertFalse(shown(storage + "37ED-1911%3AAndroid%2Fmedia%2Fcom.example"))
        assertFalse(shown(storage + "37ED-1911%3Aandroid%2Fdata"))
    }

    @Test
    fun itDoesNotWhenThereIsNoDestinationAndDoesForABucket() {
        assertFalse(shown(null))
        // A bucket has Free up space of its own (sealed-bucket/spec/CLOUD_DELETE.md section 11): the row leads to it.
        assertTrue(FreeUpRow.shown(BackupConfig(cloudTarget = "cloud:bucket")))
    }
}
