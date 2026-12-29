package com.markfoundry.gallery.ui.albums

import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.domain.VirtualAlbums
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which albums "Merge into another album" offers and what its confirm says (b46). The options sheet opens only for an
 * album in the Library grid (a device folder or an album of the user's own); built-in collections (Favourites, Videos,
 * Screenshots, Recently added, Trash, Memories) and the Vault are row cards or tools, never an `Album`, so the entry
 * cannot appear for them. What decides it for an album is [MergeTargets.offered].
 */
class MergeTargetsTest {
    private val camera = item(1, path = "DCIM/Camera/", bucket = "Camera")
    private val shot = item(2, path = "Pictures/Screenshots/", bucket = "Screenshots")
    private val trip = item(3, path = "Pictures/Trips/", bucket = "Trips", video = true)
    private val download = item(4, path = "Download/", bucket = "Download")
    private val docs = item(5, path = "Documents/Scans/", bucket = "Scans")
    private val loose = item(6, path = "/", bucket = "")
    private val folders = Albums.from(listOf(camera, shot, trip, download, docs, loose))
    private val own = VirtualAlbums()
        .create("goa", "Goa", listOf(camera, trip), 0).first
        .create("family", "Family", listOf(shot), 0).first
    private val mine = own.resolve(listOf(camera, shot, trip))
    private val all = folders + mine

    private fun folder(key: String) = folders.first { it.key == key }

    private fun mine(key: String) = mine.first { it.key == VirtualAlbums.keyOf(key) }

    @Test
    fun anAlbumOfYourOwnMergesOnlyIntoYourOtherAlbums() {
        assertEquals(listOf(VirtualAlbums.keyOf("family")), MergeTargets.choices(mine("goa"), all).map { it.key })
        assertTrue(MergeTargets.offered(mine("goa"), all))
    }

    @Test
    fun aFolderMergesOnlyIntoFoldersAMoveCanGoTo() {
        val choices = MergeTargets.choices(folder("DCIM/Camera/"), all).map { it.key }
        assertEquals("never itself, an album of your own, Download, Documents or the top of storage", listOf("Pictures/Screenshots/", "Pictures/Trips/"), choices)
    }

    @Test
    fun aFolderAMoveCannotGoToIsNeverMergedFromEither() {
        // Download, Documents, the top of storage and other apps' folders: the app could never move the files back.
        val whatsApp = item(11, path = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/", bucket = "WhatsApp Images")
        val withApps = folders + Albums.from(listOf(whatsApp))
        for (key in listOf("Download/", "Documents/Scans/", "/", whatsApp.relativePath)) {
            val source = withApps.first { it.key == key }
            assertFalse(key, MergeTargets.mergeable(source))
            assertTrue(key, MergeTargets.choices(source, withApps + mine).isEmpty())
            assertFalse("the sheet leaves the entry out for $key", MergeTargets.offered(source, withApps + mine))
            assertFalse("and never offers it as a target", key in MergeTargets.choices(folder("DCIM/Camera/"), withApps).map { it.key })
        }
        assertTrue(MergeTargets.mergeable(mine("goa")))
    }

    @Test
    fun aFolderIsOfferedOnlyWhereAndroidTakesEveryTypeInTheSource() {
        val movie = item(12, path = "Movies/Clips/", bucket = "Clips", video = true)
        val withMovies = folders + Albums.from(listOf(movie))
        assertEquals("photos never go to Movies", listOf("Pictures/Screenshots/", "Pictures/Trips/"), MergeTargets.choices(folder("DCIM/Camera/"), withMovies).map { it.key })
        assertTrue("videos may", "Movies/Clips/" in MergeTargets.choices(folder("Pictures/Trips/"), withMovies).map { it.key })
        val music = Albums.from(listOf(item(13, path = "Music/Covers/", bucket = "Covers")))
        assertTrue("an audio folder takes neither", MergeTargets.choices(folder("Pictures/Trips/"), folders + music).none { it.key == "Music/Covers/" })
    }

    @Test
    fun theEntryIsLeftOutWhenThereIsNoAlbumOfTheSameKindToMergeInto() {
        val alone = VirtualAlbums().create("solo", "Solo", listOf(camera), 0).first.resolve(listOf(camera))
        assertFalse("folders are never a target for an album of your own", MergeTargets.offered(alone.single(), folders + alone))
        val oneFolder = Albums.from(listOf(camera, download))
        assertFalse("Download takes no moves", MergeTargets.offered(oneFolder.first { it.key == "DCIM/Camera/" }, oneFolder + mine))
        assertTrue(MergeTargets.offered(folder("DCIM/Camera/"), folders))
    }

    @Test
    fun hiddenAlbumsAreOfferedAsTargetsWhereMoveToFolderLeavesThemOut() {
        val hidden = setOf("Pictures/Trips/")
        assertFalse("Pictures/Trips/" in FolderTargets.choices(folders, listOf(camera), move = true, hidden = hidden).map { it.key })
        assertTrue("Pictures/Trips/" in MergeTargets.choices(folder("DCIM/Camera/"), all).map { it.key })
    }

    @Test
    fun aFolderGoneBetweenThePickerAndTheConfirmMovesNothingAndIsNamed() {
        val source = folder("DCIM/Camera/")
        val target = folder("Pictures/Trips/")
        val noTarget = MergeTargets.folderMove(source, target, folders.filterNot { it.key == target.key })
        assertEquals(target, noTarget.gone)
        assertTrue(noTarget.items.isEmpty())
        val noSource = MergeTargets.folderMove(source, target, folders.filterNot { it.key == source.key })
        assertEquals(source, noSource.gone)
        assertTrue(noSource.items.isEmpty())
    }

    @Test
    fun aConfirmedFolderMergeMovesTheSourcesFilesAsTheyAreNow() {
        val picked = folder("DCIM/Camera/")
        val later = item(10, path = "DCIM/Camera/", bucket = "Camera")
        val now = Albums.from(listOf(later, camera, shot, trip))
        val move = MergeTargets.folderMove(picked, folder("Pictures/Trips/"), now)
        assertEquals(null, move.gone)
        assertEquals("a photo taken since the picker goes too", listOf(10L, 1L), move.items.map { it.id })
        assertEquals("Pictures/Trips/", move.path)
    }

    @Test
    fun anAlbumOfYourOwnGoneSinceThePickerIsNamedTargetFirst() {
        val stillThere = own.delete(VirtualAlbums.keyOf("family")).first
        assertEquals(mine("family"), MergeTargets.gone(mine("goa"), mine("family")) { stillThere.byKey(it) != null })
        val noSource = own.delete(VirtualAlbums.keyOf("goa")).first
        assertEquals(mine("goa"), MergeTargets.gone(mine("goa"), mine("family")) { noSource.byKey(it) != null })
        assertEquals(null, MergeTargets.gone(mine("goa"), mine("family")) { own.byKey(it) != null })
        assertEquals("both gone: the target is named", mine("family"), MergeTargets.gone(mine("goa"), mine("family")) { false })
    }

    @Test
    fun thePickerRowsGiveTheCountTheFoldersPathAndSayWhenAnAlbumIsHidden() {
        assertEquals("2 items", AlbumText.mergeRow(mine("goa"), hidden = false))
        assertEquals("Hidden, 1 item", AlbumText.mergeRow(mine("family"), hidden = true))
        assertEquals("Pictures/Trips, 1", AlbumText.mergeRow(folder("Pictures/Trips/"), hidden = false))
        assertEquals("Hidden, Pictures/Trips, 1", AlbumText.mergeRow(folder("Pictures/Trips/"), hidden = true))
    }

    @Test
    fun theConfirmCountsPhotosAndVideosAndSaysWhatHappens() {
        assertEquals("Merge 1 photo and 1 video from Goa into Family?", AlbumText.mergeTitle(listOf(camera, trip), "Goa", "Family"))
        assertEquals("Merge 2 photos from Camera into Trips?", AlbumText.mergeTitle(listOf(camera, shot), "Camera", "Trips"))
        assertEquals("Merge 1 video from Trips into Camera?", AlbumText.mergeTitle(listOf(trip), "Trips", "Camera"))
        assertEquals("Merge Goa into Family?", AlbumText.mergeTitle(emptyList(), "Goa", "Family"))
        assertEquals("24 photos and 3 videos", AlbumText.photosAndVideos(24, 3))
        assertEquals(listOf("Goa goes away, and the photos stay where they are."), AlbumText.mergeLines(MergeFacts(own = true, from = "Goa", into = "Family")))
        assertEquals(listOf("The files move into Trips. There is no Undo for a move."), AlbumText.mergeLines(MergeFacts(own = false, from = "Camera", into = "Trips")))
        assertEquals("Merged Goa into Family", AlbumText.merged("Goa", "Family"))
        assertEquals("Family is no longer here. Nothing changed.", AlbumText.mergeGone("Family"))
        assertEquals("Merge into another album", AlbumText.MERGE)
    }

    @Test
    fun aHiddenSourceIntoAVisibleTargetAlwaysSaysThePhotosWillShow() {
        val own = AlbumText.mergeLines(MergeFacts(own = true, from = "Goa", into = "Family", fromHidden = true))
        assertEquals(listOf("Goa goes away, and the photos stay where they are.", "Goa is hidden. These photos will show in Family."), own)
        val folder = AlbumText.mergeLines(MergeFacts(own = false, from = "Screenshots", into = "Camera", fromHidden = true))
        assertEquals("Screenshots is hidden. These photos will show in Camera and in the timeline.", folder[1])
        assertEquals("both hidden: nothing new shows", 1, AlbumText.mergeLines(MergeFacts(own = true, from = "Goa", into = "Family", fromHidden = true, intoHidden = true)).size)
    }

    @Test
    fun aVisibleSourceIntoAHiddenTargetIsAllowedAndSaysSo() {
        assertEquals("Family is hidden. You will find it in Hidden albums.", AlbumText.mergeLines(MergeFacts(own = true, from = "Goa", into = "Family", intoHidden = true))[1])
        assertEquals(
            "Trips is hidden. These photos will leave the timeline and search.",
            AlbumText.mergeLines(MergeFacts(own = false, from = "Camera", into = "Trips", intoHidden = true))[1],
        )
    }

    @Test
    fun aBlurredFolderIntoOneThatIsNotSaysTheBlurGoesAndTrashedFilesAreCounted() {
        val lines = AlbumText.mergeLines(MergeFacts(own = false, from = "Camera", into = "Trips", fromBlurred = true, inTrash = 2))
        assertEquals(listOf("The files move into Trips. There is no Undo for a move.", "Thumbnails in Camera are blurred. In Trips they will not be.", "2 items in Trash stay behind."), lines)
        assertEquals("both blurred: nothing to say", 1, AlbumText.mergeLines(MergeFacts(own = false, from = "Camera", into = "Trips", fromBlurred = true, intoBlurred = true)).size)
    }

    @Test
    fun theFactsComeFromTheAlbumPrefsTheBlurAndTheTrash() {
        val prefs = AlbumPrefs().hide("DCIM/Camera/").rename(folder("Pictures/Trips/"), "Holidays")
        val blur = PrivateFolders(setOf("DCIM/Camera/"))
        val trashed = listOf(item(7, path = "DCIM/Camera/"), item(8, path = "DCIM/Camera/"), item(9, path = "Pictures/Trips/"))
        val facts = MergeFacts.of(folder("DCIM/Camera/"), folder("Pictures/Trips/"), prefs, blur, trashed)
        assertEquals(MergeFacts(own = false, from = "Camera", into = "Holidays", fromHidden = true, fromBlurred = true, inTrash = 2), facts)
        val ownFacts = MergeFacts.of(mine("goa"), mine("family"), AlbumPrefs().hide(VirtualAlbums.keyOf("family")), blur, trashed)
        assertEquals("an album of your own leaves nothing in Trash behind", MergeFacts(own = true, from = "Goa", into = "Family", intoHidden = true), ownFacts)
    }
}
