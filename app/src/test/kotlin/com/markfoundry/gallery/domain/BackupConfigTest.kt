package com.markfoundry.gallery.domain

import com.markfoundry.sealedbucket.domain.BackupArrangement
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupConfigTest {
    @Test
    fun theDefaultsAreTheCameraFolderByDateAndNotAutomatic() {
        val c = BackupConfig()
        assertNull(c.treeUri)
        assertFalse(c.hasDestination)
        assertEquals(BackupSelection.DEFAULT_ALBUMS, c.albums)
        assertEquals(BackupArrangement.BY_DATE, c.arrangement)
        assertFalse(c.autoOnOpen)
    }

    @Test
    fun theFileRoundTrips() {
        val c = BackupConfig("content://x/tree/y", "Backup drive", setOf("DCIM/Camera/", "Pictures/Trips/"), BackupArrangement.MIRROR, autoOnOpen = true)
        assertEquals(c, BackupConfig.fromJsonObject(JSONObject(c.toJson())))
    }

    @Test
    fun theCloudIsADestinationInsteadOfADriveAndTheOtherWayAround() {
        val drive = BackupConfig("content://x/tree/y", "Backup drive", autoOnOpen = true)
        val cloud = drive.withCloud("cloud:s3.example.com/photos/p/", "photos on s3.example.com")
        assertNull("a drive is forgotten when the cloud is chosen", cloud.treeUri)
        assertTrue(cloud.isCloud && cloud.hasDestination)
        assertEquals("photos on s3.example.com", cloud.destName)
        assertEquals("the other choices stay", drive.albums, cloud.albums)
        assertEquals(cloud, BackupConfig.fromJsonObject(JSONObject(cloud.toJson())))
        assertNull("no folder of the backup on this phone for a bucket", cloud.folderOnThisPhone)
        val back = cloud.withDestination("content://x/tree/z", "Other drive")
        assertFalse(back.isCloud)
        assertEquals("content://x/tree/z", back.treeUri)
        val none = cloud.withoutDestination()
        assertFalse(none.hasDestination || none.isCloud)
        assertFalse("a drive-only file has no cloud", BackupConfig.fromJsonObject(JSONObject(drive.toJson())).isCloud)
    }

    @Test
    fun aMissingOrBrokenFileReadsAsTheDefaults() {
        assertEquals(BackupConfig(), BackupConfig.fromJsonObject(null))
        assertEquals(BackupConfig(), BackupConfig.fromJsonObject(JSONObject("{}")))
    }

    @Test
    fun anUnknownLayoutFallsBackToByDate() {
        assertEquals(BackupArrangement.BY_DATE, BackupConfig.fromJsonObject(JSONObject("""{"layout":"SOMETHING"}""")).arrangement)
        assertEquals(BackupArrangement.MIRROR, BackupConfig.fromJsonObject(JSONObject("""{"layout":"MIRROR"}""")).arrangement)
    }

    @Test
    fun anEmptyChoiceOfFoldersIsKeptEmpty() {
        // "I ticked nothing" is a choice (nothing to back up), not a reason to go back to the Camera folder.
        val c = BackupConfig.fromJsonObject(JSONObject("""{"albums":[]}"""))
        assertTrue(c.albums.isEmpty())
    }

    @Test
    fun aFileWithoutTheKeyHasTheDefaultFolders() {
        assertEquals(BackupSelection.DEFAULT_ALBUMS, BackupConfig.fromJsonObject(JSONObject("""{"tree":"content://a/tree/b"}""")).albums)
    }

    @Test
    fun aBlankTreeIsNoDestination() {
        assertNull(BackupConfig.fromJsonObject(JSONObject("""{"tree":"  "}""")).treeUri)
    }

    @Test
    fun changingTheDestinationKeepsTheOtherChoices() {
        val c = BackupConfig(albums = setOf("Pictures/Trips/"), arrangement = BackupArrangement.MIRROR, autoOnOpen = true)
        val moved = c.withDestination("content://x/tree/z", "New drive")
        assertEquals("content://x/tree/z", moved.treeUri)
        assertEquals("New drive", moved.destName)
        assertEquals(c.albums, moved.albums)
        assertEquals(c.arrangement, moved.arrangement)
        assertTrue(moved.autoOnOpen)
    }

    @Test
    fun aFolderCanBeToggledOnAndOff() {
        val c = BackupConfig(albums = setOf("DCIM/Camera/"))
        val more = c.toggled("Pictures/Trips/")
        assertEquals(setOf("DCIM/Camera/", "Pictures/Trips/"), more.albums)
        assertEquals(setOf("DCIM/Camera/"), more.toggled("pictures/trips").albums)
    }

    @Test
    fun theOtherFileFormatsOfTheFutureAreIgnored() {
        val c = BackupConfig.fromJsonObject(JSONObject("""{"version":1,"tree":"content://a/tree/b","name":"X","extra":1,"auto":true}"""))
        assertEquals("content://a/tree/b", c.treeUri)
        assertTrue(c.autoOnOpen)
    }

    @Test
    fun forgettingTheDestinationKeepsTheOtherChoices() {
        val c = BackupConfig(treeUri = "content://x/tree/1", destName = "Card", albums = setOf("Pictures/"), arrangement = BackupArrangement.MIRROR, autoOnOpen = true)
        val gone = c.withoutDestination()
        assertEquals(null, gone.treeUri)
        assertEquals("", gone.destName)
        assertEquals(false, gone.hasDestination)
        assertEquals(setOf("Pictures/"), gone.albums)
        assertEquals(BackupArrangement.MIRROR, gone.arrangement)
        assertEquals(true, gone.autoOnOpen)
    }

    @Test
    fun aDestinationOnThePhoneNamesTheBackupsOwnFolderSoTheBackupSkipsIt() {
        val phone = "content://com.android.externalstorage.documents/tree/primary%3ABackupTest%2FTrips"
        assertEquals("BackupTest/Trips/Photos backup", BackupConfig(treeUri = phone).folderOnThisPhone)
        assertEquals(null, BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ABackupTest").folderOnThisPhone)
        assertEquals("Photos backup", BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3A").folderOnThisPhone)
        assertEquals(null, BackupConfig().folderOnThisPhone)
    }

    @Test
    fun aPhoneFolderLikeDcimAsTheDestinationDoesNotHideTheCameraFolder() {
        val dcim = BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM")
        val camera = com.markfoundry.gallery.testItem(1).copy(relativePath = "DCIM/Camera/", bucket = "Camera")
        val own = com.markfoundry.gallery.testItem(2, name = "IMG_2.jpg").copy(relativePath = "DCIM/Photos backup/2026/12/", bucket = "12")
        val picked = BackupSelection.sources(listOf(camera, own), setOf("DCIM/Camera/", "DCIM/Photos backup/2026/12/"), insideFolder = dcim.folderOnThisPhone)
        assertEquals(listOf(1L), picked.map { it.mediaId })
        // The whole phone as the destination: the backup's folder alone is left out, DCIM and Pictures are not.
        val root = BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3A")
        val pictures = com.markfoundry.gallery.testItem(3, name = "IMG_3.jpg").copy(relativePath = "Pictures/Trips/", bucket = "Trips")
        val ownRoot = com.markfoundry.gallery.testItem(4, name = "IMG_4.jpg").copy(relativePath = "Photos backup/DCIM/Camera/", bucket = "Camera")
        val all = BackupSelection.sources(listOf(camera, pictures, ownRoot), setOf("DCIM/Camera/", "Pictures/Trips/", "Photos backup/DCIM/Camera/"), insideFolder = root.folderOnThisPhone)
        assertEquals(listOf(1L, 3L), all.map { it.mediaId })
    }


    @Test
    fun choosingAFolderEndsTheWorkOfTheOldDestinationWhetherItWasAnotherFolderOrTheCloud() {
        val none = BackupConfig()
        assertFalse("nothing was going", none.endsWorkWhenChangedTo("content://a"))
        val drive = none.withDestination("content://a", "A")
        assertFalse("the same folder again changes nothing", drive.endsWorkWhenChangedTo("content://a"))
        assertTrue(drive.endsWorkWhenChangedTo("content://b"))
        val cloud = none.withCloud("cloud:x", "bucket")
        assertTrue("a cloud run, or one waiting for the charger and an unmetered network, must not go on for a drive", cloud.endsWorkWhenChangedTo("content://a"))
    }

    @Test
    fun aDriveCannotBeChosenWhileABucketIsTheDestinationBecauseThatWouldDropItsKeyWithoutAsking() {
        assertFalse(BackupConfig().needsStopUsingBeforeADrive)
        assertFalse(BackupConfig().withDestination("content://a", "A").needsStopUsingBeforeADrive)
        assertTrue(BackupConfig().withCloud("cloud:x", "bucket").needsStopUsingBeforeADrive)
        assertFalse("after Stop using it can", BackupConfig().withCloud("cloud:x", "bucket").withoutDestination().needsStopUsingBeforeADrive)
    }
}
