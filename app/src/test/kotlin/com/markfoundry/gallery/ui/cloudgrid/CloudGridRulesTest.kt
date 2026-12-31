package com.markfoundry.gallery.ui.cloudgrid

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.cloudgrid.CloudHidden
import com.markfoundry.gallery.cloudgrid.GridFilter
import com.markfoundry.gallery.cloudgrid.MovedTiles
import com.markfoundry.gallery.cloudgrid.gridId
import com.markfoundry.gallery.cloudgrid.moved
import com.markfoundry.gallery.cloudgrid.phoneFile
import com.markfoundry.gallery.ui.components.SelectionState
import com.markfoundry.gallery.ui.components.TileActions
import com.markfoundry.gallery.ui.components.showsLength
import com.markfoundry.gallery.ui.components.tileAccessibilityActions
import com.markfoundry.gallery.ui.components.tileDescription
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import java.io.File
import java.time.ZoneOffset
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a tap opens, what the selection bar offers, the words, the removed set, and the loader's promise of no disk cache. */
class CloudGridRulesTest {
    private val local = listOf(phoneFile(1, id = 11), phoneFile(3, id = 13), phoneFile(5, id = 15))
    private val tiles = MovedTiles.of(listOf(moved(2), moved(4)), local)

    /** Newest first: phone 1, cloud 2, phone 3, cloud 4, phone 5. */
    private val list = MovedTiles.merged(local, tiles, GridFilter.ALL).sortedByDescending { it.takenMs }

    @Test
    fun aPhoneFileOpensTheMainViewerAmongThePhoneFilesOnly() {
        val open = CloudGridRules.open(list, 2, tiles) as GridOpen.Phone
        assertEquals(local, open.items)
        assertEquals(1, open.index)
        assertTrue("the main viewer never gets a photo that is not on the phone", open.items.none { it.isCloudOnly })
        val plain = CloudGridRules.open(local, 2, MovedTiles.EMPTY) as GridOpen.Phone
        assertTrue("with nothing moved the very list is opened", plain.items === local && plain.index == 2)
    }

    @Test
    fun aMovedPhotoOpensTheCloudViewerAmongTheMovedOnes() {
        val open = CloudGridRules.open(list, 3, tiles) as GridOpen.Cloud
        assertEquals(listOf(gridId(2), gridId(4)), open.ids)
        assertEquals(1, open.index)
        assertNull("a tile the tiles do not know opens nothing", CloudGridRules.open(list, 3, MovedTiles.EMPTY))
        assertNull(CloudGridRules.open(list, 99, tiles))
    }

    @Test
    fun removeFromPhotosIsOnOnlyWhenEveryChosenItemIsAMovedPhoto() {
        assertTrue(CloudGridRules.canRemove(tiles.items))
        assertFalse(CloudGridRules.canRemove(tiles.items + local[0]))
        assertFalse(CloudGridRules.canRemove(emptyList()))
        assertTrue(CloudGridRules.anyCloud(local + tiles.items[0]))
        assertFalse(CloudGridRules.anyCloud(local))
    }

    @Test
    fun aMovedPhotoOffersPutBackOnlyWhileInTrashThenRemoveFromPhotosAndNoActionOnAFileThatIsNotThere() {
        val trashed = MovedTiles.of(listOf(moved(1, media = 41, trashUntil = 99)), emptyList()).inTrash(gridId(1))!!
        var back = 0L
        var removed = 0
        assertEquals(listOf("Remove from Photos"), CloudGridRules.first(null, { back = it.id }) { removed++ }.map { it.label })
        val first = CloudGridRules.first(trashed, { back = it.id }) { removed++ }
        assertEquals(listOf("Put back on this phone", "Remove from Photos"), first.map { it.label })
        first[0].onClick()
        assertEquals(41L, back)
        first[1].onClick()
        assertEquals(1, removed)
        // The original is not on this phone: the viewer opened from Photos offers nothing that would need the file.
        val labels = first.map { it.label.lowercase() }
        for (word in listOf("edit", "rotate", "delete", "vault", "trash")) assertTrue(word, labels.none { word in it })
    }

    @Test
    fun theViewerClosesOnlyWhenAReadThatWorkedSaysThePhotoIsNoTile() {
        assertTrue(CloudGridRules.closes(read = true, stillATile = false))
        assertFalse("still a tile: the dialog was declined", CloudGridRules.closes(read = true, stillATile = true))
        assertFalse("a failed read shows no tile at all: not an answer", CloudGridRules.closes(read = false, stillATile = false))
    }

    /** Right after a move every photo is still in this phone's Trash: its tile is its own thumbnail, with no network and no kept preview. */
    @Test
    fun aTileOfAPhotoStillInTrashIsDrawnFromThePhonesOwnFile() {
        val record = moved(1, media = 41, trashUntil = 99)
        val inTrash = MovedTiles.of(listOf(record), emptyList(), trash = listOf(phoneFile(1, id = 41))).items[0]
        val own = CloudGridRules.ownThumb(inTrash, failed = false)!!
        assertEquals("the library id it had", 41L, own.id)
        assertFalse(own.isCloudOnly)
        assertNull("Trash was emptied under it: the kept preview is the tile", CloudGridRules.ownThumb(inTrash, failed = true))
        val freed = MovedTiles.of(listOf(moved(2)), emptyList()).items[0]
        assertNull("gone from the phone", CloudGridRules.ownThumb(freed, failed = false))
        assertNull(CloudGridRules.ownThumb(phoneFile(3, id = 13), failed = false))
        // After the system rebuilt its media list the record's id can be another file's: only a Trash file of this photo's size and
        // date is this photo. Anything else draws the kept preview, never that other file.
        fun tile(trash: List<MediaItem>, local: List<MediaItem> = emptyList()) = MovedTiles.of(listOf(record), local, trash = trash).items[0]
        assertNull("Trash has no file under that id", CloudGridRules.ownThumb(tile(emptyList()), failed = false))
        assertNull("another file's id now", CloudGridRules.ownThumb(tile(listOf(phoneFile(7, id = 41))), failed = false))
        assertNull("another size", CloudGridRules.ownThumb(tile(listOf(phoneFile(1, id = 41, size = 77))), failed = false))
        assertNull("another date", CloudGridRules.ownThumb(tile(listOf(phoneFile(1, id = 41).copy(takenMs = 5))), failed = false))
        assertNull("the same file under another id", CloudGridRules.ownThumb(tile(listOf(phoneFile(1, id = 42))), failed = false))
        // A library file has that id now: the tile keeps its own key and is never drawn from it, whatever Trash says.
        val reused = tile(listOf(phoneFile(1, id = 41)), local = listOf(phoneFile(9, id = 41)))
        assertNull(reused.cloud!!.gridKey)
        assertFalse("that id is the library file's now", reused.cloud!!.ownFile)
        assertNull(CloudGridRules.ownThumb(reused, failed = false))
        assertNull("a key that is not the id", CloudGridRules.ownThumb(inTrash.copy(cloud = inTrash.cloud!!.copy(gridKey = 5)), failed = false))
        // Text only: the tile asks this rule, and the grid is given what Trash holds.
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
        assertTrue("val own = if (moved) CloudGridRules.ownThumb(item, ownFailed?.value ?: true) else null" in java.io.File(main, "ui/components/MediaTile.kt").readText())
        assertTrue("            trash = _trashed,\n" in java.io.File(main, "data/LibraryViewModel.kt").readText())
    }

    @Test
    fun theViewerIsToldWhichPhotosThisPhoneVouchesForAndTheRemoveQuestionSaysWhatIsTrue() {
        assertTrue(CloudGridRules.expected(isTile = true, lost = false))
        assertFalse("a copy the look after the move found missing", CloudGridRules.expected(isTile = true, lost = true))
        assertFalse("no tile: nothing this phone knows of", CloudGridRules.expected(isTile = false, lost = false))
        assertEquals("It stays in your cloud and in the Cloud library, where you can show it in the Photos tab again. No file is deleted.", CloudGridText.removeBody(lost = false))
        assertEquals("Its copy is no longer in your cloud. This only takes it out of the Photos tab.", CloudGridText.removeBody(lost = true))
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
        assertTrue("text = { Text(CloudGridText.removeBody(timeline.tiles.lost(id))) }," in java.io.File(main, "ui/cloudgrid/CloudGridUi.kt").readText())
        // Text only: Photos draws the line for photos that cannot be shown, with the way to the Back up page.
        val tab = java.io.File(main, "ui/library/PhotosTab.kt").readText()
        assertTrue("if (chips.isNotEmpty() || timeline.unshown > 0) {" in tab)
        assertTrue("if (timeline.unshown > 0) com.markfoundry.gallery.ui.cloudgrid.UnshownLine(timeline.unshown) { onOpenRoute(com.markfoundry.gallery.ui.Route.BACKUP) }" in tab)
    }

    @Test
    fun theGridSaysWhenMovedPhotosCannotBeShown() {
        assertEquals("1 photo in your cloud cannot be shown now. Tap to open Back up.", CloudGridText.unshown(1))
        assertEquals("14,800 photos in your cloud cannot be shown now. Tap to open Back up.", CloudGridText.unshown(14_800))
    }

    /** A cloud tile among the chosen always gets the cloud bar: the usual bar's Share, Trash and Vault never see an item with no file. */
    @Test
    fun aChosenCloudTileNeverReachesTheUsualSelectionBar() {
        val local = listOf(phoneFile(1, id = 11), phoneFile(3, id = 13))
        val tiles = MovedTiles.of(listOf(moved(2)), local)
        val tile = tiles.items[0]
        var lookups = 0
        fun gate(chosen: List<MediaItem>, active: Boolean = true) = CloudGridRules.cloudSelection(active, chosen.map { it.id }) { lookups++; chosen }
        assertEquals("a cloud tile alone", listOf(tile), gate(listOf(tile)))
        assertEquals("and among phone files", local + tile, gate(local + tile))
        assertNull("phone files only: the usual bar", gate(local))
        assertEquals("phone files only: nothing is looked up at each tick of a drag", 2, lookups)
        assertNull("no moved photo in the grid at all", gate(local, active = false))
        // Text only: Photos draws the usual bar only when the gate said null, and the viewer's Remove hides the tile only from the
        // question's own button; Stop using empties the removed set.
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
        val tab = java.io.File(main, "ui/library/PhotosTab.kt").readText()
        assertTrue("derivedStateOf { CloudGridRules.cloudSelection(timeline.active, selection.ids) { selection.selected(shown) } }" in tab)
        assertTrue(Regex("val cloudChosen = chosenCloud\\s+if \\(cloudChosen == null\\) \\{\\s+SelectionChrome\\(").containsMatchIn(tab))
        assertEquals("the usual bar is drawn in one place", 1, Regex("\\bSelectionChrome\\(").findAll(tab).count())
        val viewer = java.io.File(main, "ui/cloudgrid/CloudGridUi.kt").readText()
        assertTrue("onRemove = { removing = id }" in viewer)
        assertEquals(1, Regex("CloudHiddenStore\\.of\\(context\\)\\.update").findAll(viewer).count())
        assertTrue("only inside the question's confirm button", viewer.indexOf("confirmButton = {") in 0 until viewer.indexOf("CloudHiddenStore.of(context).update"))
        assertTrue(viewer.indexOf("CloudHiddenStore.of(context).update") < viewer.indexOf("dismissButton = {"))
        val clear = java.io.File(main, "backup/cloud/CloudStores.kt").readText().substringAfter("private fun clearLocal(app: Context) {").substringBefore("\n    }\n")
        assertTrue("CloudHiddenStore.of(app).update { CloudHidden() }" in clear)
    }

    @Test
    fun infoSaysWhereTheOriginalIs() {
        assertEquals("The original is in your cloud backup, not on this phone.", CloudGridRules.infoNote(lost = false, inTrash = false))
        assertEquals("The original is in your cloud backup. This phone still has it in Trash.", CloudGridRules.infoNote(lost = false, inTrash = true))
        assertEquals("a lost copy is never said to be in the backup", "The original is no longer in your cloud backup.", CloudGridRules.infoNote(lost = true, inTrash = true))
        assertEquals("Remove from Photos?", CloudGridText.REMOVE_TITLE)
        assertEquals("It stays in your cloud and in the Cloud library, where you can show it in the Photos tab again. No file is deleted.", CloudGridText.REMOVE_BODY)
        assertEquals("Its copy is no longer in your cloud. This only takes it out of the Photos tab.", CloudGridText.REMOVE_BODY_LOST)
    }

    /** A tile drawn before its preview was kept asks again when it is: the grid's wake number goes up. */
    @Test
    fun keptPreviewsWakeTheTilesOnScreen() {
        val before = CloudGridSession.epoch.intValue
        CloudGridSession.previewsKept()
        assertEquals(before + 1, CloudGridSession.epoch.intValue)
        // Text only: the phone's pass is wired to it, and a bucket that is left ends the passes before its caches go.
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
        assertTrue("onKept = CloudGridSession::previewsKept" in java.io.File(main, "cloudgrid/MovePreviews.kt").readText())
        val stores = java.io.File(main, "backup/cloud/CloudStores.kt").readText()
        val clear = stores.substringAfter("private fun clearLocal(app: Context) {")
        assertTrue("before the package forgets the caches", clear.indexOf("PreviewPasses.phone.stop()") in 0 until clear.indexOf("forgetLocal("))
        val keep = stores.substringAfter("fun keepNewDestination(context: Context, done: CloudConfig) {").substringBefore("\n    }\n")
        assertTrue("PreviewPasses.phone.stop()" in keep)
    }

    @Test
    fun talkBackOffersNoShareTrashOrFavouriteOnAMovedPhoto() {
        val tile = MovedTiles.of(listOf(moved(2)), emptyList()).items.single()
        val file = phoneFile(1, id = 11)
        val actions = TileActions(share = {}, trash = {}, setFavorite = { _, _ -> })
        fun labels(item: com.markfoundry.gallery.data.MediaItem) = tileAccessibilityActions(item, 0, listOf(file, tile), SelectionState(), actions).map { it.label }
        assertEquals(listOf("Select"), labels(tile))
        assertEquals(listOf("Select", "Share", "Move to Trash", "Add to Favourites"), labels(file))
    }

    @Test
    fun theWordsAreTheOnesSignedOff() {
        assertEquals(listOf("All", "On this phone", "Cloud only", "Not backed up (0)"), GridFilter.entries.map { CloudGridText.label(it) })
        assertEquals("No photo you moved to your cloud is shown here.", CloudGridText.EMPTY_CLOUD)
        // No sentence of this screen uses the word that is another maker's brand name, and none has a long dash.
        val all = listOf(
            CloudGridText.CHIP_ALL, CloudGridText.CHIP_ON_PHONE, CloudGridText.CHIP_CLOUD_ONLY, CloudGridText.EMPTY_CLOUD, CloudGridText.EMPTY_PHONE,
            CloudGridText.REMOVE, CloudGridText.UNDO, CloudGridText.REMOVE_MIXED, CloudGridText.RESTORE_FIRST, CloudGridText.RESTORE_SOME_FIRST,
            CloudGridText.PUT_BACK, CloudGridText.ONLY_IN_BUCKET, CloudGridText.NOT_IN_BUCKET, CloudGridText.removed(1), CloudGridText.removed(3),
            CloudGridText.removed(2, anyLost = true), CloudGridText.spoken(0), CloudGridText.spoken(0, lost = true),
            CloudGridText.INFO_CLOUD, CloudGridText.INFO_IN_TRASH, CloudGridText.INFO_LOST, CloudGridText.REMOVE_TITLE, CloudGridText.REMOVE_BODY,
            CloudGridText.REMOVE_BODY_LOST, CloudGridText.CANCEL, CloudGridText.REMOVE_CONFIRM,
        )
        for (words in all) {
            assertFalse(words, Regex("\\bnothing\\b", RegexOption.IGNORE_CASE).containsMatchIn(words))
            assertFalse(words, '\u2014' in words)
        }
        assertEquals("No photo here is on this phone.", CloudGridText.EMPTY_PHONE)
        assertEquals("Remove from Photos", CloudGridText.REMOVE)
        assertEquals("Restore these to the phone first.", CloudGridText.restoreFirst(allCloud = true))
        assertEquals("with phone files among the chosen, \"these\" would name them too", "Some of these are only in your cloud. Restore them to the phone first.", CloudGridText.restoreFirst(allCloud = false))
        assertEquals("Choose only photos that are in your cloud to remove them from Photos.", CloudGridText.REMOVE_MIXED)
        assertEquals("1 removed from Photos. It stays in your cloud.", CloudGridText.removed(1))
        assertEquals("3 removed from Photos. They stay in your cloud.", CloudGridText.removed(3))
        assertEquals("one whose copy was found missing does not stay anywhere: only what was done is said", "2 removed from Photos.", CloudGridText.removed(2, anyLost = true))
        assertEquals("only in your cloud", CloudGridText.spoken(0))
        // 30 January 2027, 12:00 UTC.
        assertEquals("only in your cloud, in Trash on this phone until 30 January", CloudGridText.spoken(1_801_310_400L, zone = ZoneOffset.UTC, locale = Locale.UK))
        assertEquals("the month in the device's language", "only in your cloud, in Trash on this phone until 30 janvier", CloudGridText.spoken(1_801_310_400L, zone = ZoneOffset.UTC, locale = Locale.FRANCE))
        assertEquals("no longer in your cloud", CloudGridText.spoken(0, lost = true))
        assertEquals("no longer in your cloud, in Trash on this phone until 30 January", CloudGridText.spoken(1_801_310_400L, lost = true, zone = ZoneOffset.UTC, locale = Locale.UK))
    }

    @Test
    fun moveToTrashIsNotOfferedWhenEveryChosenItemIsAMovedPhoto() {
        assertEquals(listOf("Share", "Add to album"), CloudGridRules.offActions(allCloud = true).map { it.first })
        assertEquals(listOf("Share", "Add to album", "Move to Trash"), CloudGridRules.offActions(allCloud = false).map { it.first })
    }

    @Test
    fun aMovedVideoShowsNoLengthItDoesNotKnowAndALibraryVideoAlwaysShowsIts() {
        val video = MovedTiles.of(listOf(moved(6).copy(isVideo = true, mime = "video/mp4")), emptyList()).items.single()
        assertEquals(0L, video.durationMs)
        assertFalse("no \"0:00\" on a video whose record has no length", showsLength(video, fromSource = false))
        assertTrue(showsLength(video.copy(durationMs = 4_000), fromSource = false))
        val own = phoneFile(7, id = 17, video = true)
        assertTrue("a library video's row has its length, a short one too", showsLength(own, fromSource = false))
        assertFalse(showsLength(own, fromSource = true))
        assertFalse(showsLength(local[0], fromSource = false))
        val said = tileDescription(video, ZoneOffset.UTC, Locale.UK)
        assertTrue(said, said.startsWith("Video, ") && "second" !in said && said.endsWith(", only in your cloud"))
        val ownSaid = tileDescription(own, ZoneOffset.UTC, Locale.UK)
        assertTrue(ownSaid, ownSaid.startsWith("Video, 0 seconds, "))
    }

    @Test
    fun talkBackSaysAPhotoWhoseCopyWasFoundMissingIsNoLongerInTheBucket() {
        val lost = MovedTiles.of(listOf(moved(2).copy(lost = true)), emptyList()).items.single()
        val said = tileDescription(lost, ZoneOffset.UTC, Locale.UK)
        assertTrue(said, said.endsWith(", no longer in your cloud") && "only in your cloud" !in said)
    }

    @Test
    fun talkBackSaysAMovedPhotoIsOnlyInTheBucketAndAPhoneFileAsBefore() {
        val zone = ZoneOffset.UTC
        val phone = tileDescription(local[0], zone, Locale.UK)
        assertFalse(phone, "bucket" in phone)
        val cloud = tileDescription(tiles.items[0], zone, Locale.UK)
        assertTrue(cloud, cloud.startsWith("Photo, ") && cloud.endsWith(", only in your cloud"))
    }

    @Test
    fun theRemovedSetKeepsOnlyObjectIdsAndReadsBackTheSame() {
        val set = CloudHidden().with(listOf(gridId(1), "IMG_1.jpg", gridId(2)))
        assertEquals(setOf(gridId(1), gridId(2)), set.ids)
        assertEquals(set, CloudHidden.fromJsonObject(JSONObject(set.toJson())))
        assertEquals(setOf(gridId(2)), set.without(listOf(gridId(1))).ids)
        assertEquals("a broken file hides nothing", CloudHidden(), CloudHidden.fromJsonObject(JSONObject("{\"hidden\":7}")))
        assertEquals(CloudHidden(setOf(gridId(3))), CloudHidden.fromJsonObject(JSONObject("{\"hidden\":[\"x\",5,\"${gridId(3)}\"]}")))
        assertTrue("no name in the file", "IMG" !in set.toJson())
    }

    /** A cloud tile is a decrypted picture: the app's loader has no disk cache, the tile's request turns the disk off, and the grid's session never asks the bucket. */
    @Test
    fun aCloudTileNeverReachesADiskCacheAndPhotosNeverAsksTheBucketForOne() {
        val main = File("src/main/kotlin/com/markfoundry/gallery")
        val app = File(main, "GalleryApp.kt").readText()
        assertTrue("the cloud fetcher is in the app's loader", "CloudGridSession.fetcher(" in app && "CloudThumbKeyer()" in app)
        val caches = Regex("""diskCache\(([^)]*)\)""").findAll(app).map { it.groupValues[1].trim() }.toList()
        assertEquals("the loader that holds the cloud fetcher sets its disk cache to none, once, and never to anything else", listOf("null"), caches)
        val tile = File(main, "ui/components/MediaTile.kt").readText()
        val request = tile.substringAfter("CloudGridSession.thumbOf(").substringBefore("} else {")
        assertTrue("the tile's request turns the disk cache off", "diskCachePolicy(CachePolicy.DISABLED)" in request)
        val fetcher = File(main, "ui/cloudlib/CloudThumbFetcher.kt").readText()
        assertFalse("the fetcher hands Coil a decoded picture, never bytes it could write", "SourceFetchResult" in fetcher || "ImageSource" in fetcher)
        val ledger = java.lang.reflect.Proxy.newProxyInstance(BackupLedger::class.java.classLoader, arrayOf(BackupLedger::class.java)) { _, _, _ -> throw UnsupportedOperationException() } as BackupLedger
        val host = com.markfoundry.sealedbucket.backup.cloud.LibraryHost(
            link = { Link.UNMETERED }, phone = { throw UnsupportedOperationException() }, ledger = ledger, uriOf = { "" },
        )
        assertEquals("the grid's session is told the phone is offline: a kept thumbnail opens, nothing is fetched", Link.NONE, CloudGridSession.offline(host).link())
    }

    // ------------------------------------------------------------------------------------------------------------ backup marks

    private fun marksOf(vararg backedUp: MediaItem, all: List<MediaItem>) = com.markfoundry.gallery.cloudgrid.BackupMarks.of(
        all,
        backedUp.associate { (it.relativePath + it.name) to com.markfoundry.sealedbucket.domain.BackupRecord(it.relativePath + it.name, it.sizeBytes, it.modifiedSec * 1000, "o/x", 1_798_675_200_000) },
    )

    private val none = com.markfoundry.gallery.cloudgrid.BackupMarks.NONE
    private val main: java.io.File by lazy {
        generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
    }

    private fun text(path: String) = java.io.File(main, path).readText()

    @Test
    fun aTileShowsTheBackupMarkOnlyForAFileTheMarksHave() {
        val a = phoneFile(1, id = 11)
        val b = phoneFile(3, id = 13)
        val marks = marksOf(a, all = listOf(a, b))
        assertTrue(CloudGridRules.marked(marks, 11))
        assertFalse("not backed up", CloudGridRules.marked(marks, 13))
        assertFalse("a grid with no marks (the switch is off, or not Photos)", CloudGridRules.marked(null, 11))
        assertFalse(CloudGridRules.marked(none, 11))
    }

    @Test
    fun aPhotoThatIsOnlyInTheCloudNeverShowsTheBackupMark() {
        val a = phoneFile(1, id = 11)
        assertFalse("it has its own badge", CloudGridRules.marked(marksOf(a, all = listOf(a)), -11))
    }

    @Test
    fun theSwitchOffHandsTheGridNoMarks() {
        assertEquals("marks", CloudGridRules.marksFor(true, "marks"))
        assertNull(CloudGridRules.marksFor(false, "marks"))
    }

    @Test
    fun theSwitchIsOnUnlessTheUserTurnsItOffAndSaysWhatItDoes() {
        assertTrue(com.markfoundry.gallery.settings.AppSettings().showBackupMarks)
        val setting = com.markfoundry.gallery.settings.SettingsRegistry.backupMarks
        assertEquals("Show backup marks", setting.title)
        assertEquals("A small cloud with a tick on photos and videos that are backed up to your cloud", setting.summary)
        assertEquals("backed up", CloudGridText.SPOKEN_BACKED_UP)
    }

    @Test
    fun theSwitchIsKept() {
        val setting = com.markfoundry.gallery.settings.SettingsRegistry.backupMarks
        val off = setting.set(com.markfoundry.gallery.settings.AppSettings(), false)
        assertFalse(setting.get(off))
        assertTrue("\"showBackupMarks\":false" in off.toJson())
        assertFalse(com.markfoundry.gallery.settings.AppSettings.fromJson(off.toJson()).showBackupMarks)
    }

    @Test
    fun theNotBackedUpChipIsThereOnlyWhileACloudIsSetUp() {
        assertEquals(listOf(GridFilter.ALL, GridFilter.ON_PHONE, GridFilter.CLOUD_ONLY), CloudGridRules.chips(hasTiles = true, marksActive = false, filter = GridFilter.ALL))
    }

    @Test
    fun theCloudChipsAreThereOnlyWhileSomethingWasMoved() {
        assertEquals(listOf(GridFilter.ALL, GridFilter.NOT_BACKED_UP), CloudGridRules.chips(hasTiles = false, marksActive = true, filter = GridFilter.ALL))
    }

    @Test
    fun theChipsAndTheirWords() {
        val all = GridFilter.ALL
        assertEquals("nothing moved, no cloud: the grid as it always was", emptyList<GridFilter>(), CloudGridRules.chips(hasTiles = false, marksActive = false, filter = all))
        assertEquals(GridFilter.entries.toList(), CloudGridRules.chips(hasTiles = true, marksActive = true, filter = all))
        // A filter that is on keeps its chip, so it can be taken off.
        assertEquals(listOf(all, GridFilter.NOT_BACKED_UP), CloudGridRules.chips(false, false, GridFilter.NOT_BACKED_UP))
        assertEquals(listOf(all, GridFilter.ON_PHONE, GridFilter.CLOUD_ONLY), CloudGridRules.chips(false, false, GridFilter.CLOUD_ONLY))
        assertEquals("Not backed up (1,204)", CloudGridText.label(GridFilter.NOT_BACKED_UP, 1_204))
        assertEquals("Not backed up (0)", CloudGridText.label(GridFilter.NOT_BACKED_UP, 0))
        assertEquals("Everything here is backed up.", CloudGridText.empty(GridFilter.NOT_BACKED_UP))
        assertEquals(CloudGridText.EMPTY_CLOUD, CloudGridText.empty(GridFilter.CLOUD_ONLY))
        assertEquals(CloudGridText.EMPTY_PHONE, CloudGridText.empty(GridFilter.ON_PHONE))
        assertEquals(
            listOf("photos-filter-all-chip", "photos-filter-on-phone-chip", "photos-filter-cloud-only-chip", "photos-filter-not-backed-up-chip"),
            GridFilter.entries.map(CloudGridRules::chipTag),
        )
    }

    @Test
    fun theNotBackedUpFilterShowsThePhonesFilesThatAreNotBackedUp() {
        val a = phoneFile(1, id = 11)
        val b = phoneFile(3, id = 13)
        val local = listOf(a, b)
        val marks = marksOf(a, all = local)
        val tiles = MovedTiles.of(listOf(moved(2)), local)
        assertEquals("no moved photo, nothing that is backed up", listOf(b), MovedTiles.merged(local, tiles, GridFilter.NOT_BACKED_UP, marks))
    }

    @Test
    fun theNotBackedUpFilterLeavesOutAFileInTrashAndTheOtherFiltersDoNotAskTheMarks() {
        val a = phoneFile(1, id = 11)
        val trashed = phoneFile(5, id = 15).copy(expiresSec = 9)
        val local = listOf(a, trashed)
        val marks = marksOf(a, all = local)
        assertEquals(emptyList<MediaItem>(), MovedTiles.merged(local, MovedTiles.EMPTY, GridFilter.NOT_BACKED_UP, marks))
        assertEquals(local, MovedTiles.merged(local, MovedTiles.EMPTY, GridFilter.ON_PHONE, marks))
    }

    @Test
    fun withNoCloudSetUpTheNotBackedUpFilterHoldsNothingBack() {
        val local = listOf(phoneFile(1, id = 11))
        assertEquals(local, MovedTiles.merged(local, MovedTiles.EMPTY, GridFilter.NOT_BACKED_UP))
    }

    private fun info(item: MediaItem, m: com.markfoundry.gallery.cloudgrid.BackupMarks) = CloudGridText.backupInfo(m, item, ZoneOffset.UTC, Locale.UK)

    @Test
    fun infoSaysWhenAFileWasBackedUp() {
        val a = phoneFile(1, id = 11)
        assertEquals("Backed up to your cloud on 31 December 2026", info(a, marksOf(a, all = listOf(a))))
    }

    @Test
    fun infoSaysThatAFileIsNotBackedUpYet() {
        val a = phoneFile(1, id = 11)
        val b = phoneFile(3, id = 13)
        assertEquals("Not backed up yet", info(b, marksOf(a, all = listOf(a, b))))
    }

    @Test
    fun infoDoesNotSayBackedUpForAFileWhoseCopyTheBucketLost() {
        val a = phoneFile(1, id = 11)
        val key = a.relativePath + a.name
        val ledger = mapOf(key to com.markfoundry.sealedbucket.domain.BackupRecord(key, a.sizeBytes, a.modifiedSec * 1000, "o/aa", 1_798_675_200_000))
        val lost = com.markfoundry.gallery.cloudgrid.BackupMarks.of(listOf(a), ledger, lost = setOf("aa"))
        assertEquals("Not backed up yet", info(a, lost))
        assertFalse("and its tile has no tick", CloudGridRules.marked(lost, 11))
        assertEquals("it is in the Not backed up filter", listOf(a), MovedTiles.merged(listOf(a), MovedTiles.EMPTY, GridFilter.NOT_BACKED_UP, lost))
        assertEquals("Backed up to your cloud on 31 December 2026", info(a, com.markfoundry.gallery.cloudgrid.BackupMarks.of(listOf(a), ledger)))
    }

    @Test
    fun whileTheBackupsRowsCannotBeReadTheFilterIsEmptyAndInfoHasNoLine() {
        val a = phoneFile(1, id = 11)
        val unknown = com.markfoundry.gallery.cloudgrid.BackupMarks.UNKNOWN
        assertEquals("the chip says (0), so the filter lists nothing", emptyList<MediaItem>(), MovedTiles.merged(listOf(a), MovedTiles.EMPTY, GridFilter.NOT_BACKED_UP, unknown))
        assertNull(info(a, unknown))
    }

    @Test
    fun infoHasNoLineForAFileInTrash() {
        val trashed = phoneFile(5, id = 15).copy(expiresSec = 9)
        assertNull(info(trashed, marksOf(all = listOf(trashed))))
    }

    @Test
    fun infoHasNoLineWithNoCloudSetUp() {
        assertNull(info(phoneFile(1, id = 11), none))
    }

    // Text only, from here: where the marks are read and what is wired. A tile reads them while drawing; the Photos tab hands the State on.

    @Test
    fun theTileDrawsTheMarkInItsDrawPass() {
        val draw = text("ui/components/MediaTile.kt").substringAfter("            drawTileBadges(full, badges, item.isVideo").substringBefore("\n        }\n")
        assertTrue("            if (CloudGridRules.marked(shared.marks?.value, id)) drawBackedUpMark(full, badges)" in draw)
    }

    @Test
    fun theTileReadsTheMarksOnlyWhileDrawingAndForItsSpokenWords() {
        val tile = text("ui/components/MediaTile.kt")
        assertEquals("one read in the draw pass, one in the spoken words", 2, Regex("marks\\?\\.value").findAll(tile).count())
        assertTrue("fun describe(item: MediaItem): String =\n        source?.describe?.invoke(item) ?: (tileDescription(item) + if (CloudGridRules.marked(marks?.value, item.id)) \", \${CloudGridText.SPOKEN_BACKED_UP}\" else \"\")" in tile)
        val grid = text("ui/components/MediaGrid.kt")
        assertTrue("TileShared(corner, checks, press, a11y, loads, scope, tokens.tileFit, tileSource, dot, motion, backupMarks)" in grid)
        assertTrue("            a11y.marks = backupMarks\n" in grid)
        assertFalse("the grid itself never reads them", "backupMarks.value" in grid || "backupMarks?.value" in grid)
    }

    @Test
    fun thePhotosTabReadsOnlyWhetherThereAreMarks() {
        val tab = text("ui/library/PhotosTab.kt")
        assertTrue("val backupMarks = vm.backupMarks.collectAsStateWithLifecycle()" in tab)
        assertEquals("through a derived state, once", 1, Regex("backupMarks\\.value").findAll(tab).count())
        assertTrue("val marksActive by remember { derivedStateOf { backupMarks.value.active } }" in tab)
        assertTrue("val chips = CloudGridRules.chips(hasCloudTiles, marksActive, filter)" in tab)
        assertTrue("GridFilterChips(filter, chips, backupMarks, onChoose = { vm.gridFilter.value = it })" in tab)
    }

    @Test
    fun thePhotosTabGivesTheGridTheMarksByTheSwitch() {
        assertTrue("backupMarks = CloudGridRules.marksFor(settings.showBackupMarks, backupMarks)," in text("ui/library/PhotosTab.kt"))
    }

    @Test
    fun theChipSaysTheCountAndHasItsTag() {
        val ui = text("ui/cloudgrid/CloudGridUi.kt")
        assertTrue("label = { Text(dotCase(CloudGridText.label(chip, marks.value.notBackedUp))) }," in ui)
        assertTrue("modifier = Modifier.testTag(CloudGridRules.chipTag(chip))," in ui)
        assertTrue("        CloudGridText.empty(filter),\n" in ui)
    }

    @Test
    fun theMarkIsACloudWithATickOverItsShadow() {
        val badge = text("ui/components/Badge.kt")
        assertTrue("not the cloud-only badge's cloud", "val backedUp = rememberVectorPainter(Icons.Filled.CloudDone)" in badge)
        assertTrue("drawShadowedGlyph(badges.backedUp, left, box.top + inset, glyph, BACKED_UP_ALPHA)" in badge)
    }

    @Test
    fun theViewersInfoGetsTheLine() {
        assertTrue("backupLine = com.markfoundry.gallery.ui.cloudgrid.CloudGridText.backupInfo(backupMarks, current)," in text("ui/viewer/ViewerScreen.kt"))
        assertTrue("InfoRows(if (backupLine != null) rows + InfoRowData(Icons.Outlined.Cloud, backupLine, null) else rows, dot)" in text("ui/viewer/InfoSheet.kt"))
    }

    /** The rows are read again when the ledger writes a row, forgets one, moves one to or from the removed table, or forgets a destination. */
    @Test
    fun everyWriteOfACopiedRowTicksTheLedgersCounter() {
        val ledger = text("backup/SqliteBackupLedger.kt")
        assertEquals(4, Regex("\n        changed\\(\\)\n").findAll(ledger).count())
        // A row that moves to or from the removed table (a file deleted from the backup, or put back) is a copied row written or forgotten.
        for (write in listOf("override fun record(", "override fun clear(", "override fun forget(", "override fun recordRemoved(", "private fun moved(")) {
            assertTrue(write, "changed()" in ledger.substringAfter(write).substringBefore("\n    }\n"))
        }
    }

    /** Only a cloud destination's ledger is asked; a drive as the destination has no marks. */
    @Test
    fun theMarksAreMadeFromTheCloudDestinationsRowsAndTheLedgersCounter() {
        val vm = text("data/LibraryViewModel.kt")
        assertTrue("MarksPlace(it.cloudTarget, it.folderOnThisPhone)" in vm)
        assertTrue("ledgerChanged = com.markfoundry.gallery.backup.SqliteBackupLedger.changes," in vm)
        assertTrue("            marks = backupMarks,\n" in vm)
    }
}
