package com.markfoundry.gallery.ui.albums

import com.markfoundry.gallery.actions.FolderOutcome
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.ms
import com.markfoundry.gallery.domain.OrganizeFixtures.zone
import com.markfoundry.gallery.domain.VirtualAlbums
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumTargetsTest {
    private val camera = item(1, path = "DCIM/Camera/", bucket = "Camera")
    private val camera2 = item(2, path = "DCIM/Camera/", bucket = "Camera")
    private val shot = item(3, path = "Pictures/Screenshots/", bucket = "Screenshots")
    private val download = item(4, path = "Download/", bucket = "Download")
    private val docs = item(5, path = "Documents/Scans/", bucket = "Scans")
    private val folders = Albums.from(listOf(camera, camera2, shot, download, docs))
    private val mine = VirtualAlbums().create("x", "Mine", listOf(camera), 0).first.resolve(listOf(camera))

    @Test
    fun aMoveNeverOffersDownloadOrDocumentsAndACopyDoes() {
        val move = FolderTargets.choices(folders + mine, listOf(shot), move = true, hidden = emptySet()).map { it.key }
        assertEquals(listOf("DCIM/Camera/"), move)
        val copy = FolderTargets.choices(folders + mine, listOf(shot), move = false, hidden = emptySet()).map { it.key }.toSet()
        assertEquals(setOf("DCIM/Camera/", "Download/", "Documents/Scans/"), copy)
        assertTrue(FolderTargets.leftOutForMove(folders, emptySet()))
        assertFalse(FolderTargets.leftOutForMove(folders.filterNot { it.key == "Download/" || it.key == "Documents/Scans/" }, emptySet()))
    }

    @Test
    fun theFolderEveryItemIsInAlreadyAndHiddenFoldersAreLeftOut() {
        val choices = FolderTargets.choices(folders, listOf(camera, camera2), move = false, hidden = setOf("Download/")).map { it.key }.toSet()
        assertEquals(setOf("Pictures/Screenshots/", "Documents/Scans/"), choices)
        // A mixed selection may still go to a folder some of it is in.
        assertTrue("DCIM/Camera/" in FolderTargets.choices(folders, listOf(camera, shot), move = true, hidden = emptySet()).map { it.key })
    }

    @Test
    fun theTopOfStorageIsNeverATarget() {
        val loose = item(6, path = "/", bucket = "")
        val withRoot = Albums.from(listOf(camera, shot, loose))
        assertTrue(withRoot.any { it.path.trim('/').isEmpty() })
        for (move in listOf(true, false)) {
            assertEquals(setOf("DCIM/Camera/", "Pictures/Screenshots/"), FolderTargets.choices(withRoot, listOf(download), move, emptySet()).map { it.key }.toSet())
        }
    }

    @Test
    fun folderNamesAreCheckedAndGoUnderPictures() {
        assertNull(FolderNames.problem("  Trips 2026 "))
        assertEquals("Pictures/Trips 2026/", FolderNames.pathFor("  Trips 2026 "))
        assertNotNull(FolderNames.problem("   "))
        assertNotNull(FolderNames.problem("a/b"))
        assertNotNull(FolderNames.problem(".."))
        assertNotNull(FolderNames.problem(".hidden"))
        assertNotNull(FolderNames.problem("what?"))
        assertNotNull(FolderNames.problem("x".repeat(FolderNames.MAX + 1)))
    }

    @Test
    fun transferResultsSayHowFarItGot() {
        val five = List(5) { item(it.toLong()) }
        assertEquals("Moved 5 items to Trips", AlbumText.transfer(FolderOutcome(five, 5), move = true, folder = "Trips"))
        assertEquals("Copied 1 item to Trips", AlbumText.transfer(FolderOutcome(five.take(1), 1), move = false, folder = "Trips"))
        assertEquals("Moved 2 of 5 items to Trips", AlbumText.transfer(FolderOutcome(five.take(2), 5, stopped = true), move = true, folder = "Trips"))
        assertEquals("Moved 3 of 5 items to Trips. 2 could not go there.", AlbumText.transfer(FolderOutcome(five.take(3), 5, failed = 2), move = true, folder = "Trips"))
        assertEquals("Already in Trips", AlbumText.transfer(FolderOutcome(emptyList(), 2, skipped = 2), move = true, folder = "Trips"))
        assertNull("a declined dialog is its own answer", AlbumText.transfer(FolderOutcome(emptyList(), 5, declined = 5), move = true, folder = "Trips"))
        assertEquals(
            "Could not ask Android to move 5 items. Try fewer at once.",
            AlbumText.transfer(FolderOutcome(emptyList(), 5, couldNotAsk = 5), move = true, folder = "Trips"),
        )
        assertEquals(
            "Moved 3 of 5 items to Trips. Could not ask about the other 2. Try fewer at once.",
            AlbumText.transfer(FolderOutcome(five.take(3), 5, couldNotAsk = 2), move = true, folder = "Trips"),
        )
        assertEquals(
            "Could not move to Movies. That folder does not take these files.",
            AlbumText.transfer(FolderOutcome(emptyList(), 2, failed = 2), move = true, folder = "Movies"),
        )
        assertEquals("one already there is simply skipped", "Moved 4 items to Trips", AlbumText.transfer(FolderOutcome(five.take(4), 5, skipped = 1), move = true, folder = "Trips"))
    }

    @Test
    fun theVaultConfirmCountsWhatMovesAndWarnsForAnAlbumOfYourOwn() {
        val items = listOf(item(1), item(2), item(3, video = true))
        assertEquals("Move 3 items to the Vault?", AlbumText.vaultTitle(3))
        val body = AlbumText.vaultBody(items, "Camera", virtual = false)
        assertTrue(body, body.startsWith("2 photos, 1 video from Camera."))
        assertTrue(body.contains("Trash for 30 days"))
        assertTrue(AlbumText.vaultBody(items, "Goa", virtual = true).contains("leave their folders and your other albums"))
    }

    @Test
    fun aNewAlbumIsNamedAfterItsMonthAndNeverClashes() {
        val dec = listOf(item(1, takenMs = ms(2026, 12, 3)), item(2, takenMs = ms(2026, 12, 20)))
        assertEquals("December 2026", AlbumText.suggestName(dec, VirtualAlbums(), zone, Locale.ENGLISH))
        val taken = VirtualAlbums().create("a", "December 2026", dec, 0).first.create("b", "December 2026 2", dec, 0).first
        assertEquals("December 2026 3", AlbumText.suggestName(dec, taken, zone, Locale.ENGLISH))
        assertEquals("New album", AlbumText.suggestName(listOf(item(9, takenMs = 0)), VirtualAlbums(), zone, Locale.ENGLISH))
    }

    @Test
    fun anAlbumMadeFromTheLibraryTabStartsEmptyAndUndoTakesItAway() {
        // core-20: "+" on the Library tab names an album with no photos in it yet.
        val none = emptyList<com.markfoundry.gallery.data.MediaItem>()
        assertEquals("New album", AlbumText.suggestName(none, VirtualAlbums(), zone, Locale.ENGLISH))
        val (albums, change) = VirtualAlbums().create("a", "Goa trip", none, 5)
        assertTrue(change.created)
        assertTrue(change.added.isEmpty())
        assertEquals(1, albums.albums.size)
        assertEquals("New album 2", AlbumText.suggestName(none, VirtualAlbums().create("b", "New album", none, 5).first, zone, Locale.ENGLISH))
        assertEquals(0, albums.undo(change).albums.size)
        assertEquals("Created Goa trip", AlbumText.created("Goa trip"))
        assertEquals("The album goes.", AlbumText.deleteBody(0))
        assertEquals("The album goes. Its 3 items stay in Photos and in their folders.", AlbumText.deleteBody(3))
        assertEquals("New album", AlbumText.NEW_ALBUM)
    }

    @Test
    fun addCopyNamesTheCount() {
        assertEquals("Added 1 item to Goa", AlbumText.added(1, "Goa"))
        assertEquals("Removed 3 items from Goa", AlbumText.removed(3, "Goa"))
    }
}
