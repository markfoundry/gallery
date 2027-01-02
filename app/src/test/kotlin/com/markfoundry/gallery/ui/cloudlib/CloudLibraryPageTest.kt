package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryHealth
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.MarksPending
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every state of design 1 A mapped to the page the screen draws: the kind, the state line, the one banner, the one button, and whether Select is on. */
class CloudLibraryPageTest {
    private val uk = Locale.UK
    private val utc = ZoneId.of("UTC")
    private val saved = 1_798_380_120_000L
    private val list = rowsOf(row(0), row(1), row(2))

    private fun page(state: LibraryState, host: String? = null) = CloudLibraryPage.of(state, host, utc, uk)

    @Test
    fun nothingAskedYetShowsTheLoader() {
        val p = page(LibraryState.Idle)
        assertEquals(PageKind.WORKING, p.kind)
        assertEquals(CloudLibraryText.WORKING_TITLE, p.message?.title)
        assertFalse(p.selectEnabled)
        assertFalse(p.showChips)
    }

    @Test
    fun aFirstReadWithNoRowsShowsTheLoaderAndItsBarSaysHowFar() {
        val p = page(LibraryState.Reading(340, 1020, null))
        assertEquals(PageKind.WORKING, p.kind)
        assertEquals("Loading your cloud photos", p.message?.title)
        assertEquals(340f / 1020f, p.progress!!, 0.0001f)
        assertNull(page(LibraryState.Reading(0, 0, null)).progress)
        assertFalse(p.selectEnabled)
    }

    @Test
    fun tilesAppearAsPartsArriveAndSelectWaitsForTheWholeList() {
        val p = page(LibraryState.Reading(340, 1020, list))
        assertEquals(PageKind.GRID, p.kind)
        assertSame(list, p.rows)
        assertEquals(PageStatus("Loading your cloud photos", live = true), p.status)
        assertEquals("the bar under the line", 340f / 1020f, p.progress!!, 0.0001f)
        assertNull("the state line says it: no banner too", p.banner)
        assertFalse(p.selectEnabled)
    }

    @Test
    fun aSavedListShowsAtOnceWhileTheBucketIsLookedAtAgain() {
        val p = page(LibraryState.Reading(3, 12, list, saved))
        assertEquals(PageKind.GRID, p.kind)
        assertEquals(PageStatus("Checking for new items", live = true), p.status)
        assertEquals(0.25f, p.progress!!, 0.0001f)
        assertNull(p.banner)
        assertFalse(p.selectEnabled)
        assertTrue(p.showChips)
    }

    @Test
    fun aCompleteFreshListSaysHowMuchIsInTheCloudWithNoBannerAndNoButton() {
        val p = page(LibraryState.Ready(list, LibraryHealth(), saved, fresh = true))
        assertEquals(PageKind.GRID, p.kind)
        assertNull(p.banner)
        assertTrue(p.selectEnabled)
        assertTrue(p.showChips)
        assertEquals(PageStatus("3 items in your cloud, 3.0 KB"), p.status)
        assertNull(p.progress)
    }

    @Test
    fun anEmptyBucketShowsTheEmptyState() {
        val p = page(LibraryState.Ready(LibraryRows.EMPTY, LibraryHealth(objects = ObjectsCheck.CHECKED), saved, fresh = true))
        assertEquals(PageKind.MESSAGE, p.kind)
        assertEquals("Nothing in the cloud yet", p.message?.title)
        assertEquals("Photos show here after a backup.", p.message?.body)
        assertEquals("the one thing to do about it", PageAction.OPEN_BACKUP, p.message?.action)
        assertFalse(p.selectEnabled)
        assertFalse(p.showChips)
    }

    @Test
    fun aPartThatCannotBeReadOffersTryAgainExactlyWhenAnotherTryCanChangeIt() {
        fun banner(h: LibraryHealth) = page(LibraryState.Ready(list, h, saved, fresh = true)).banner
        // A part of the list lost under the comparison, or a comparison that did not finish: another try reads it again.
        for (h in listOf(
            LibraryHealth(unreadable = 1, objects = ObjectsCheck.PARTIAL), LibraryHealth(gaps = 1, objects = ObjectsCheck.PARTIAL, hidden = 4),
            LibraryHealth(unreadable = 1, objects = ObjectsCheck.CHECKED, hidden = 4, moreToRead = true),
        )) {
            assertTrue("$h", banner(h)!!.text.startsWith("Part of the list cannot be read"))
            assertEquals("$h", PageAction.TRY_AGAIN, banner(h)!!.action)
        }
        // Compared to the end with files past what a visit reads: another try would read the same ones.
        assertNull(banner(LibraryHealth(unreadable = 1, objects = ObjectsCheck.CHECKED, hidden = 4))!!.action)
        // With no rows the page and the banner agree.
        fun empty(h: LibraryHealth) = page(LibraryState.Ready(LibraryRows.EMPTY, h, saved, fresh = true)).message
        assertEquals(PageAction.TRY_AGAIN, empty(LibraryHealth(unreadable = 1, objects = ObjectsCheck.PARTIAL))?.action)
        // Compared, nothing left out, and a part unread: nothing another try could change, so none is offered.
        val whole = empty(LibraryHealth(gaps = 1, objects = ObjectsCheck.CHECKED))
        assertEquals("No items to show yet", whole?.title)
        assertNull(whole?.action)
    }

    @Test
    fun noRowsIsCalledAnEmptyBucketOnlyWhenTheBucketsOwnFilesWereComparedAndNoneIsLeftOut() {
        fun empty(h: LibraryHealth, fresh: Boolean = true) = page(LibraryState.Ready(LibraryRows.EMPTY, h, saved, fresh = fresh))
        // A first backup killed before its list was stored, and the records could not be read: three files are there and none is a row.
        val hidden = empty(LibraryHealth(objects = ObjectsCheck.PARTIAL, hidden = 3, moreToRead = true))
        assertEquals(PageKind.MESSAGE, hidden.kind)
        assertEquals("No items to show yet", hidden.message?.title)
        assertEquals("3 items in your cloud are not shown here yet. They are not gone.", hidden.message?.body)
        assertEquals(PageAction.TRY_AGAIN, hidden.message?.action)
        val cases = listOf(
            LibraryHealth(objects = ObjectsCheck.PARTIAL), LibraryHealth(), LibraryHealth(objects = ObjectsCheck.CHECKED, hidden = 2, moreToRead = true),
            LibraryHealth(objects = ObjectsCheck.PARTIAL, unreadable = 1), LibraryHealth(objects = ObjectsCheck.PARTIAL, badLines = 1),
        )
        for (h in cases) {
            val p = empty(h)
            assertFalse("$h", p.message?.title == "Nothing in the cloud yet")
            assertEquals("$h", PageAction.TRY_AGAIN, p.message?.action)
            assertFalse(p.selectEnabled)
        }
        assertEquals("Could not check everything in your cloud. Some items may be missing here; they are not gone.", empty(LibraryHealth(objects = ObjectsCheck.PARTIAL)).message?.body)
        // Past what a visit reads there is no Try again, and still no claim that the bucket is empty.
        val forNow = empty(LibraryHealth(objects = ObjectsCheck.CHECKED, hidden = 9))
        assertEquals("No items to show yet", forNow.message?.title)
        assertNull(forNow.message?.action)
        // While the bucket's files are being compared nothing is said of what it holds.
        val checking = empty(LibraryHealth(objects = ObjectsCheck.CHECKING))
        assertEquals(PageKind.WORKING, checking.kind)
        assertEquals("Checking your library", checking.message?.title)
        // Compared, none left out, and only a note that is no doubt about the files: empty.
        assertEquals("Nothing in the cloud yet", empty(LibraryHealth(objects = ObjectsCheck.CHECKED, keyObjectMissing = true)).message?.title)
    }

    @Test
    fun offlineWithASavedListShowsItWithTheDay() {
        val p = page(LibraryState.Offline(list, saved))
        assertEquals(PageKind.GRID, p.kind)
        assertEquals(PageStatus("Offline: showing what is saved on this phone (as of 27 Dec, 14:02)."), p.status)
        assertNull("nothing is wrong with the list: no banner", p.banner)
        assertFalse(p.selectEnabled)
    }

    @Test
    fun offlineWithNoSavedListSaysToConnect() {
        for (rows in listOf(null, LibraryRows.EMPTY)) {
            val p = page(LibraryState.Offline(rows, 0))
            assertEquals(PageKind.MESSAGE, p.kind)
            assertEquals("Connect to the internet to see what is in the cloud.", p.message?.body)
            assertEquals(PageAction.TRY_AGAIN, p.message?.action)
        }
    }

    @Test
    fun mobileDataAsksBeforeAnythingIsLoaded() {
        val bare = page(LibraryState.NeedsMeteredOk(4_000_000, null))
        assertEquals(PageKind.MESSAGE, bare.kind)
        assertEquals("On mobile data", bare.message?.title)
        assertEquals("Use mobile data this time", bare.message?.action?.label)
        assertEquals(CloudLibraryText.meteredBody(4_000_000), bare.message?.body)
        val saved = page(LibraryState.NeedsMeteredOk(4_000_000, list, saved))
        assertEquals(PageKind.GRID, saved.kind)
        assertEquals(PageStatus(CloudLibraryText.metered(4_000_000), action = PageAction.USE_MOBILE_DATA), saved.status)
        assertNull(saved.banner)
        assertFalse(saved.selectEnabled)
    }

    @Test
    fun connectionsOffOffersBackUp() {
        val p = page(LibraryState.Refused(CloudWhy.NOT_ALLOWED), host = "s3.example.invalid")
        assertEquals(PageKind.MESSAGE, p.kind)
        assertEquals("Connections to s3.example.invalid are off", p.message?.title)
        assertEquals("Turn them on in Back up.", p.message?.body)
        assertEquals(PageAction.OPEN_BACKUP, p.message?.action)
        assertTrue(p.message!!.error)
    }

    @Test
    fun aRefusedBucketUsesTheV1WordsAndOnlyAnUnreachableOneOffersTryAgain() {
        for (why in CloudWhy.entries.filter { it != CloudWhy.NOT_ALLOWED }) {
            val p = page(LibraryState.Refused(why))
            assertEquals(why.name, PageKind.MESSAGE, p.kind)
            assertEquals(why.name, CloudLibraryText.refusedTitle(why), p.message?.title)
            assertEquals(why.name, CloudLibraryText.refusedBody(why), p.message?.body)
            assertEquals(why.name, if (why == CloudWhy.NO_CONNECTION) PageAction.TRY_AGAIN else PageAction.OPEN_BACKUP, p.message?.action)
            assertFalse(p.selectEnabled)
        }
    }

    @Test
    fun anUnreachableBucketKeepsTheSavedListUnderAWarning() {
        val p = page(LibraryState.Refused(CloudWhy.NO_CONNECTION, list, saved))
        assertEquals(PageKind.GRID, p.kind)
        assertTrue("the line is the warning", p.status!!.warn)
        assertEquals(PageAction.TRY_AGAIN, p.status?.action)
        assertEquals("Could not reach the cloud. Showing what is saved on this phone (as of 27 Dec, 14:02).", p.status?.text)
        assertNull("said once", p.banner)
        assertFalse(p.selectEnabled)
    }

    @Test
    fun aPartOfTheListThatCannotBeReadIsTheMostUrgentBanner() {
        val health = LibraryHealth(unreadable = 3, lost = 5, keyObjectMissing = true)
        val p = page(LibraryState.Ready(list, health, saved, fresh = false))
        assertEquals(BannerTone.WARNING, p.banner?.tone)
        assertTrue(p.banner!!.text.startsWith("Part of the list cannot be read. "))
        assertTrue(p.banner!!.text.contains("5 items are missing in the cloud"))
        assertNull(p.banner?.action)
        assertTrue("Select stays on: the files are not necessarily gone", p.selectEnabled)
    }

    @Test
    fun gapsAndBadLinesAreAnIncompleteListToo() {
        for (health in listOf(LibraryHealth(gaps = 2), LibraryHealth(badLines = 4))) {
            val p = page(LibraryState.Ready(list, health, saved, fresh = true))
            assertEquals(CloudLibraryText.INCOMPLETE_LIST, p.banner?.text)
        }
    }

    @Test
    fun whileTheBucketsFilesAreComparedThePageSaysSoAndClaimsNoTotal() {
        val p = page(LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.CHECKING, lost = 5), saved, fresh = true))
        assertEquals(PageKind.GRID, p.kind)
        assertEquals("the grid is there at once", list.size, p.rows.size)
        assertEquals("Checking your library. 3 items so far, 3.0 KB.", p.status?.text)
        assertTrue("TalkBack hears it, and the bar moves", p.status!!.live)
        assertNull("the line says it; what is lost waits for the whole list", p.banner)
        assertFalse("no \"in your cloud\" total while more may come", p.status!!.text.contains("in your cloud"))
    }

    @Test
    fun itemsTheListDoesNotNameYetAreSaidAsBeingRepairedAndTheListIsWhole() {
        val p = page(LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 23, keyObjectMissing = true), saved, fresh = true))
        assertEquals("23 items are shown here, and the next backup adds them to the list.", p.banner?.text)
        assertEquals(BannerTone.INFO, p.banner?.tone)
        assertTrue("every item is shown: the total is the cloud's", p.status!!.text.contains("in your cloud"))
    }

    @Test
    fun aComparisonThatCouldNotBeFinishedOrLeftItemsOutIsNeverShownAsAWholeList() {
        val partial = page(LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.PARTIAL, unlisted = 4), saved, fresh = true))
        assertEquals(CloudLibraryText.COULD_NOT_CHECK, partial.banner?.text)
        assertEquals(BannerTone.WARNING, partial.banner?.tone)
        assertEquals(PageAction.TRY_AGAIN, partial.banner?.action)
        assertEquals("3 items so far, 3.0 KB", partial.status?.text)
        val hidden = page(LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 2000, hidden = 310, moreToRead = true), saved, fresh = true))
        assertEquals("310 items in your cloud are not shown here yet. They are not gone.", hidden.banner?.text)
        assertEquals(PageAction.TRY_AGAIN, hidden.banner?.action)
        assertTrue(hidden.status!!.text.startsWith("3 items so far"))
        // Past what one visit keeps, another visit would read the same ones: no Try again, and the words say what does add them.
        val forNow = page(LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 2000, hidden = 310), saved, fresh = true))
        assertEquals("310 items in your cloud are not shown here yet. They are not gone, and the next backups add them.", forNow.banner?.text)
        assertNull(forNow.banner?.action)
        assertTrue(forNow.status!!.text.startsWith("3 items so far"))
        // A look that failed part way keeps Try again whatever it says of more.
        assertEquals(PageAction.TRY_AGAIN, page(LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.PARTIAL, hidden = 5), saved, fresh = true)).banner?.action)
        // A damaged part with files that may be missing is still the most urgent thing to say.
        val damaged = page(LibraryState.Ready(list, LibraryHealth(unreadable = 1, objects = ObjectsCheck.PARTIAL), saved, fresh = true))
        assertTrue(damaged.banner!!.text.startsWith("Part of the list cannot be read."))
    }

    @Test
    fun aDamagedPartIsNotSaidOnceEveryFileOfTheBucketIsShown() {
        // The rebuild drill's second finding: a gap that can never be filled must not call a whole list incomplete for ever.
        for (health in listOf(LibraryHealth(gaps = 1), LibraryHealth(unreadable = 2), LibraryHealth(badLines = 3))) {
            val p = page(LibraryState.Ready(list, health.copy(objects = ObjectsCheck.CHECKED), saved, fresh = true))
            assertNull("$health", p.banner)
            assertTrue(p.status!!.text.contains("in your cloud"))
        }
        val repaired = page(LibraryState.Ready(list, LibraryHealth(gaps = 1, objects = ObjectsCheck.CHECKED, unlisted = 8), saved, fresh = true))
        assertTrue(repaired.banner!!.text.startsWith("8 items are shown here"))
    }

    @Test
    fun theBannersComeInOrderOfUrgency() {
        // A check that could not be made beats lost items, which beat the key file note.
        val notFresh = page(LibraryState.Ready(list, LibraryHealth(lost = 5, keyObjectMissing = true), saved, fresh = false))
        assertEquals(PageAction.TRY_AGAIN, notFresh.banner?.action)
        assertTrue(notFresh.banner!!.text.startsWith("Could not check the cloud for new items."))
        val lost = page(LibraryState.Ready(list, LibraryHealth(lost = 5, keyObjectMissing = true), saved, fresh = true))
        assertEquals("5 items are missing in the cloud. They are marked and cannot be restored.", lost.banner?.text)
        assertEquals(BannerTone.WARNING, lost.banner?.tone)
        val key = page(LibraryState.Ready(list, LibraryHealth(keyObjectMissing = true), saved, fresh = true))
        assertEquals(CloudLibraryText.KEY_OBJECT_MISSING, key.banner?.text)
        assertNotNull(key.status)
    }

    @Test
    fun theButtonsOfEveryPageHaveTheirWords() {
        assertEquals(listOf("Try again", "Use mobile data this time", "Open Back up", "Show all"), PageAction.entries.map { it.label })
        assertEquals(listOf("All", "Not on this phone", "Videos", "Not restored", "Hidden from Photos"), LibraryFilter.entries.map { it.label })
    }

    /** Emulator, 31 Dec: a stopped restore's card over a list warning drew two red cards with two filled buttons. */
    @Test
    fun onlyTheFirstWarningTakesTheWarningColours() {
        assertEquals(BannerTone.WARNING, CloudLibraryPage.bannerTone(BannerTone.WARNING, cardWarns = false))
        assertEquals("the restore card warns already: the banner is quiet", BannerTone.NEUTRAL, CloudLibraryPage.bannerTone(BannerTone.WARNING, cardWarns = true))
        for (tone in listOf(BannerTone.INFO, BannerTone.NEUTRAL)) for (card in listOf(true, false)) assertEquals(tone, CloudLibraryPage.bannerTone(tone, card))
        val screen = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudLibraryScreen.kt" }.second)
        assertTrue("the screen asks it", screen.contains("tone = CloudLibraryPage.bannerTone(banner.tone, cardWarns),"))
    }

    /** One thing to do per page: the state line and the banner never both carry a button, and a page with no tiles has no state line. */
    @Test
    fun everyPageOffersAtMostOneButtonAndSaysItsStateOnce() {
        val healths = listOf(
            LibraryHealth(), LibraryHealth(objects = ObjectsCheck.CHECKING), LibraryHealth(objects = ObjectsCheck.PARTIAL), LibraryHealth(objects = ObjectsCheck.CHECKED, hidden = 4, moreToRead = true),
            LibraryHealth(unreadable = 1, objects = ObjectsCheck.PARTIAL), LibraryHealth(lost = 2), LibraryHealth(keyObjectMissing = true), LibraryHealth(objects = ObjectsCheck.CHECKED, unlisted = 3),
        )
        val states = buildList {
            add(LibraryState.Idle)
            for (rows in listOf(null, list)) {
                add(LibraryState.Reading(1, 4, rows))
                add(LibraryState.Offline(rows, saved))
                add(LibraryState.NeedsMeteredOk(4_000_000, rows, saved))
                for (why in CloudWhy.entries) add(LibraryState.Refused(why, rows, saved))
            }
            for (h in healths) for (fresh in listOf(true, false)) for (rows in listOf(list, LibraryRows.EMPTY)) add(LibraryState.Ready(rows, h, saved, fresh))
        }
        for (state in states) {
            val p = page(state)
            assertTrue("$state: one button", listOfNotNull(p.status?.action, p.banner?.action, p.message?.action).size <= 1)
            if (p.kind == PageKind.GRID) {
                assertNotNull("$state: tiles have their line", p.status)
                assertNull("$state", p.message)
            } else {
                assertNull("$state: the title is the state", p.status)
                assertNull("$state", p.banner)
                assertNotNull("$state", p.message)
            }
            // A refused cloud is said in the Back up page's own words (BackupMessages), which are not this screen's to choose.
            if (state is LibraryState.Refused) continue
            val said = listOfNotNull(p.status?.text, p.banner?.text, p.message?.title, p.message?.body)
            for (word in listOf("bucket", " parts", "ledger", "checksum", "index", "batch")) assertTrue("$state: $word", said.none { it.contains(word, ignoreCase = true) })
        }
    }

    @Test
    fun deleteFromCloudIsOffUntilTheListOfThisVisitIsCompleteAndFresh() {
        val checked = LibraryHealth(objects = ObjectsCheck.CHECKED)
        val ready = page(LibraryState.Ready(list, checked, saved, fresh = true))
        assertNull("complete and checked against the cloud now", ready.deleteOff)
        assertEquals("Delete from cloud", CloudLibraryPage.deleteLabel(ready.deleteOff))
        // Every other list shows items that can be chosen (Select is on for the Ready ones) and none of them may be deleted.
        val off = mapOf(
            "a saved list that could not be checked" to LibraryState.Ready(list, checked, saved, fresh = false),
            "its files not compared" to LibraryState.Ready(list, LibraryHealth(), saved, fresh = true),
            "still being checked" to LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.CHECKING), saved, fresh = true),
            "read in part" to LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.PARTIAL), saved, fresh = true),
            "files left out" to LibraryState.Ready(list, LibraryHealth(objects = ObjectsCheck.CHECKED, hidden = 2), saved, fresh = true),
            "reading" to LibraryState.Reading(1, 3, list, saved),
            "offline" to LibraryState.Offline(list, saved),
            "mobile data" to LibraryState.NeedsMeteredOk(4_000_000, list, saved),
            "refused" to LibraryState.Refused(CloudWhy.NO_CONNECTION, list, saved),
        )
        for ((what, state) in off) {
            val p = page(state)
            assertEquals(what, DeleteText.OFF_LIST, p.deleteOff)
            assertEquals(what, DeleteText.OFF_LIST, CloudLibraryPage.deleteOff(state))
            assertEquals(what, "Delete from cloud. Off until the list of this visit is complete and checked against your cloud.", CloudLibraryPage.deleteLabel(p.deleteOff))
        }
        assertTrue("Select and Restore stay on for a saved list: only the bin is stricter", page(off.getValue("a saved list that could not be checked")).selectEnabled)
        // The bin follows the page's rule and says why it is off; the phone not looked at yet is the second reason.
        val screen = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/cloudlib/CloudLibraryScreen.kt").readText()
        val complete = page(LibraryState.Ready(list, checked, saved, fresh = true))
        assertNull(CloudLibraryPage.binOff(complete, list))
        assertEquals(DeleteText.OFF_PHONE, CloudLibraryPage.binOff(complete, MarksPending(list)))
        assertFalse("nothing chosen", CloudLibraryPage.binOn(complete, list, chosen = false))
        assertTrue(CloudLibraryPage.binOn(complete, list, chosen = true))
        assertTrue(screen.contains("val off = CloudLibraryPage.binOff(page, tiles.rows)"))
        assertTrue(screen.contains("ToolbarAction(CloudLibraryPage.deleteLabel(off), Icons.Outlined.Delete,"))
        assertTrue(screen.contains("enabled = CloudLibraryPage.binOn(page, tiles.rows, selection.ids.isNotEmpty()), destructive = true)"))
        assertEquals("the bin is the only way to the confirm sheet", 1, Regex("""deleting = CloudTiles\.deleteItems\(""").findAll(screen).count())
    }
}
