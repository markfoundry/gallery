package com.markfoundry.gallery.data.drive

import java.io.File
import java.util.concurrent.Executor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveGrantsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val usb = DriveGrant("content://com.android.externalstorage.documents/tree/1234-ABCD%3A", "Drive 1234-ABCD", 10)
    private val dcim = DriveGrant("content://com.android.externalstorage.documents/tree/primary%3ADCIM", "DCIM", 20)
    private val now = Executor { it.run() }

    @Test
    fun addingTheSameTreeTwiceKeepsOneAndTheFirstDate() {
        val g = DriveGrants().add(usb).add(usb.copy(addedMs = 99, name = "Renamed"))
        assertEquals(1, g.grants.size)
        assertEquals(10L, g.grants.single().addedMs)
    }

    @Test
    fun grantsKeepTheOrderTheyWereAddedIn() {
        assertEquals(listOf(usb, dcim), DriveGrants().add(usb).add(dcim).grants)
    }

    @Test
    fun removingOneLeavesTheOthers() {
        val g = DriveGrants().add(usb).add(dcim).remove(usb.treeUri)
        assertEquals(listOf(dcim), g.grants)
        assertFalse(g.has(usb.treeUri))
        assertTrue(g.has(dcim.treeUri))
    }

    @Test
    fun removingWhatIsNotThereChangesNothing() {
        val g = DriveGrants().add(usb)
        assertEquals(g, g.remove("content://nothing"))
    }

    @Test
    fun theFileRoundTrips() {
        val g = DriveGrants().add(usb).add(dcim)
        assertEquals(g, DriveGrants.fromJsonObject(JSONObject(g.toJson())))
    }

    @Test
    fun anUnreadableOrEmptyFileIsNoGrants() {
        assertEquals(DriveGrants(), DriveGrants.fromJsonObject(null))
        assertEquals(DriveGrants(), DriveGrants.fromJsonObject(JSONObject("{}")))
        assertEquals(DriveGrants(), DriveGrants.fromJsonObject(JSONObject("""{"version":1,"grants":"nope"}""")))
    }

    @Test
    fun aBrokenEntryIsDroppedAndTheRestKept() {
        val text = """{"version":1,"grants":[{"uri":"","name":"x","at":1},{"uri":"content://a/tree/b","name":"B","at":2},{"name":"no uri"}]}"""
        val g = DriveGrants.fromJsonObject(JSONObject(text))
        assertEquals(listOf("content://a/tree/b"), g.grants.map { it.treeUri })
    }

    @Test
    fun theStoreSurvivesARestart() {
        val file = File(tmp.root, "drives.json")
        DriveStores.grantsAt(file, now).update { it.add(usb) }
        assertEquals(listOf(usb), DriveStores.grantsAt(file, now).flow.value.grants)
    }

    @Test
    fun aFileFromANewerVersionIsReadButNeverWrittenOver() {
        val file = File(tmp.root, "drives.json")
        val newer = """{"version":${DriveGrants.VERSION + 1},"grants":[{"uri":"${usb.treeUri}","name":"Drive","at":1}]}"""
        file.writeText(newer)
        val store = DriveStores.grantsAt(file, now)
        assertEquals(1, store.flow.value.grants.size)
        store.update { it.add(dcim) }
        assertEquals(newer, file.readText())
    }

    @Test
    fun aDamagedFileIsKeptAsBakAndStartsEmpty() {
        val file = File(tmp.root, "drives.json")
        file.writeText("{ not json")
        val store = DriveStores.grantsAt(file, now)
        assertTrue(store.flow.value.grants.isEmpty())
        assertTrue(File(tmp.root, "drives.json.bak").exists())
    }

    // ---- when the system's grant may be given back

    @Test
    fun aGrantIsReleasedOnlyWhenNothingElseUsesIt() {
        val drives = DriveGrants().add(usb)
        // Removed from the list, and not the backup destination: release.
        assertTrue(DriveGrants.canRelease(dcim.treeUri, drives, backupTree = null))
        // Still in the list: keep.
        assertFalse(DriveGrants.canRelease(usb.treeUri, drives, backupTree = null))
        // The backup destination writes there: keep it.
        assertFalse(DriveGrants.canRelease(dcim.treeUri, drives, backupTree = dcim.treeUri))
    }

    @Test
    fun aGrantHasAWorkingNameWhenTheDriveGaveNone() {
        assertNotNull(DriveGrants.nameFor("content://com.android.externalstorage.documents/tree/1234-ABCD%3A", null))
        assertEquals("Holiday", DriveGrants.nameFor("content://com.android.externalstorage.documents/tree/1234-ABCD%3A", "  Holiday "))
        assertEquals("Drive 1234-ABCD", DriveGrants.nameFor("content://com.android.externalstorage.documents/tree/1234-ABCD%3A", " "))
    }
}
