package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSourceException
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.PhonePlace
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudViewerModelTest {
    private val uk = Locale.UK
    private val utc = ZoneId.of("UTC")

    // 27 Dec 2026, 14:02 UTC.
    private val taken = 1_798_380_120_000L

    private fun notice(why: OpenWhy, refused: CloudWhy? = null, need: Long = 0, video: Boolean = false, size: Long = 4_200_000) =
        CloudViewerModel.noticeFor(why, refused, need, video, size, uk)

    @Test
    fun leavingTheViewerSaysNothing() {
        assertNull(notice(OpenWhy.CLOSED))
    }

    @Test
    fun aDamagedCopySaysSoAndOffersNothing() {
        val n = notice(OpenWhy.DAMAGED)!!
        assertEquals("This copy does not pass its check. It may be damaged, or not from this backup. Nothing was shown.", n.text)
        assertNull(n.action)
        assertTrue(n.error)
    }

    @Test
    fun aMissingFileSaysItIsNotInTheBucketAndOffersNothing() {
        val n = notice(OpenWhy.MISSING)!!
        assertEquals("This file is not in the bucket any more.", n.text)
        assertNull(n.action)
    }

    @Test
    fun noRoomSaysHowMuchIsNeededAndWhetherItIsAPhotoOrAVideo() {
        assertEquals("Not enough free space to open this here (needs about 12.0 MB).", notice(OpenWhy.NO_ROOM, need = 12_000_000)!!.text)
        assertEquals("Not enough free space to play this here (needs about 12.0 MB).", notice(OpenWhy.NO_ROOM, need = 12_000_000, video = true)!!.text)
        assertEquals("Not enough free space to open this here.", notice(OpenWhy.NO_ROOM)!!.text)
        assertNull(notice(OpenWhy.NO_ROOM)!!.action)
    }

    @Test
    fun mobileDataSaysHowBigThisFileIsAndAsksForThisOneOnly() {
        val photo = notice(OpenWhy.NEEDS_METERED)!!
        assertEquals("This photo is 4.2 MB.", photo.text)
        assertEquals(NoticeAction.OPEN_ON_MOBILE_DATA, photo.action)
        assertFalse("a question is not an error", photo.error)
        val video = notice(OpenWhy.NEEDS_METERED, video = true, size = 1_200_000_000)!!
        assertEquals("This video is 1.2 GB; only the parts you watch, and a few seconds ahead, are loaded.", video.text)
        assertEquals(NoticeAction.OPEN_ON_MOBILE_DATA, video.action)
    }

    @Test
    fun offlineAndUnreachableOfferTryAgain() {
        assertEquals(NoticeAction.TRY_AGAIN, notice(OpenWhy.OFFLINE)!!.action)
        assertFalse(notice(OpenWhy.OFFLINE)!!.error)
        // Saved copies: offline now means not saved on this phone (a saved one opens with no request), never "the saved thumbnail".
        assertEquals("This photo is not saved on this phone, and the phone is offline. Connect to the internet to open it.", notice(OpenWhy.OFFLINE)!!.text)
        assertEquals("This video is not saved on this phone, and the phone is offline. Connect to the internet to play it.", notice(OpenWhy.OFFLINE, video = true)!!.text)
        assertEquals("Could not reach the bucket.", notice(OpenWhy.UNREACHABLE)!!.text)
        assertEquals(NoticeAction.TRY_AGAIN, notice(OpenWhy.UNREACHABLE)!!.action)
    }

    /** Saved copies: a video that played and stopped at a part not saved on this phone says so for that part, never a spinner. */
    @Test
    fun aVideoThatStoppedAtAPartNotSavedSaysWhatThatPartNeeds() {
        val offline = CloudViewerModel.noticeFor(OpenWhy.OFFLINE, null, 0, isVideo = true, sizeBytes = 9_000_000, locale = uk, part = true)!!
        assertEquals("Needs a connection to play this part.", offline.text)
        assertEquals(NoticeAction.TRY_AGAIN, offline.action)
        assertFalse(offline.error)
        val metered = CloudViewerModel.noticeFor(OpenWhy.NEEDS_METERED, null, 0, isVideo = true, sizeBytes = 9_000_000, locale = uk, part = true)!!
        assertEquals("Needs your OK for mobile data to play this part.", metered.text)
        assertEquals("the OK is the mobile data tap", NoticeAction.OPEN_ON_MOBILE_DATA, metered.action)
        assertFalse(metered.error)
        assertEquals("a photo has no parts", notice(OpenWhy.OFFLINE)!!.text, CloudViewerModel.noticeFor(OpenWhy.OFFLINE, null, 0, false, 9_000_000, uk, part = true)!!.text)
    }

    /**
     * docs/CLOUD_BACKUP.md 13.10: a file that is on this phone but whose copy there could not be shown is never called "not saved on this phone" offline;
     * a video the player cannot decode says so, with nothing to try; a video that stopped with no reason is the damaged copy as before.
     */
    @Test
    fun aPhoneCopyThatCouldNotBeShownAndAFormatThePhoneCannotPlaySayWhatTheyAre() {
        val photo = CloudViewerModel.noticeFor(OpenWhy.OFFLINE, null, 0, false, 9_000_000, uk, phoneCopy = true)!!
        assertEquals("The copy of this photo on this phone cannot be shown, and the phone is offline. Connect to the internet to open the backup's copy.", photo.text)
        assertEquals(NoticeAction.TRY_AGAIN, photo.action)
        assertFalse(photo.text.contains("not saved"))
        val video = CloudViewerModel.videoNotice(ChunkSourceException(OpenWhy.OFFLINE), unplayable = false, phoneCopy = true, sizeBytes = 9_000_000, part = false)!!
        assertEquals("The copy of this video on this phone cannot be played, and the phone is offline. Connect to the internet to play the backup's copy.", video.text)
        assertEquals(NoticeAction.TRY_AGAIN, video.action)
        assertEquals(CloudViewerText.VIDEO_OFFLINE, CloudViewerModel.videoNotice(ChunkSourceException(OpenWhy.OFFLINE), false, phoneCopy = false, sizeBytes = 1, part = false)!!.text)
        assertEquals("a part is a part either way", CloudViewerText.PART_OFFLINE, CloudViewerModel.videoNotice(ChunkSourceException(OpenWhy.OFFLINE), false, phoneCopy = true, sizeBytes = 1, part = true)!!.text)
        val cannot = CloudViewerModel.videoNotice(null, unplayable = true, phoneCopy = true, sizeBytes = 1, part = true)!!
        assertEquals("This phone cannot play this video's format.", cannot.text)
        assertNull("nothing to try: the same bytes would fail the same way", cannot.action)
        for (phoneCopy in listOf(false, true)) {
            val inside = CloudViewerModel.videoNotice(null, unplayable = false, phoneCopy = phoneCopy, sizeBytes = 1, part = false)!!
            assertEquals("no reason of the source's is not damage", "This video could not be played just now.", inside.text)
            assertEquals(NoticeAction.TRY_AGAIN, inside.action)
        }
        assertEquals(CloudViewerText.DAMAGED, CloudViewerModel.videoNotice(ChunkSourceException(OpenWhy.DAMAGED), unplayable = false, phoneCopy = false, sizeBytes = 1, part = false)!!.text)
        assertEquals("only offline changes for the phone's copy", notice(OpenWhy.UNREACHABLE)!!.text, CloudViewerModel.noticeFor(OpenWhy.UNREACHABLE, null, 0, false, 1, uk, phoneCopy = true)!!.text)
    }

    @Test
    fun aBucketThatAnswersWrongOffersNothing() {
        val n = notice(OpenWhy.BAD_ANSWERS)!!
        assertEquals("This bucket's answers cannot be used to open files.", n.text)
        assertNull(n.action)
    }

    @Test
    fun aRefusedBucketUsesTheBackupWordsAndOffersTheWayToFixIt() {
        val wrong = notice(OpenWhy.REFUSED, CloudWhy.WRONG_KEY)!!
        assertEquals(CloudLibraryText.refusedTitle(CloudWhy.WRONG_KEY), wrong.text)
        assertEquals(NoticeAction.OPEN_BACKUP, wrong.action)
        val noConnection = notice(OpenWhy.REFUSED, CloudWhy.NO_CONNECTION)!!
        assertEquals(NoticeAction.TRY_AGAIN, noConnection.action)
        val unnamed = notice(OpenWhy.REFUSED)!!
        assertEquals("The bucket cannot be used now.", unnamed.text)
        assertEquals(NoticeAction.OPEN_BACKUP, unnamed.action)
    }

    /** Engine round of 28 Dec: a tile or a page can now be refused for the recovery code or a newer format; each says so, never "damaged". */
    @Test
    fun aWrongCodeAndANewerFormatHaveTheirOwnWords() {
        val code = notice(OpenWhy.REFUSED, CloudWhy.WRONG_CODE)!!
        assertEquals(CloudViewerText.WRONG_CODE, code.text)
        assertTrue(code.text.contains("recovery code"))
        val newer = notice(OpenWhy.REFUSED, CloudWhy.NEWER_FORMAT)!!
        assertEquals(CloudViewerText.NEWER_FORMAT, newer.text)
        assertTrue(newer.text.contains("newer version of ${com.markfoundry.gallery.AppInfo.NAME}"))
        for (n in listOf(code, newer)) assertFalse(n.text.contains("damaged") || n.text.contains("check"))
        assertEquals(NoticeAction.OPEN_BACKUP, code.action)
        // Review of 28 Dec: Open Back up cannot help with "Update the app".
        assertEquals(null, newer.action)
        // The video says the same through its source's failure.
        val video = CloudViewerModel.noticeFor(OpenWhy.REFUSED, CloudWhy.NEWER_FORMAT, 0, true, 0)!!
        assertEquals(CloudViewerText.NEWER_FORMAT, video.text)
    }

    @Test
    fun everyReasonThePlayerCanGiveHasWords() {
        for (why in OpenWhy.entries) {
            val n = notice(why)
            if (why == OpenWhy.CLOSED) assertNull(n) else assertTrue("$why has words", n != null && n.text.isNotBlank())
        }
    }

    @Test
    fun anItemTheLastCheckFoundMissingIsSaidToBeMissingWithoutAsking() {
        assertEquals("This file is not in the bucket any more.", CloudViewerModel.lostNotice().text)
    }

    @Test
    fun theFailureOfTheSourceIsFoundUnderTheWrappingsOfThePlayer() {
        val inner = ChunkSourceException(OpenWhy.DAMAGED)
        assertSame(inner, CloudViewerModel.chunkFailure(inner))
        assertSame(inner, CloudViewerModel.chunkFailure(RuntimeException("playback", IOException("source", inner))))
        assertNull(CloudViewerModel.chunkFailure(RuntimeException("playback", IOException("other"))))
        assertNull(CloudViewerModel.chunkFailure(null))
    }

    @Test
    fun aLoopOfCausesDoesNotHangTheSearch() {
        val a = RuntimeException("a")
        val b = RuntimeException("b")
        a.initCause(b)
        b.initCause(a)
        assertNull(CloudViewerModel.chunkFailure(a))
    }

    @Test
    fun theViewerReadsFactsFromWhicheverListTheLibraryHasNow() {
        val rows = rowsOf(row(0), row(1))
        assertNull(CloudViewerModel.rowsOf(LibraryState.Idle))
        assertSame(rows, CloudViewerModel.rowsOf(LibraryState.Reading(1, 2, rows, 0)))
        assertSame(rows, CloudViewerModel.rowsOf(LibraryState.Ready(rows, LibraryHealth(), 0, true)))
        assertSame(rows, CloudViewerModel.rowsOf(LibraryState.Offline(rows, 0)))
        assertSame(rows, CloudViewerModel.rowsOf(LibraryState.NeedsMeteredOk(1, rows, 0)))
        assertSame(rows, CloudViewerModel.rowsOf(LibraryState.Refused(CloudWhy.NO_CONNECTION, rows, 0)))
        assertNull(CloudViewerModel.rowsOf(LibraryState.Reading(0, 0, null, 0)))
    }

    @Test
    fun factsComeFromTheRowOfTheId() {
        val rows = rowsOf(row(0, mime = "image/jpeg", size = 5), row(1, mime = "video/mp4", size = 9, lost = true, private = true, hasThumb = false))
        val photo = ViewerFacts.of(rows, testId(0))!!
        assertFalse(photo.isVideo)
        assertEquals(5L, photo.sizeBytes)
        assertEquals(800, photo.width)
        assertFalse(photo.lost)
        val video = ViewerFacts.of(rows, testId(1))!!
        assertTrue(video.isVideo && video.lost && video.isPrivate && !video.hasThumb)
        assertNull(ViewerFacts.of(rows, testId(7)))
        assertNull(ViewerFacts.of(null as com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows?, testId(0)))
    }

    @Test
    fun factsFromAnEntryNameTheKindByItsMimeAndNeverCallItLost() {
        val facts = ViewerFacts.of(entry(mime = "video/mp4"), PrivateFolders())!!
        assertTrue(facts.isVideo)
        assertFalse(facts.lost)
        assertFalse(ViewerFacts.of(entry(mime = "image/png"), PrivateFolders())!!.isVideo)
        assertNull(ViewerFacts.of(null as CloudEntry?, PrivateFolders()))
    }

    /**
     * A viewer that came back after the process ended reads its facts from the entry (no list yet): a folder marked private on this phone NOW makes
     * it private as the list's rows would (the secure window, the blurred poster, the veil), not only the flag the backup recorded.
     */
    @Test
    fun factsFromAnEntryArePrivateForTheBackupsFlagOrAFolderMarkedPrivateNow() {
        val plain = entry(folder = "DCIM/Camera/")
        assertFalse(ViewerFacts.of(plain, PrivateFolders())!!.isPrivate)
        assertTrue("marked now", ViewerFacts.of(plain, PrivateFolders(keys = setOf("DCIM/Camera/")))!!.isPrivate)
        assertTrue("marked now, while blurred folders are shown for this session", ViewerFacts.of(plain, PrivateFolders(keys = setOf("DCIM/Camera/"), revealed = true))!!.isPrivate)
        assertFalse("another folder marked", ViewerFacts.of(plain, PrivateFolders(keys = setOf("DCIM/Other/")))!!.isPrivate)
        assertTrue("the backup's own flag", ViewerFacts.of(plain.copy(privateFolder = true), PrivateFolders())!!.isPrivate)
    }

    @Test
    fun theOpeningPercentIsKnownOnlyWithASizeAndStaysBetweenZeroAndAHundred() {
        assertEquals(-1, PhotoPage.Opening(10, 0).percent)
        assertEquals(0, PhotoPage.Opening(0, 100).percent)
        assertEquals(40, PhotoPage.Opening(40, 100).percent)
        assertEquals(33, PhotoPage.Opening(1, 3).percent)
        assertEquals(100, PhotoPage.Opening(500, 100).percent)
        assertEquals(0, PhotoPage.Opening(-5, 100).percent)
    }

    @Test
    fun thePillSaysHowBigAndHowFar() {
        assertEquals("Opening 4.2 MB, 40%", CloudViewerText.opening(4_200_000, 40, uk))
        assertEquals("Opening 4.2 MB", CloudViewerText.opening(4_200_000, -1, uk))
        assertEquals("Opening", CloudViewerText.opening(0, 40, uk))
        assertEquals("Opening, 40 percent", CloudViewerText.openingSpoken(40))
        assertEquals("Opening", CloudViewerText.openingSpoken(-1))
    }

    @Test
    fun theTitleAndTheSpokenLabelNameTheDay() {
        assertEquals("27 Dec 2026, 14:02", CloudViewerText.title(taken, utc, uk))
        assertEquals("", CloudViewerText.title(0, utc, uk))
        assertEquals("Photo, 27 December 2026", CloudViewerText.pageLabel(false, taken, utc, uk))
        assertEquals("Video, 27 December 2026", CloudViewerText.pageLabel(true, taken, utc, uk))
        assertEquals("Video", CloudViewerText.pageLabel(true, 0, utc, uk))
    }

    private fun entry(
        mime: String = "image/jpeg",
        folder: String = "DCIM/Camera/",
        taken: Long = this.taken,
        at: Long = taken + 86_400_000L,
        width: Int = 4000,
        height: Int = 3000,
    ) = CloudEntry(
        id = testId(0), name = "IMG_0001.jpg", folder = folder, mime = mime, size = 4_200_000, modifiedMs = taken, takenMs = taken, width = width, height = height,
        privateFolder = false, sha256 = null, thumbnail = true, atMs = at,
    )

    @Test
    fun infoListsTheNameTheFolderTheDayTheSizeAndWhereItIsOnThisPhone() {
        val rows = CloudInfo.rows(entry(), PhonePlace.Here("DCIM/Camera/"), utc, uk)
        assertEquals(
            listOf(
                CloudInfo.Row("Name", "IMG_0001.jpg"),
                CloudInfo.Row("Came from", "DCIM/Camera/"),
                CloudInfo.Row("Taken", "27 Dec 2026, 14:02"),
                CloudInfo.Row("Size", "4.2 MB, 4000 x 3000"),
                CloudInfo.Row("Backed up", "28 December 2026"),
                CloudInfo.Row("On this phone", "Yes, in DCIM/Camera"),
            ),
            rows,
        )
    }

    @Test
    fun infoLeavesOutWhatIsNotKnown() {
        val rows = CloudInfo.rows(entry(folder = "", taken = 0, at = 0, width = 0, height = 0), PhonePlace.NotChecked, utc, uk)
        assertEquals(listOf("Name", "Size", "On this phone"), rows.map { it.label })
        assertEquals("4.2 MB", rows.first { it.label == "Size" }.value)
        assertEquals("Not checked", rows.last().value)
    }

    @Test
    fun infoShowsPixelsOnlyWhenBothSidesAreKnown() {
        assertEquals("4.2 MB", CloudInfo.rows(entry(width = 4000, height = 0), PhonePlace.NotChecked, utc, uk).first { it.label == "Size" }.value)
        assertEquals("4.2 MB", CloudInfo.rows(entry(width = 0, height = 3000), PhonePlace.NotChecked, utc, uk).first { it.label == "Size" }.value)
    }

    @Test
    fun infoSaysWhereTheCopyOnThePhoneIs() {
        assertEquals("Yes, in DCIM/Camera", CloudInfo.onPhone(PhonePlace.Here("DCIM/Camera/")))
        assertEquals("Only in Trash on this phone", CloudInfo.onPhone(PhonePlace.InTrash))
        assertEquals("Not found", CloudInfo.onPhone(PhonePlace.NotFound))
        assertEquals("Not checked", CloudInfo.onPhone(PhonePlace.NotChecked))
    }

    @Test
    fun anOlderCopyIsNamedByItsDayAndSize() {
        assertEquals("Older copies in the bucket (2)", CloudInfo.olderTitle(2))
        assertEquals("28 December 2026, 4.2 MB", CloudInfo.olderRow(entry(), utc, uk))
        assertEquals("27 December 2026, 4.2 MB", CloudInfo.olderRow(entry(at = 0), utc, uk))
        assertNotNull(CloudInfo.olderRow(entry(at = 0, taken = 0), utc, uk))
    }

    /**
     * A photo Free up space moved, opened from Photos, on a phone whose saved list does not name it (it was backed up after the last visit
     * of the Cloud library, or no list was ever saved): it is loading while the bucket is asked, never "not in the bucket".
     */
    @Test
    fun aFreedPhotoTheSavedListDoesNotNameIsLoadingOrUncheckedAndGoneOnlyWhenACompleteFreshListSaysSo() {
        val rows = com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows.EMPTY
        val checked = LibraryHealth(objects = ObjectsCheck.CHECKED)
        fun facts(state: LibraryState, expected: Boolean = true) = CloudViewerModel.factsOf(null, state, expected)
        assertNull("nothing asked yet: loading", facts(LibraryState.Idle))
        assertNull("being read: loading", facts(LibraryState.Reading(0, 0, null, 0)))
        // The list is shown before the bucket's objects were compared with it: a file of a backup cut short before its part of the list
        // was written is named only by that look. Until it ends, not named is no verdict.
        assertNull("the objects are still compared: loading", facts(LibraryState.Ready(rows, LibraryHealth(objects = ObjectsCheck.CHECKING), 0, fresh = true)))
        val could = listOf(
            LibraryState.Offline(null, 0), LibraryState.NeedsMeteredOk(1, null, 0), LibraryState.Refused(CloudWhy.NO_CONNECTION, null, 0),
            LibraryState.Ready(rows, checked, 0, fresh = false),
            // A look at the objects that could not be finished, was never made, or left files out: never "gone".
            LibraryState.Ready(rows, LibraryHealth(objects = ObjectsCheck.PARTIAL), 0, fresh = true),
            LibraryState.Ready(rows, LibraryHealth(), 0, fresh = true),
            LibraryState.Ready(rows, LibraryHealth(objects = ObjectsCheck.CHECKED, hidden = 1), 0, fresh = true),
        )
        for (state in could) {
            val f = facts(state)!!
            assertTrue("$state: could not be checked, so nothing is opened", f.lost && f.unchecked && !f.refused)
            val notice = CloudViewerModel.lostNotice(f.unchecked, f.refused)
            assertEquals("Your bucket could not be checked for this file now. Try again on Wi-Fi.", notice.text)
            assertEquals("the notice can be acted on", NoticeAction.TRY_AGAIN, notice.action)
        }
        // The key, the consent, another backup: Wi-Fi does not help, the Back up page does.
        for (why in listOf(CloudWhy.NO_SECRETS, CloudWhy.WRONG_CODE)) {
            val f = facts(LibraryState.Refused(why))!!
            assertTrue(f.lost && f.unchecked && f.refused)
            val notice = CloudViewerModel.lostNotice(f.unchecked, f.refused)
            assertEquals("Your bucket cannot be read on this phone now. Open Back up to see why.", notice.text)
            assertEquals(NoticeAction.OPEN_BACKUP, notice.action)
        }
        val gone = facts(LibraryState.Ready(rows, checked, 0, fresh = true))!!
        assertTrue("the bucket's own list, read now with every object compared, does not name it", gone.lost && !gone.unchecked)
        val missing = CloudViewerModel.lostNotice(gone.unchecked, gone.refused)
        assertEquals("This file is not in the bucket any more.", missing.text)
        assertNull("nothing to try for a file that is gone", missing.action)
        // An id nobody vouches for (the Cloud library's own viewer) is gone as ever, whatever the state.
        assertSame(ViewerFacts.GONE, facts(LibraryState.Idle, expected = false))
        // What the saved list does name is shown from it at once.
        val known = ViewerFacts.GONE.copy(lost = false)
        assertSame(known, CloudViewerModel.factsOf(known, LibraryState.Idle, expected = true))
    }

    /** What the viewer makes of the lists' answer: "named by no list" goes through the rule above, anything else is shown as it is. */
    @Test
    fun namedByNoListIsNoVerdictForAPhotoTheOpenerVouchesFor() {
        val reading = LibraryState.Reading(0, 0, null, 0)
        assertNull("the lists are still read", CloudViewerModel.listed(null, reading, expected = true))
        assertNull("named by no list, vouched for, the bucket is being asked: loading", CloudViewerModel.listed(ViewerFacts.GONE, reading, expected = true))
        assertSame(ViewerFacts.UNCHECKED, CloudViewerModel.listed(ViewerFacts.GONE, LibraryState.Offline(null, 0), expected = true))
        assertSame("nobody vouches for it: gone", ViewerFacts.GONE, CloudViewerModel.listed(ViewerFacts.GONE, reading, expected = false))
        val known = ViewerFacts.GONE.copy(lost = false)
        assertSame(known, CloudViewerModel.listed(known, reading, expected = true))
        // Text only: the viewer's pages take their facts through this rule, the Photos viewer vouches by the tiles' rule, and its
        // entry asks for the list at each start.
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
        val viewer = java.io.File(main, "ui/cloudlib/CloudViewer.kt").readText()
        assertTrue("return CloudViewerModel.listed(rememberSaved(library, rows, id), state, expected, sinceMs)" in viewer)
        assertTrue("rememberListed(library, rows, id, state, id != null && expected(id), id?.let(since) ?: 0)" in viewer)
        assertEquals("every page, the bar and the binding take their facts with what the opener knows", 3, Regex("rememberFacts\\(library, rows, \\w+, lostToo, state, expected, since\\)").findAll(viewer).count())
        assertTrue("NoticeAction.TRY_AGAIN -> CloudViewerModel.tryAgain(facts.unchecked, onRecheck) { tries++ }" in viewer)
        assertTrue("snapshotFlow { pager.settledPage to bindKey }" in viewer)
        // The key is of the settled page, as the binding is: a drag let go back on the same video does not start it again.
        assertTrue("val settledId = ids.getOrNull(pager.settledPage)" in viewer)
        assertTrue("val settledFacts = rememberFacts(library, rows, settledId, lostToo, state, expected, since)" in viewer)
        assertTrue("val bindKey by rememberUpdatedState(CloudViewerModel.bindKey(settledId != null && expected(settledId), settledFacts != null))" in viewer)
        // Both kinds of page: "Try again" reaches the opener's recheck, and the notice of a lost page is the one of its facts now.
        assertTrue(Regex("if \\(CloudViewerModel\\.rechecks\\(action, facts\\)\\) \\{\\s+onRecheck\\(\\)\\s+\\} else \\{\\s+when \\(action\\) \\{").containsMatchIn(viewer))
        assertTrue("{ chrome = !chrome }, onAllow, nav.openBackup, recheck)\n" in viewer)
        assertTrue("{ chrome = !chrome }, onAllow, nav.openBackup, onBack, recheck)\n" in viewer)
        assertTrue("is PhotoPage.Notice -> Notice(CloudViewerModel.pageNotice(facts, p.notice), colors, onAction" in viewer)
        assertTrue("        facts.lost -> CloudViewerModel.lostNotice(facts)\n" in viewer)
        assertFalse("no page picks the words itself", "lostNotice(facts.unchecked" in viewer)
        // The loading page draws the kept preview under the ring.
        assertTrue("if (expected(id)) LoadingPage(id, loader, returns)" in viewer)
        val loading = viewer.substringAfter("private fun LoadingPage(").substringBefore("\n}\n")
        assertTrue("data(CloudViewerModel.loadingPoster(id, POSTER_PX, paper, ink, returns))" in loading)
        assertTrue(loading.indexOf("AsyncImage(model = poster, imageLoader = loader") in 0 until loading.indexOf("CircularProgressIndicator()"))
        val routes = java.io.File(main, "ui/cloudlib/CloudRoutes.kt").readText()
        assertTrue(Regex("if \\(expected != null\\) LifecycleStartEffect\\(visit\\) \\{\\s+recheck\\(\\)").containsMatchIn(routes))
        assertTrue("val recheck = { CloudViewerModel.readList(visit.library, visit.viewModelScope) }" in routes)
        assertTrue("        recheck = recheck,\n" in routes)
        val grid = java.io.File(main, "ui/cloudgrid/CloudGridUi.kt").readText()
        assertTrue("expected = { id -> CloudGridRules.expected(timeline.tiles.has(id), timeline.tiles.lost(id)) }," in grid)
        assertTrue("since = { id -> timeline.tiles.movedAt(id) }," in grid)
        assertTrue("        since = since,\n" in routes)
    }

    /**
     * Opened from Photos, the viewer asks for the bucket's list at every start, whatever the state says, and never on mobile data without
     * the user's word: an offline answer, a list that was fresh once and a read the screen's stop ended are all asked again (the read
     * itself skips a list checked in the last minute).
     */
    @Test
    fun theListIsAskedForAtEveryStartOfAViewerOpenedFromPhotos() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job())
        val rows = com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows.EMPTY
        val states = listOf(
            LibraryState.Idle,
            // A visit that already has a fresh list: photos freed since are not in it.
            LibraryState.Ready(rows, LibraryHealth(objects = ObjectsCheck.CHECKED), 0, fresh = true),
            // An offline visit: the phone may be on Wi-Fi now.
            LibraryState.Offline(null, 0),
            LibraryState.Refused(CloudWhy.NO_CONNECTION, null, 0),
            // A read the screen's stop ended leaves this behind, and nothing ends it but a new read.
            LibraryState.Reading(0, 0, null, 0),
        )
        for (state in states) {
            val library = FakeLibrary(state)
            CloudViewerModel.readList(library, scope)
            assertEquals("$state", listOf(scope to false), library.reads)
        }
        // "Try again" over a page that could not be checked reads the list again; over any other page it is the page's own retry.
        var rechecks = 0
        var retries = 0
        CloudViewerModel.tryAgain(unchecked = true, recheck = { rechecks++ }, retry = { retries++ })
        assertEquals(1 to 0, rechecks to retries)
        CloudViewerModel.tryAgain(unchecked = false, recheck = { rechecks++ }, retry = { retries++ })
        assertEquals(1 to 1, rechecks to retries)
    }

    /**
     * A photo backed up and freed after the bucket was last read (the read skips a list checked in the last minute): that list, however
     * complete, says nothing of it. Not gone: it could not be checked yet.
     */
    @Test
    fun aListReadBeforeThePhotoWasMovedIsNoVerdictOnIt() {
        val rows = com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows.EMPTY
        val read = LibraryState.Ready(rows, LibraryHealth(objects = ObjectsCheck.CHECKED), savedAtMs = 1_000, fresh = true)
        assertSame("moved after the read", ViewerFacts.UNCHECKED, CloudViewerModel.factsOf(null, read, expected = true, sinceMs = 1_500))
        assertSame("in the very millisecond", ViewerFacts.UNCHECKED, CloudViewerModel.factsOf(null, read, expected = true, sinceMs = 1_000))
        assertSame("moved before the read: the list would name it", ViewerFacts.GONE, CloudViewerModel.factsOf(null, read, expected = true, sinceMs = 999))
        assertSame("no time known", ViewerFacts.GONE, CloudViewerModel.factsOf(null, read, expected = true))
        assertSame("nobody vouches for it", ViewerFacts.GONE, CloudViewerModel.factsOf(null, read, expected = false, sinceMs = 1_500))
        assertSame(ViewerFacts.UNCHECKED, CloudViewerModel.listed(ViewerFacts.GONE, read, expected = true, sinceMs = 1_500))
    }

    /** What a page says of an item that is not shown follows its facts as they are now, on a photo's page and on a video's alike. */
    @Test
    fun theNoticeOfAPageThatIsNotShownFollowsItsFactsNow() {
        val shown = ViewerNotice("an older notice", NoticeAction.TRY_AGAIN)
        assertEquals("This file is not in the bucket any more.", CloudViewerModel.pageNotice(ViewerFacts.GONE, shown).text)
        assertEquals(NoticeAction.TRY_AGAIN, CloudViewerModel.pageNotice(ViewerFacts.UNCHECKED, shown).action)
        val refused = CloudViewerModel.pageNotice(ViewerFacts.REFUSED, shown)
        assertEquals("Your bucket cannot be read on this phone now. Open Back up to see why.", refused.text)
        assertEquals(NoticeAction.OPEN_BACKUP, refused.action)
        assertSame("a page that is shown keeps its own notice", shown, CloudViewerModel.pageNotice(ViewerFacts.GONE.copy(lost = false), shown))
        // A video's facts, refused: the same words (the video page asks with its facts).
        val video = ViewerFacts.REFUSED.copy(isVideo = true)
        assertEquals("Your bucket cannot be read on this phone now. Open Back up to see why.", CloudViewerModel.lostNotice(video).text)
        assertEquals(NoticeAction.OPEN_BACKUP, CloudViewerModel.lostNotice(video).action)
        assertEquals(NoticeAction.TRY_AGAIN, CloudViewerModel.lostNotice(ViewerFacts.UNCHECKED.copy(isVideo = true)).action)
        // Its "Try again" is the recheck; any other notice's is the player's, and no other button is.
        assertTrue(CloudViewerModel.rechecks(NoticeAction.TRY_AGAIN, ViewerFacts.UNCHECKED.copy(isVideo = true)))
        assertFalse(CloudViewerModel.rechecks(NoticeAction.TRY_AGAIN, ViewerFacts.GONE.copy(lost = false, isVideo = true)))
        assertFalse(CloudViewerModel.rechecks(NoticeAction.OPEN_BACKUP, ViewerFacts.REFUSED))
    }

    /** The loading page's picture is the kept preview, blurred (private or not is not known yet), and never fetched over mobile data. */
    @Test
    fun theLoadingPageShowsTheKeptPreviewBlurred() {
        val poster = CloudViewerModel.loadingPoster("a".repeat(64), 512, 1, 2, returns = 3)
        assertEquals("a".repeat(64), poster.id)
        assertEquals(512, poster.sizePx)
        assertTrue("blurred", poster.isPrivate)
        assertTrue("a preview is asked for", poster.hasThumb)
        assertFalse(poster.meteredOk)
        assertEquals("asked again when the screen comes back", 3, poster.wake)
    }

    /** A freed video the saved list does not name: its player is bound when its facts come with the list, not only after a swipe away and back. */
    @Test
    fun aVideoIsBoundAgainWhenTheFactsOfAVouchedPageBecomeKnown() {
        assertFalse(CloudViewerModel.bindKey(expected = true, known = false))
        assertTrue("the key changes when the facts come", CloudViewerModel.bindKey(expected = true, known = true))
        assertTrue("a page nobody vouches for is never bound again", CloudViewerModel.bindKey(expected = false, known = false) && CloudViewerModel.bindKey(expected = false, known = true))
    }
}
