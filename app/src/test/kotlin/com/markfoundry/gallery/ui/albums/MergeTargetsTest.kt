package com.markfoundry.gallery.ui.albums

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupConfig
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

    private val neverTargets = listOf(
        item(20, path = "Music/Covers/", bucket = "Covers"),
        item(21, path = "Telegram/Telegram Images/", bucket = "Telegram Images"),
        item(22, path = "WhatsApp/Media/WhatsApp Images/", bucket = "WhatsApp Images"),
        item(23, path = "Movies/Stills/", bucket = "Stills"),
    )

    @Test
    fun aFolderThatIsNeverATargetIsNeverASource() {
        // Review 2, P1 (the reviewer's probe): nothing could move the files back into these.
        val all = Albums.from(listOf(camera, shot, trip) + neverTargets)
        val everTarget = all.flatMap { s -> MergeTargets.choices(s, all).map { it.key } }.toSet()
        val bad = neverTargets.map { it.relativePath }.filter { k -> k !in everTarget && MergeTargets.offered(all.first { it.key == k }, all) }
        assertEquals(emptyList<String>(), bad)
    }

    @Test
    fun anAudioFolderAnOldAppFolderAtTheTopAndAPhotoInMoviesAreNeitherSourceNorTarget() {
        val all = Albums.from(listOf(camera, shot, trip) + neverTargets)
        for (k in neverTargets.map { it.relativePath }) {
            val folder = all.first { it.key == k }
            assertFalse(k, MergeTargets.mergeable(folder))
            assertFalse("no merge entry for $k", MergeTargets.offered(folder, all))
            assertTrue("never a target: $k", all.none { s -> k in MergeTargets.choices(s, all).map { it.key } })
        }
    }

    @Test
    fun aFolderOfVideosOutsideDcimPicturesAndMoviesIsNeitherSourceNorTarget() {
        val videos = listOf(
            item(30, path = "WhatsApp/Media/WhatsApp Video/", bucket = "WhatsApp Video", video = true),
            item(31, path = "Download/Clips/", bucket = "Clips", video = true),
            item(32, path = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/", bucket = "WhatsApp Video", video = true),
            item(33, path = "/", bucket = "", video = true),
        )
        val all = Albums.from(listOf(camera, shot, trip) + videos)
        for (k in videos.map { it.relativePath }) {
            assertFalse("no merge entry for $k", MergeTargets.offered(all.first { it.key == k }, all))
            assertFalse("never a target for videos: $k", k in MergeTargets.choices(folder("Pictures/Trips/"), all).map { it.key })
        }
    }

    @Test
    fun aMoviesFolderHoldingAPhotoTakesNoVideosEither() {
        // The same rule on both sides: a folder that could not take its own files back is no target for anything.
        val mixed = listOf(item(24, path = "Movies/Mixed/", bucket = "Mixed"), item(25, path = "Movies/Mixed/", bucket = "Mixed", video = true))
        val clips = item(26, path = "Movies/Clips/", bucket = "Clips", video = true)
        val all = Albums.from(listOf(camera, shot, trip, clips) + mixed)
        assertEquals(listOf("Movies/Clips/"), MergeTargets.choices(folder("Pictures/Trips/"), all).map { it.key }.filter { it.startsWith("Movies/") })
        assertFalse(MergeTargets.offered(all.first { it.key == "Movies/Mixed/" }, all))
        assertTrue("a Movies folder of videos is a source", MergeTargets.offered(all.first { it.key == "Movies/Clips/" }, all))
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
        assertEquals("No other album to merge into now.", AlbumText.NO_MERGE_TARGET)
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
        val facts = MergeFacts.of(folder("DCIM/Camera/"), folder("Pictures/Trips/"), prefs, blur, trashed, own, BackupConfig())
        assertEquals(MergeFacts(own = false, from = "Camera", into = "Holidays", joining = listOf(camera), fromHidden = true, fromBlurred = true, inTrash = 2), facts)
        val ownFacts = MergeFacts.of(mine("goa"), mine("family"), AlbumPrefs().hide(VirtualAlbums.keyOf("family")), blur, trashed, own, BackupConfig())
        assertEquals(MergeFacts(own = true, from = "Goa", into = "Family", joining = listOf(camera, trip), intoHidden = true), ownFacts)
        assertEquals("1 item in Trash stays behind.", AlbumText.mergeLines(facts.copy(inTrash = 1)).last())
    }

    @Test
    fun anOwnMergeCountsOnlyThePhotosNewToTheTargetAndSaysWhatComesAlongFromTrash() {
        // Review P2 4: a photo Family holds already is not counted as joining, and one in Trash comes along, said apart.
        val inTrash = item(14)
        val albums = VirtualAlbums().create("goa", "Goa", listOf(camera, shot, trip, inTrash), 0).first.create("family", "Family", listOf(shot), 0).first
        val shown = albums.resolve(listOf(camera, shot, trip))
        fun of(key: String) = shown.first { it.key == VirtualAlbums.keyOf(key) }
        val drive = BackupConfig(treeUri = "content://tree")
        val facts = MergeFacts.of(of("goa"), of("family"), AlbumPrefs(), PrivateFolders(), listOf(inTrash), albums, drive)
        assertEquals(listOf(1L, 3L), facts.joining.map { it.id })
        assertEquals(1, facts.held)
        assertEquals(1, facts.inTrash)
        assertEquals("an album of your own moves no file, so the backup is not told about", MergeBackup.NONE, facts.backup)
        assertEquals("Merge 1 photo and 1 video from Goa into Family?", AlbumText.mergeTitle(facts.joining, facts.from, facts.into))
        assertEquals(
            listOf("Goa goes away, and the photos stay where they are.", "1 is already in Family.", "1 item in Trash comes along too."),
            AlbumText.mergeLines(facts),
        )
        assertEquals("2 items in Trash come along too.", AlbumText.mergeLines(facts.copy(held = 0, inTrash = 2)).last())
        assertEquals("3 are already in Family.", AlbumText.mergeLines(facts.copy(held = 3, inTrash = 0)).last())

        val same = VirtualAlbums().create("goa", "Goa", listOf(shot), 0).first.create("family", "Family", listOf(shot), 0).first
        val both = same.resolve(listOf(shot))
        val none = MergeFacts.of(both[0], both[1], AlbumPrefs(), PrivateFolders(), emptyList(), same, drive)
        assertEquals("Merge Goa into Family?", AlbumText.mergeTitle(none.joining, none.from, none.into))
        assertEquals("Family already has every photo in Goa.", AlbumText.mergeLines(none)[1])
    }

    /** Goa of [members] (shown are those in the library: [camera], [shot], [trip]) and Family of [family], as the confirm sees them. */
    private fun ownFacts(members: List<MediaItem>, family: List<MediaItem>, trashed: List<MediaItem>): MergeFacts {
        val albums = VirtualAlbums().create("goa", "Goa", members, 0).first.create("family", "Family", family, 0).first
        val shown = albums.resolve(listOf(camera, shot, trip))
        fun of(key: String) = shown.first { it.key == VirtualAlbums.keyOf(key) }
        return MergeFacts.of(of("goa"), of("family"), AlbumPrefs(), PrivateFolders(), trashed, albums, BackupConfig())
    }

    @Test
    fun everyPhotoIsSaidOnlyWhenNothingElseComesAlong() {
        // Review 2, P3 2 (probe probeEveryPhotoHeldButTrashComesAlongIsNotSaidAsEveryPhoto).
        val inTrash = item(14)
        val facts = ownFacts(listOf(shot, inTrash), family = listOf(shot), trashed = listOf(inTrash))
        assertEquals(
            listOf("Goa goes away, and the photos stay where they are.", "1 is already in Family.", "1 item in Trash comes along too."),
            AlbumText.mergeLines(facts),
        )
    }

    @Test
    fun membersNotOnThisPhoneNowAreCountedAndComeAlong() {
        val away = listOf(item(15), item(16))
        val facts = ownFacts(listOf(camera) + away, family = listOf(shot), trashed = emptyList())
        assertEquals(2, facts.missing)
        assertEquals("2 items not on this phone now come along too.", AlbumText.mergeLines(facts).last())
        assertEquals("1 item not on this phone now comes along too.", AlbumText.mergeLines(facts.copy(missing = 1)).last())
        val allAway = ownFacts(away, family = listOf(shot), trashed = emptyList())
        assertEquals("Merge Goa into Family?", AlbumText.mergeTitle(allAway.joining, allAway.from, allAway.into))
        assertFalse(AlbumText.mergeLines(allAway).any { "every photo" in it })
    }

    @Test
    fun aTrashedPhotoTheTargetHoldsAlreadyIsCountedOnceAsHeld() {
        val inTrash = item(14)
        val facts = ownFacts(listOf(camera, inTrash), family = listOf(inTrash), trashed = listOf(inTrash))
        assertEquals(0, facts.inTrash)
        assertEquals(1, facts.held)
        assertEquals(listOf("Goa goes away, and the photos stay where they are.", "1 is already in Family."), AlbumText.mergeLines(facts))
    }

    @Test
    fun eachMemberOfTheSourceIsCountedOnceHeldJoiningInTrashOrNotHere() {
        val inTrash = listOf(item(14), item(17))
        val away = item(15)
        val members = listOf(camera, shot, trip, away) + inTrash
        val facts = ownFacts(members, family = listOf(shot, inTrash[0]), trashed = inTrash)
        assertEquals(listOf(2, 2, 1, 1), listOf(facts.held, facts.joining.size, facts.inTrash, facts.missing))
        assertEquals(members.size, facts.held + facts.joining.size + facts.inTrash + facts.missing)
    }

    @Test
    fun cameraIntoAFolderTheBackupDoesNotTakeIsNotToldItIsStoredAgain() {
        // Review 2, P2 2 (probe probeCameraBackedUpIntoAFolderThatIsNotIsNotToldItIsStoredAgain): the backup takes Camera only.
        val facts = MergeFacts.of(folder("DCIM/Camera/"), folder("Pictures/Trips/"), AlbumPrefs(), PrivateFolders(), emptyList(), VirtualAlbums(), BackupConfig(treeUri = "content://tree"))
        assertFalse(AlbumText.mergeLines(facts).any { "stores the moved files again" in it })
    }

    @Test
    fun neitherFolderBackedUpSaysNothingAboutTheBackup() {
        // Review 2, P2 2 (probe probeNeitherFolderBackedUpSaysNothingAboutTheBackup).
        val facts = MergeFacts.of(folder("Pictures/Screenshots/"), folder("Pictures/Trips/"), AlbumPrefs(), PrivateFolders(), emptyList(), VirtualAlbums(), BackupConfig(cloudTarget = "bucket"))
        assertEquals(listOf("The files move into Trips. There is no Undo for a move."), AlbumText.mergeLines(facts))
    }

    private fun backupLines(from: String, into: String, config: BackupConfig, blur: PrivateFolders = PrivateFolders()) =
        AlbumText.mergeLines(MergeFacts.of(folder(from), folder(into), AlbumPrefs(), blur, emptyList(), own, config))

    private val both = setOf("DCIM/Camera/", "Pictures/Trips/")

    @Test
    fun aFolderMergeSaysTheBackupStoresTheFilesAgainOnlyWhereItFilesByFolder() {
        val again = listOf("The files move into Trips. There is no Undo for a move.", "Your backup follows folders, so it stores the moved files again.")
        assertEquals("the cloud keys each file by its folder", again, backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(cloudTarget = "bucket", albums = both)))
        assertEquals(
            "a drive like on this phone",
            again,
            backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(treeUri = "content://tree", albums = both, arrangement = BackupArrangement.MIRROR)),
        )
        assertEquals(
            "a drive by date finds the same bytes in the same month and stores nothing new",
            1,
            backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(treeUri = "content://tree", albums = both)).size,
        )
        assertEquals("folder keys are matched as the backup matches them", again, backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(cloudTarget = "bucket", albums = setOf("dcim/camera", "Pictures/Trips"))))
    }

    @Test
    fun aFolderMergeOutOfABackedUpFolderSaysTheFilesStopBeingBackedUp() {
        assertEquals(
            listOf("The files move into Trips. There is no Undo for a move.", "Trips is not in your backup, so the moved files stop being backed up."),
            backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(cloudTarget = "bucket")),
        )
    }

    @Test
    fun aFolderMergeSaysNothingAboutTheBackupWhenNeitherFolderIsTakenOrOnlyTheTargetIs() {
        val plain = listOf("The files move into Camera. There is no Undo for a move.")
        assertEquals("no backup set up", plain, backupLines("Pictures/Screenshots/", "DCIM/Camera/", BackupConfig(albums = both)))
        assertEquals("only the target taken: backed up as any new files are", plain, backupLines("Pictures/Screenshots/", "DCIM/Camera/", BackupConfig(cloudTarget = "bucket")))
    }

    @Test
    fun cloudCopiesStayUnblurredIsSaidOnlyWhenTheSourceHasCopiesInTheCloud() {
        val blurTrips = PrivateFolders(setOf("Pictures/Trips/"))
        assertEquals(
            listOf(
                "The files move into Trips. There is no Undo for a move.",
                "Trips is not in your backup, so the moved files stop being backed up.",
                "Copies already in your cloud backup stay unblurred.",
            ),
            backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(cloudTarget = "bucket"), blurTrips),
        )
        assertEquals("a drive keeps no blur flag", 2, backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(treeUri = "content://tree"), blurTrips).size)
        assertEquals("a source never backed up has no copies", 1, backupLines("Pictures/Screenshots/", "Pictures/Trips/", BackupConfig(cloudTarget = "bucket"), blurTrips).size)
        val bothBlurred = PrivateFolders(setOf("DCIM/Camera/", "Pictures/Trips/"))
        assertEquals("both blurred: nothing about the blur", 2, backupLines("DCIM/Camera/", "Pictures/Trips/", BackupConfig(cloudTarget = "bucket"), bothBlurred).size)
    }
}
