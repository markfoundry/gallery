package com.markfoundry.gallery.ui.cleanup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.data.CleanupReport
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.domain.DuplicateSet
import com.markfoundry.gallery.domain.Trash
import com.markfoundry.gallery.testItem
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Cleanup summary card says what its big number counts, and the number and the bar agree (backup2-5, backup2-15, backup2-6). */
class CleanupHeroTest {
    private val us = Locale.US
    private val keeper = testItem(1, sizeBytes = 3_000_000)
    private val copy = testItem(2, sizeBytes = 3_000_000)
    private val screenshot = testItem(3, sizeBytes = 1_000_000)
    private val video = testItem(4, sizeBytes = 412_000_000, isVideo = true)

    @Test
    fun theNumberCountsTheSuggestedCopiesAndTheCardSaysWhatElseTheBarHolds() {
        val report = CleanupReport(duplicates = listOf(DuplicateSet("x", keeper, listOf(copy))), screenshots = listOf(screenshot))
        val hero = CleanupOverview.hero(report)
        assertEquals(3_000_000L, hero.bytes)
        assertEquals(1_000_000L, hero.moreBytes)
        assertEquals("You could free up to", hero.lead)
        assertEquals("Plus 1 MB more to review in the lists below", hero.moreLine(us))
        // The number and the line add up to the bar, which is all the card draws.
        assertEquals(CleanupOverview.segments(report).sumOf { it.second }, hero.bytes + hero.moreBytes)
    }

    @Test
    fun theNumberAndTheBarAgreeWhenNothingIsPreselectedAndWhenOnlyDuplicatesExist() {
        val noDuplicates = CleanupReport(screenshots = listOf(screenshot), large = listOf(video))
        val a = CleanupOverview.hero(noDuplicates)
        assertEquals("Found to review", a.lead)
        assertEquals(0L, a.moreBytes)
        assertNull(a.moreLine(us))
        assertEquals("the number is the whole bar", CleanupOverview.segments(noDuplicates).sumOf { it.second }, a.bytes)
        val onlyDuplicates = CleanupReport(duplicates = listOf(DuplicateSet("x", keeper, listOf(copy))))
        val b = CleanupOverview.hero(onlyDuplicates)
        assertNull(b.moreLine(us))
        assertEquals(CleanupOverview.segments(onlyDuplicates).sumOf { it.second }, b.bytes)
    }

    @Test
    fun theCardIsReadWithTheLineUnderTheNumberAndBothSentencesOfThePromise() {
        val report = CleanupReport(duplicates = listOf(DuplicateSet("x", keeper, listOf(copy))), screenshots = listOf(screenshot))
        val said = CleanupOverview.hero(report).spoken(us)
        assertEquals(
            "You could free up to 3 megabytes. Plus 1 megabyte more to review in the lists below. " +
                "Nothing is removed until you review it. Removed items stay in Trash for ${Trash.RETENTION_DAYS} days.",
            said,
        )
        assertTrue("the visible second sentence is read too", "Removed items stay in Trash for ${Trash.RETENTION_DAYS} days" in said)
        assertEquals("Found 413 megabytes to review. ${Hero.PROMISE}", CleanupOverview.hero(CleanupReport(screenshots = listOf(screenshot), large = listOf(video))).spoken(us))
    }

    @Test
    fun whileCheckingThereIsNoNumberNoMoreLineAndTheSamePromise() {
        val hero = CleanupOverview.hero(CleanupReport(ready = setOf(CleanupKind.SCREENSHOTS)))
        assertTrue(hero.checking)
        assertNull(hero.moreLine(us))
        assertEquals("Checking your library. ${Hero.PROMISE}", hero.spoken(us))
        assertEquals("a report that is not there yet", "Checking your library. ${Hero.PROMISE}", CleanupOverview.hero(null).spoken(us))
        assertFalse(CleanupOverview.hero(CleanupReport()).checking)
    }

    @Test
    fun theSummaryCardShowsAndSpeaksTheSameWordsFromTheModel() {
        val code = SourceScan.code(File(SourceScan.main, "ui/cleanup/OverviewScreen.kt"))
        val card = code.substring(code.indexOf("private fun SummaryCard("), code.indexOf("private const val APPEAR_FROM"))
        assertTrue(card.contains("val hero = CleanupOverview.hero(report)"))
        assertTrue(card.contains("val spoken = hero.spoken()"))
        assertTrue(card.contains("hero.moreLine()"))
        assertTrue("the visible promise is the one that is read", card.contains("Hero.PROMISE"))
    }

    // ---- the Dot legend ----

    @Test
    fun theDotNamesShareAColumnUntilItWouldTakeMoreThanHalfTheCardThenSitAboveTheirDots() {
        assertFalse("font 1.0: 'SCREENSHOTS' is about a quarter of a 900 px card", DotLegend.stacked(widestPx = 260, rowPx = 900, gapPx = 24))
        assertFalse("exactly half is still side by side", DotLegend.stacked(widestPx = 426, rowPx = 900, gapPx = 24))
        assertTrue("font 2.0: the same name needs more than half", DotLegend.stacked(widestPx = 427, rowPx = 900, gapPx = 24))
        assertTrue(DotLegend.stacked(widestPx = 600, rowPx = 900, gapPx = 24))
        assertFalse("nothing to show", DotLegend.stacked(0, 900, 24))
    }

    @Test
    fun theDotNamesNeverWrapOrBreak() {
        val code = SourceScan.code(File(SourceScan.main, "ui/cleanup/OverviewScreen.kt"))
        val rows = code.substring(code.indexOf("private fun DotSegmentRows("), code.indexOf("private fun CategoryRow("))
        assertTrue(rows.contains("maxLines = 1, softWrap = false"))
        assertTrue(rows.contains("DotLegend.stacked(widest, constraints.maxWidth, gap)"))
        assertFalse("no fixed share of the row for the names", rows.contains("weight(DOT_LABEL_WEIGHT)"))
    }

    // ---- the Free up space card (backup2-4) ----

    @Test
    fun theFreeUpCardSaysItNeedsADriveBackupOnlyWhenTheBackupIsReadAndHasNoDrive() {
        val none = BackupConfig()
        val drive = BackupConfig(treeUri = "content://tree/primary%3ABackup")
        val bucket = BackupConfig(cloudTarget = "b2:bucket")
        assertEquals("Needs a drive backup first", CleanupOverview.freeUpLine(null, none))
        assertEquals("a bucket is not a drive", "Needs a drive backup first", CleanupOverview.freeUpLine(null, bucket))
        assertNull("the backup is not read yet: nothing rather than a line that may change", CleanupOverview.freeUpLine(null, null))
        assertNull("a drive is chosen and the card has nothing to say: not our line", CleanupOverview.freeUpLine(null, drive))
        assertEquals("its own line wins", "5.0 GB in Trash. Empty it to free the space", CleanupOverview.freeUpLine("5.0 GB in Trash. Empty it to free the space", none))
        assertEquals("About 9.0 GB is backed up on SSD and can leave this phone", CleanupOverview.freeUpLine("About 9.0 GB is backed up on SSD and can leave this phone", drive))
    }

    @Test
    fun theToolCardsOfTheOverviewAreRowsWithAChevronAndTheNoDriveLine() {
        val code = SourceScan.code(File(SourceScan.main, "ui/cleanup/OverviewScreen.kt"))
        val cards = code.substring(code.indexOf("private fun ToolCards("), code.indexOf("private fun RescanLine("))
        assertTrue(cards.contains("LocalToolCardIsRow provides true"))
        assertTrue(cards.contains("CleanupOverview.freeUpLine(freeUpStatus, backup)"))
        assertTrue("read without a flash of the default", cards.contains("rememberOpenedStore(BackupStores::config)?.flow?.collectAsStateWithLifecycle()?.value"))
        val tool = SourceScan.code(File(SourceScan.main, "ui/components/ToolCard.kt"))
        assertTrue("the Library grid has no chevron: it is opt-in", tool.contains("compositionLocalOf { false }"))
        val dot = tool.substring(tool.indexOf("if (dot) {"), tool.indexOf("} else {", tool.indexOf("if (dot) {")))
        assertTrue("Dot: the outline of every other Dot card and no fill", dot.contains("containerFill(") && dot.contains(".dotOutlined()") && dot.contains("containerShape(GalleryShape.l)"))
    }

    // ---- how a list is used (backup2-14) ----

    @Test
    fun theReviewListsSayHowToSelectUntilSomethingIsSelected() {
        assertEquals("Tap to select. Press and hold to look closer.", CleanupText.SELECT_HINT)
        assertFalse("no em dash", '\u2014' in CleanupText.SELECT_HINT)
        val code = SourceScan.code(File(SourceScan.main, "ui/cleanup/ReviewListScreen.kt"))
        assertTrue("shown for a list with items and while nothing is selected", code.contains("if (ready && all.isNotEmpty() && !selection.active) SelectHint()"))
        // The hint says what the grid really does: a tap toggles, a long press compares.
        assertTrue(code.contains("onOpen = { i -> sections.items.getOrNull(i)?.let { selection.toggle(it.id) } }") && code.contains("onLongPress = ::compare"))
        assertTrue(code.contains("onToggle = { selection.toggle(it.id) }") && code.contains("compare(i)"))
    }
}
