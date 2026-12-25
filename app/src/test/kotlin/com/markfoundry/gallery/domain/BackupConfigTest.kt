package com.markfoundry.gallery.domain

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
    fun aDestinationOnThePhoneNamesItsFolderSoTheBackupSkipsIt() {
        val phone = "content://com.android.externalstorage.documents/tree/primary%3ABackupTest%2FTrips"
        assertEquals("BackupTest/Trips", BackupConfig(treeUri = phone).folderOnThisPhone)
        assertEquals(null, BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/1234-ABCD%3ABackupTest").folderOnThisPhone)
        assertEquals(null, BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3A").folderOnThisPhone)
        assertEquals(null, BackupConfig().folderOnThisPhone)
    }
}
