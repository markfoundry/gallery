package com.markfoundry.gallery.ui.cleanup

import com.markfoundry.gallery.data.CleanupReport
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ScanPhase
import com.markfoundry.gallery.data.ScanProgress
import com.markfoundry.gallery.domain.BlurScore
import com.markfoundry.gallery.domain.BlurryItem
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.domain.DuplicateSet
import com.markfoundry.gallery.domain.LargeSort
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.domain.SimilarSet
import com.markfoundry.gallery.testItem
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupOverviewTest {
    private val us = Locale.US
    private val a = testItem(1, sizeBytes = 3_000_000)
    private val b = testItem(2, sizeBytes = 3_000_000).copy(bucket = "WhatsApp Images")
    private val c = testItem(3, sizeBytes = 3_000_000)
    private val video = testItem(4, sizeBytes = 412_000_000, isVideo = true)

    @Test
    fun rowsSayCountAndSizeOrWhyNot() {
        val report = CleanupReport(duplicates = listOf(DuplicateSet("x", a, listOf(b, c))), large = listOf(video))
        val rows = CleanupOverview.rows(report, null, us).associateBy { it.kind }
        // The count is the copies that would go (the keeper stays), so it agrees with the 6 MB beside it and with "Move 2 to Trash, 6 MB" inside.
        assertEquals("2 extra copies, 6 MB", rows.getValue(CleanupKind.DUPLICATES).supporting(us))
        assertEquals("Duplicates, 2 extra copies, 6 megabytes", rows.getValue(CleanupKind.DUPLICATES).spoken(us))
        assertEquals("1 video, 412 MB", rows.getValue(CleanupKind.LARGE).supporting(us))
        assertEquals(RowStatus.EMPTY, rows.getValue(CleanupKind.BLURRY).status)
        assertEquals("Nothing found", rows.getValue(CleanupKind.BLURRY).supporting(us))
        assertEquals(listOf(1L, 2L), rows.getValue(CleanupKind.DUPLICATES).preview.map { it.id })
    }

    @Test
    fun aRowSaysTheSameThingsAsThePageItOpens() {
        val shot = testItem(5, sizeBytes = 33_000)
        val report = CleanupReport(duplicates = listOf(DuplicateSet("x", a, listOf(b))), screenshots = listOf(shot, testItem(6, sizeBytes = 1_000)))
        val rows = CleanupOverview.rows(report, null, us).associateBy { it.kind }
        // Screenshots: the page says "2 photos, 34 KB" (CleanupText.listSubtitle), and so does the row.
        assertEquals(CleanupText.listSubtitle(report.screenshots, us), rows.getValue(CleanupKind.SCREENSHOTS).supporting(us))
        assertEquals("2 photos, 34 KB", rows.getValue(CleanupKind.SCREENSHOTS).supporting(us))
        // Duplicates: one extra copy, and the size of that copy: what the page's button moves.
        assertEquals("1 extra copy, 3 MB", rows.getValue(CleanupKind.DUPLICATES).supporting(us))
        assertEquals(CleanupText.moveLabel(1, 3_000_000, us).substringAfter(", "), rows.getValue(CleanupKind.DUPLICATES).supporting(us).substringAfter(", "))
    }

    @Test
    fun unfinishedKindsAreCheckingWithTheirOwnProgress() {
        val partial = CleanupReport(large = listOf(video), ready = setOf(CleanupKind.SCREENSHOTS, CleanupKind.LARGE))
        val rows = CleanupOverview.rows(partial, ScanProgress(ScanPhase.EXACT, 5, 10), us).associateBy { it.kind }
        assertEquals(RowStatus.CHECKING, rows.getValue(CleanupKind.DUPLICATES).status)
        assertEquals(0.5f, rows.getValue(CleanupKind.DUPLICATES).progress!!, 1e-6f)
        assertEquals(0f, rows.getValue(CleanupKind.SIMILAR).progress!!, 1e-6f)
        assertEquals(RowStatus.READY, rows.getValue(CleanupKind.LARGE).status)
        assertEquals(RowStatus.EMPTY, rows.getValue(CleanupKind.SCREENSHOTS).status)
        assertEquals(1f, CleanupOverview.progressOf(CleanupKind.DUPLICATES, ScanProgress(ScanPhase.SIMILAR, 1, 9)))
        assertNull(CleanupOverview.progressOf(CleanupKind.BLURRY, null))
        assertTrue(CleanupOverview.rows(null, null, us).all { it.status == RowStatus.CHECKING })
    }

    @Test
    fun segmentsAndTheNothingState() {
        assertTrue(CleanupOverview.nothingAtAll(CleanupReport()))
        assertFalse(CleanupOverview.nothingAtAll(CleanupReport(ready = emptySet())))
        val report = CleanupReport(duplicates = listOf(DuplicateSet("x", a, listOf(b))), large = listOf(video))
        assertEquals(listOf(CleanupKind.DUPLICATES to 3_000_000L, CleanupKind.LARGE to 412_000_000L), CleanupOverview.segments(report))
    }
}

class CleanupTextTest {
    private val us = Locale.US
    private val zone = ZoneId.of("UTC")

    @Test
    fun setTilesReadLikeTheDesign() {
        val wa = testItem(2, width = 1600, height = 1200).copy(bucket = "WhatsApp Images")
        val cam = testItem(1, width = 4080, height = 3060)
        assertEquals("Copy 2 of 3, WhatsApp Images, 1600 by 1200, selected for Trash", CleanupText.setTile(CleanupKind.DUPLICATES, wa, 1, 3, keeper = false, selected = true, locale = us))
        assertEquals("Kept. Camera, 4080 by 3060", CleanupText.setTile(CleanupKind.DUPLICATES, cam, 0, 3, keeper = true, selected = false, locale = us))
        assertEquals("Best shot. Camera, 4080 by 3060", CleanupText.setTile(CleanupKind.SIMILAR, cam, 0, 3, keeper = true, selected = false, locale = us))
        assertEquals("Copy 1 of 3, Camera, 4080 by 3060, selected for Trash", CleanupText.setTile(CleanupKind.DUPLICATES, cam, 0, 3, keeper = true, selected = true, locale = us))
    }

    @Test
    fun labelsStateCountAndSize() {
        assertEquals("Move 117 to Trash, 1.1 GB", CleanupText.moveLabel(117, 1_100_000_000, us))
        assertEquals("Move 1 item to Trash, 388 megabytes", CleanupText.moveSpoken(1, 388_000_000, us))
        val set = ReviewSet("d:x", listOf(testItem(1, sizeBytes = 3_000_000), testItem(2, sizeBytes = 3_000_000), testItem(3, sizeBytes = 3_000_000)), 1)
        assertEquals("3 copies, 9 MB", CleanupText.setLine(CleanupKind.DUPLICATES, set, us))
        assertEquals("3 shots, 9 MB", CleanupText.setLine(CleanupKind.SIMILAR, set, us))
        assertEquals("3 items in 1 set", CleanupText.setsSubtitle(listOf(set), us))
    }

    @Test
    fun largeRowsShowSizeDurationAndQuality() {
        val v = testItem(9, takenMs = 1_786_474_920_000, sizeBytes = 412_000_000, width = 3840, height = 2160, isVideo = true)
            .copy(durationMs = 221_000, name = "VID_20260811_1902.mp4")
        assertEquals("412 MB, 3:41, 4K", CleanupText.largeDetails(v, us))
        assertEquals("11 Aug 2026, Camera", CleanupText.largeWhere(v, zone, us))
        assertEquals("VID_20260811_1902.mp4, 412 megabytes, 3:41, 4K, 11 Aug 2026, Camera, selected for Trash", CleanupText.largeRow(v, true, zone, us))
        val pano = testItem(10, sizeBytes = 41_000_000, width = 15872, height = 3744)
        assertEquals("41 MB, 15872 × 3744", CleanupText.largeDetails(pano, us))
        assertEquals("41 megabytes, 15872 by 3744", CleanupText.largeDetails(pano, us, spoken = true))
        assertEquals("1080p", CleanupText.quality(1080, 1920))
        assertEquals("720p", CleanupText.quality(1280, 720))
        assertEquals("1:02:07", CleanupText.duration(3_727_000))
        assertEquals("38 videos, 1.9 GB", CleanupText.listSubtitle(List(38) { testItem(it + 1L, sizeBytes = 50_000_000, isVideo = true) }, us))
    }

    @Test
    fun folderFallsBackToThePath() {
        assertEquals("Download", CleanupText.folder(testItem(1).copy(bucket = "", relativePath = "Download/")))
        assertEquals("Internal storage", CleanupText.folder(testItem(1).copy(bucket = "", relativePath = "")))
    }
}

class SetReviewTest {
    private fun set(key: String, vararg ids: Long, suggested: Long = ids.first()) = ReviewSet(key, ids.map { testItem(it, sizeBytes = 1_000) }, suggested)

    private val one = set("d:a", 1, 2, 3)
    private val two = set("d:b", 4, 5)

    @Test
    fun duplicatesStartWithEveryCopyButTheKeeperAndOnlyOnce() {
        val r = SetReview().prepare(listOf(one, two), preselect = true)
        assertEquals(setOf(2L, 3L, 5L), r.selected)
        // The user clears a copy; a rescan (same sets) must not select it again.
        val cleared = r.toggle(one, 2).first.prepare(listOf(one, two), preselect = true)
        assertEquals(setOf(3L, 5L), cleared.selected)
        assertEquals(cleared, cleared.prepare(listOf(one, two), preselect = true))
    }

    @Test
    fun similarStartsWithNothing() {
        assertTrue(SetReview().prepare(listOf(one, two), preselect = false).selected.isEmpty())
    }

    @Test
    fun theLastItemOfASetIsRefusedOnceThenTaken() {
        val r = SetReview().prepare(listOf(one), preselect = true)
        val (refused, first) = r.toggle(one, 1)
        assertEquals(Toggle.REFUSED, first)
        assertEquals(setOf(2L, 3L), refused.selected)
        assertTrue(refused.warns(one))
        // One tap can never trash the whole set.
        assertEquals(listOf(2L, 3L), refused.trashable(listOf(one)).map { it.id })
        val (all, second) = refused.toggle(one, 1)
        assertEquals(Toggle.SELECTED_ALL, second)
        assertEquals(listOf(1L, 2L, 3L), all.trashable(listOf(one)).map { it.id })
        // Changing the set again starts over.
        val (back, third) = all.toggle(one, 3)
        assertEquals(Toggle.UNSELECTED, third)
        assertFalse(back.warns(one))
    }

    @Test
    fun keepThisOneMovesTheKeeper() {
        val r = SetReview().prepare(listOf(one), preselect = false).keep(one, 3)
        assertEquals(3L, r.keeperOf(one))
        assertEquals(setOf(1L, 2L), r.selected)
        assertEquals(listOf(1L, 2L), r.rest(one).map { it.id })
        // A keeper that left the set falls back to the suggestion.
        val shrunk = set("d:a", 1, 2)
        assertEquals(1L, r.keeperOf(shrunk))
    }

    @Test
    fun selectSuggestedAndClear() {
        val r = SetReview().prepare(listOf(one, two), preselect = false).selectSuggested(listOf(one, two))
        assertEquals(setOf(2L, 3L, 5L), r.selected)
        assertTrue(r.clear().selected.isEmpty())
    }

    @Test
    fun trashedItemsAndGoneSetsAreForgotten() {
        val r = SetReview().prepare(listOf(one, two), preselect = true).keep(two, 5)
        val after = r.prepare(listOf(set("d:a", 1, 3)), preselect = true)
        assertEquals(setOf(3L), after.selected)
        assertTrue(after.keepers.isEmpty())
    }

    @Test
    fun undoBringsBackTheChoicesOnceTheItemsAreBack() {
        // Copy 1 kept instead of the suggestion, the whole of set one insisted on, then moved to Trash.
        val before = SetReview().prepare(listOf(one, two), preselect = true).keep(one, 3).toggle(one, 3).first.toggle(one, 3).first
        assertEquals(listOf(1L, 2L, 3L), before.trashable(listOf(one)).map { it.id })
        val pending = PendingUndo(before, listOf(one), setOf(1L, 2L, 3L))
        // The set left the library, and meanwhile the user cleared a copy in set two.
        val gone = before.prepare(listOf(two), preselect = true).toggle(two, 5).first
        assertFalse(pending.isBackIn(listOf(two)))
        // The reload brings set one back: it returns exactly as it was, set two keeps the later change.
        assertTrue(pending.isBackIn(listOf(one, two)))
        val undone = gone.undo(pending.before, pending.sets).prepare(listOf(one, two), preselect = true)
        assertEquals(setOf(1L, 2L, 3L), undone.selected)
        assertEquals(3L, undone.keeperOf(one))
        assertEquals(listOf(1L, 2L, 3L), undone.trashable(listOf(one, two)).map { it.id })
    }

    @Test
    fun survivesSavedState() {
        val r = SetReview().prepare(listOf(one, two), preselect = true).keep(two, 5).toggle(one, 1).first
        assertEquals(r, SetReview.restore(r.save()))
    }

    @Test
    fun aHugeReviewIsSavedWithoutItsLibrarySizedPartsSoGoingToTheBackgroundCannotCrash() {
        // 8,000 duplicate sets of two, as on a library of 100,000 items: the keys alone are over 1 MB in saved state.
        val sets = (1..8_000).map { i -> set("d:" + i.toString().padStart(64, '0'), i * 2L, i * 2L + 1) }
        val r = SetReview().prepare(sets, preselect = true).keep(sets[0], sets[0].items[1].id)
        assertTrue(SetReview.savedBytes(r.selected, r.seen) > 1_000_000)
        val saved = r.save()
        val bytes = saved.sumOf { part ->
            when (part) {
                is LongArray -> part.size * 8L
                is Array<*> -> part.sumOf { (it as String).length * 2L + 8 }
                else -> error("unexpected part")
            }
        }
        assertTrue("saved $bytes bytes", bytes < 300_000)
        // The choice made by hand survives, and the restored screen starts from the suggested selection again.
        val back = SetReview.restore(saved).prepare(sets, preselect = true)
        assertEquals(sets[0].items[1].id, back.keeperOf(sets[0]))
        assertEquals(r.selected, back.selected)
    }

    @Test
    fun reviewSetsPutTheSuggestionFirst() {
        val items = (1L..3L).map { testItem(it) }
        assertEquals(listOf(2L, 1L, 3L), ReviewSet.of(SimilarSet(items[1], items)).items.map { it.id })
        assertEquals(1L, ReviewSet.of(DuplicateSet("x", items[0], items.drop(1))).suggested)
    }
}

class CleanupSectionsTest {
    private val now = 1_798_000_000_000L
    private val zone = ZoneId.of("UTC")
    private val day = 86_400_000L
    private fun shot(id: Long, t: Long) = testItem(id, takenMs = t).copy(relativePath = "Pictures/Screenshots/")

    private fun headers(rows: List<Row>) = rows.filterIsInstance<Row.Header>()

    @Test
    fun screenshotsGroupOldestGroupFirst() {
        val s = CleanupSections.screenshots(listOf(shot(1, now - day), shot(2, now - 100 * day), shot(3, now - 400 * day)), now, zone)
        assertEquals(listOf("Older than a year", "This year", "This month"), headers(s.rows).map { it.label })
        assertEquals(listOf(3L, 2L, 1L), s.items.map { it.id })
        // Header ranges index the item list, and tiles follow it in order.
        assertEquals(listOf(0 until 1, 1 until 2, 2 until 3), headers(s.rows).map { it.range })
        assertEquals(s.items, s.rows.filterIsInstance<Row.Tile>().map { it.item })
        assertEquals(s.rows.size, s.rows.map { it.key }.toSet().size)
    }

    @Test
    fun blurryIsWorstFirstUnderTwoCaptions() {
        fun b(id: Long, score: Float, level: BlurScore.Level) = BlurryItem(testItem(id), score, level)
        val s = CleanupSections.blurry(listOf(b(1, 40f, BlurScore.Level.SLIGHTLY), b(2, 3f, BlurScore.Level.VERY), b(3, 90f, BlurScore.Level.SHARP), b(4, 9f, BlurScore.Level.VERY)))
        assertEquals(listOf("Very blurry", "Slightly blurry"), headers(s.rows).map { it.label })
        assertEquals(listOf(2L, 4L, 1L), s.items.map { it.id })
    }

    @Test
    fun emptyGroupsAreLeftOut() {
        assertTrue(CleanupSections.of(listOf("A" to emptyList<MediaItem>())).rows.isEmpty())
    }
}

class LargeFilterTest {
    private val photo = testItem(1, takenMs = 3_000, sizeBytes = 20_000_000)
    private val video = testItem(2, takenMs = 1_000, sizeBytes = 300_000_000, isVideo = true)

    @Test
    fun typeChipsFilterAndSortChipSorts() {
        val items = listOf(photo, video)
        assertEquals(listOf(2L, 1L), LargeFilter().apply(items).map { it.id })
        assertEquals(listOf(2L), LargeFilter(videos = true).apply(items).map { it.id })
        assertEquals(listOf(1L), LargeFilter(photos = true).apply(items).map { it.id })
        assertEquals(listOf(2L, 1L), LargeFilter(videos = true, photos = true).apply(items).map { it.id })
        assertEquals(listOf(2L, 1L), LargeFilter(sort = LargeSort.OLDEST).apply(items).map { it.id })
        assertEquals(listOf(1L), LargeFilter(sort = LargeSort.OLDEST).apply(listOf(photo, testItem(3, sizeBytes = 10))).map { it.id })
    }
}
