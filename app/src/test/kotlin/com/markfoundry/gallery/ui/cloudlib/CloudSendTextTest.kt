package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.settings.PrivacyReport
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words of Send (docs/CLOUD_SEND.md, "Words for sign-off"): each reason has its own sentence, and the page lists every one the code can say. */
class CloudSendTextTest {
    private val uk = Locale.UK

    @Test
    fun theMobileDataQuestionSaysTheSizeInWords() {
        assertEquals("About 120 MB over mobile data. Send anyway?", CloudSendText.askMobileData(120_000_000, uk))
    }

    @Test
    fun theLimitSaysWhatOneSendTakesAndWhatWasChosen() {
        assertEquals(
            "One send takes up to 30 items and 500 MB. You chose 42 items, 1.2 GB. Choose fewer and send again.",
            CloudSendText.overLimit(42, 1_200_000_000, CLOUD_SEND_LIMIT, uk),
        )
        assertTrue(CloudSendText.overLimit(1, 600_000_000, CLOUD_SEND_LIMIT, uk).contains("You chose 1 item, 600 MB."))
    }

    @Test
    fun everyReasonASendStopsForHasItsOwnSentence() {
        fun say(why: OpenWhy, refused: CloudWhy? = null, count: Int = 1) = CloudSendText.failed(why, refused, 0, count, uk)
        assertEquals(CloudSendText.OFFLINE_ONE, say(OpenWhy.OFFLINE))
        assertEquals(CloudSendText.OFFLINE_MANY, say(OpenWhy.OFFLINE, count = 3))
        assertEquals(CloudSendText.UNREACHABLE, say(OpenWhy.UNREACHABLE))
        assertEquals(CloudSendText.DAMAGED_ONE, say(OpenWhy.DAMAGED))
        assertEquals(CloudSendText.DAMAGED_MANY, say(OpenWhy.DAMAGED, count = 2))
        assertEquals(CloudSendText.MISSING_ONE, say(OpenWhy.MISSING))
        assertEquals(CloudSendText.MISSING_MANY, say(OpenWhy.MISSING, count = 2))
        assertEquals(CloudSendText.MOVED_TO_MOBILE, say(OpenWhy.NEEDS_METERED))
        assertEquals(CloudSendText.LEFT, say(OpenWhy.CLOSED))
        assertEquals(CloudSendText.REFUSED, say(OpenWhy.REFUSED))
        assertEquals(CloudSendText.WRONG_CODE, say(OpenWhy.REFUSED, CloudWhy.WRONG_CODE))
        assertEquals("a bucket that cannot be reached is not a refusal", CloudSendText.UNREACHABLE, say(OpenWhy.REFUSED, CloudWhy.NO_CONNECTION))
        assertEquals("Not enough free space on this phone to get this ready (needs about 120 MB more). Nothing was sent.", CloudSendText.failed(OpenWhy.NO_ROOM, null, 120_000_000, 1, uk))
        assertEquals("Not enough free space on this phone to get these ready. Nothing was sent.", CloudSendText.failed(OpenWhy.NO_ROOM, null, 0, 2, uk))
        // Every reason, and every refusal of the bucket, ends by saying nothing went out, in one or two plain sentences.
        val all = OpenWhy.entries.map { say(it) } + CloudWhy.entries.map { say(OpenWhy.REFUSED, it) }
        for (text in all) {
            assertTrue(text, text.endsWith(CloudSendText.NOTHING_SENT))
            assertFalse(text, text.contains(".."))
        }
        assertEquals("no two reasons of the reader share a sentence", OpenWhy.entries.size, OpenWhy.entries.map { say(it) }.toSet().size)
    }

    @Test
    fun wrongKeyAndConnectionsOffSayTheBackupsOwnWords() {
        val key = CloudSendText.failed(OpenWhy.REFUSED, CloudWhy.WRONG_KEY, 0, 1, uk)
        assertEquals(CloudLibraryText.refusedTitle(CloudWhy.WRONG_KEY).trimEnd('.') + ". Nothing was sent.", key)
        val off = CloudSendText.failed(OpenWhy.REFUSED, CloudWhy.NOT_ALLOWED, 0, 1, uk)
        assertEquals(CloudLibraryText.refusedTitle(CloudWhy.NOT_ALLOWED).trimEnd('.') + ". Nothing was sent.", off)
        assertTrue(key != off)
    }

    @Test
    fun theTitleAndTheProgressLineSayWhatIsBeingMadeReady() {
        fun choice(photos: Int, videos: Int) = SendChoice((1..photos).map { SendItem(testId(it), false, 1) } + (1..videos).map { SendItem(testId(100 + it), true, 1) })
        assertEquals("Send 1 photo", CloudSendText.title(choice(1, 0)))
        assertEquals("Send 1 video", CloudSendText.title(choice(0, 1)))
        assertEquals("Send 3 photos", CloudSendText.title(choice(3, 0)))
        assertEquals("Send 2 videos", CloudSendText.title(choice(0, 2)))
        assertEquals("Send 3 items", CloudSendText.title(choice(2, 1)))
        assertEquals("Send", CloudSendText.title(choice(0, 0)))
        val one = SendStep.Getting(1, 1, 48_000_000, 120_000_000, isVideo = true)
        assertEquals("Getting this video: 48.0 MB of 120 MB", CloudSendText.getting(one, uk))
        assertEquals("Getting this video", CloudSendText.gettingSpoken(one))
        assertEquals("the same words at every tick of one item", CloudSendText.gettingSpoken(one), CloudSendText.gettingSpoken(one.copy(doneBytes = 100_000_000)))
        val many = SendStep.Getting(2, 3, 6_000_000, 12_000_000, isVideo = false)
        assertEquals("Getting 2 of 3: 6.0 MB of 12.0 MB", CloudSendText.getting(many, uk))
        assertEquals("Getting 2 of 3", CloudSendText.gettingSpoken(many))
        assertEquals(0.5f, CloudSendText.fraction(many), 0.0001f)
        assertEquals(0f, CloudSendText.fraction(SendStep.Getting(1, 1, 0, 0, false)), 0f)
    }

    @Test
    fun whatIsLeftOutIsSaid() {
        assertEquals(CloudSendText.PRIVATE_ONE, CloudSendText.nothing(SendChoice(emptyList(), privateLeftOut = 1)))
        assertEquals("These items are private. Open one and show it, then send it from there.", CloudSendText.nothing(SendChoice(emptyList(), privateLeftOut = 3)))
        assertEquals(CloudViewerText.MISSING, CloudSendText.nothing(SendChoice(emptyList(), lostLeftOut = 1)))
        assertEquals(CloudSendText.NONE_LEFT, CloudSendText.nothing(SendChoice(emptyList(), privateLeftOut = 1, lostLeftOut = 1)))
        assertEquals("1 private item was left out. Open it and show it to send it.", CloudSendText.privateLeftOut(1))
        assertEquals("2 private items were left out. Open one and show it to send it.", CloudSendText.privateLeftOut(2))
    }

    /** The owner approves new sentences: every constant of [CloudSendText] is on the sign-off list of docs/CLOUD_SEND.md, as it is written. */
    @Test
    fun everySentenceIsOnTheSignOffListAndNoneHasAnEmDash() {
        val doc = File("../docs/CLOUD_SEND.md").readText()
        val words = doc.substringAfter("## Words for sign-off")
        val source = SourceScan.files().first { it.first == "ui/cloudlib/CloudSendText.kt" }.second.readText()
        val constants = Regex("""const val \w+ = "([^"]+)"""").findAll(source).map { it.groupValues[1].replace(" \$NOTHING_SENT", " " + CloudSendText.NOTHING_SENT) }.toList()
        assertTrue("the constants were read", constants.size >= 15)
        for (c in constants) assertTrue("not on the list: $c", words.contains(c))
        for (said in listOf(
            CloudSendText.askMobileData(120_000_000, uk),
            CloudSendText.overLimit(42, 1_200_000_000, CLOUD_SEND_LIMIT, uk),
            CloudSendText.failed(OpenWhy.NO_ROOM, null, 120_000_000, 1, uk),
            CloudSendText.privateLeftOut(2),
            CloudSendText.nothing(SendChoice(emptyList(), privateLeftOut = 3)),
        )) assertTrue("not on the list: $said", words.contains(said))
        assertFalse(doc.contains('—'))
        assertFalse(source.contains('—'))
    }

    /** Settings > Privacy lists both folders a send uses, where they are, that they hold decrypted copies and when those go. */
    @Test
    fun thePrivacyReportListsTheCopiesOfASendAndWhenTheyGo() {
        val rows = PrivacyReport.stored.associateBy { it.path }
        val work = rows.getValue(CloudSendFiles.WORK_DIR)
        assertEquals(PrivacyReport.Folder.CACHE, work.folder)
        assertEquals(PrivacyReport.StoreGroup.TEMPORARY, work.group)
        for (word in listOf("decrypted", "Cancel", "failure", "next start")) assertTrue(word, work.what.contains(word))
        val share = rows.getValue(CloudSendFiles.SHARE_DIR)
        assertEquals(PrivacyReport.Folder.CACHE, share.folder)
        for (word in listOf("Send from the cloud backup", "decrypted", "over a day old", "the next time you open the app")) assertTrue(word, share.what.contains(word))
        val words = File("../docs/CLOUD_SEND.md").readText().substringAfter("## Words for sign-off").replace(Regex("""\s+"""), " ")
        assertTrue(words.contains(work.what))
        assertTrue(words.contains(share.what))
    }

    /** The toolbar's Send is off exactly where Restore is off, and the grid asks every chosen tile of the list. */
    @Test
    fun theScreensOfferSendWhereRestoreIsOffered() {
        fun code(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
        val viewer = code("ui/cloudlib/CloudViewer.kt")
        assertTrue(viewer.contains("ToolbarAction(CloudSendText.SEND, Icons.Outlined.Share, { sending = SendChoice.ofPage(id, currentFacts, currentCovered) }, enabled = !currentLost && !currentCovered)"))
        assertTrue(viewer.contains("ToolbarAction(CloudViewerText.RESTORE, Icons.Outlined.Download, { asking = listOf(id) }, enabled = !currentLost && !currentCovered)"))
        val grid = code("ui/cloudlib/CloudLibraryScreen.kt")
        assertTrue(grid.contains("ToolbarAction(CloudSendText.SEND, Icons.Outlined.Share, { sending = SendChoice.ofRows(tiles.rows, selection.ids.mapNotNull(tiles::idOf)) }, enabled = page.selectEnabled && count > 0)"))
        // The hand-off: both kinds of send, a clip of every address and the read grant, in the one place every share goes through.
        val out = code("actions/ShareOut.kt")
        for (needed in listOf("Intent.ACTION_SEND_MULTIPLE", "Intent.ACTION_SEND", "Intent.EXTRA_STREAM", "Intent.FLAG_GRANT_READ_URI_PERMISSION", "addItem(ClipData.Item(it))")) assertTrue(needed, out.contains(needed))
        assertTrue(code("ui/cloudlib/CloudSendSheet.kt").contains("ShareOut.chooser(context, uris, CloudSendFiles.mimeOf(ready.files), ready.note)"))
        assertTrue(code("actions/MediaActions.kt").contains("ShareOut.chooser("))
        // And the half-made copies of a process that ended go at the next start; the day rule is asked each time the app comes to the front.
        assertTrue(code("GalleryApp.kt").contains("CloudSendFiles.sweepLeft("))
        assertTrue(code("ui/cloudlib/ForegroundSweep.kt").contains("CloudSendFiles.cleanShared("))
    }
}
