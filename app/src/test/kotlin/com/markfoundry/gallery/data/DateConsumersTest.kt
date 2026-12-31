package com.markfoundry.gallery.data

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Memories
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.domain.Search
import com.markfoundry.gallery.domain.SearchIndex
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.components.ScrollLabels
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every screen that orders, groups or finds by date reads [MediaItem.takenMs], which the library index resolves with
 * the dates set in Photos first. This drives the real index, sets one date, and checks each consumer moved the item:
 * timeline sections, sort, the fast scroller's months, Search by year, Memories. The second half fails when code
 * starts making items or resolving dates somewhere the dates set in Photos do not reach.
 */
class DateConsumersTest {
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val en = Locale.ENGLISH
    private val now = LocalDateTime.of(2026, 12, 25, 12, 0).atZone(zone).toInstant().toEpochMilli()
    private val set = LocalDateTime.of(2019, 7, 14, 18, 42).atZone(zone).toInstant().toEpochMilli()

    /** Twelve photos in December 2024, and one of them given 14 July 2019 in Photos. */
    private fun library(): Pair<List<MediaItem>, Long> {
        val ms = FakeMediaStore()
        repeat(12) { i -> ms.insert(takenMs = LocalDateTime.of(2024, 12, 1 + i, 10, 0).atZone(zone).toInstant().toEpochMilli()) }
        val moved = ms.ids()[5]
        val r = ms.row(moved)!!
        val dates = DateOverrides.EMPTY.set(listOf(DateKey(r.id, r.relativePath, r.name, r.sizeBytes) to set)).first
        val index = LibraryIndex(FakeIndexStore(), ms, now = { now }, zone = { zone }, overrides = { dates })
        index.sync(Access.FULL)
        return index.snapshot()!!.items to moved
    }

    @Test
    fun theTimelineSectionsAndSortPutItOnItsNewDay() {
        val (items, moved) = library()
        assertEquals("newest first: the 2019 photo is last", moved, items.last().id)
        val headers = Grouping.rows(items, Granularity.DAY, zone, en, now).filterIsInstance<Row.Header>()
        val section = headers.single { items.lastIndex in it.range }
        assertEquals(LocalDate.of(2019, 7, 14).toEpochDay(), section.day)
        assertEquals(1, section.count)
        val oldestFirst = Sorting.apply(items, SortKey.TAKEN, descending = false)
        assertEquals(moved, oldestFirst.first().id)
    }

    @Test
    fun theFastScrollerAndMonthScrubberSeeItsMonth() {
        val (items, moved) = library()
        val labels = ScrollLabels(en, zone)
        val at = items.indexOfFirst { it.id == moved }
        assertEquals("Jul 2019", labels.bubble(items[at], SortKey.TAKEN))
        assertEquals("2019", labels.bubble(items[at], SortKey.TAKEN, Granularity.YEAR))
        val starts = labels.monthStarts(items, SortKey.TAKEN)
        assertEquals(listOf(0, at), List(starts.size) { starts[it] })
        assertEquals(at, labels.periodStart(items, SortKey.TAKEN, at, Granularity.DAY))
    }

    @Test
    fun searchByDateFindsItInItsNewYearOnly() {
        val (items, moved) = library()
        val index = SearchIndex.build(items, zone)
        assertEquals(listOf(moved), Search.run(index, listOf(Term.Year(2019)), nowMs = now, zone = zone, locale = en).map { it.id })
        assertTrue(Search.run(index, listOf(Term.Year(2024)), nowMs = now, zone = zone, locale = en).none { it.id == moved })
    }

    @Test
    fun memoriesShowItOnItsNewAnniversary() {
        val (items, moved) = library()
        val anniversary = LocalDateTime.of(2026, 7, 14, 9, 0).atZone(zone).toInstant().toEpochMilli()
        val book = Memories.build(items, anniversary, zone, en)
        val otd = book.onThisDay.single()
        assertEquals("otd-2019-07-14", otd.id)
        assertEquals(listOf(moved), otd.items.map { it.id })
    }

    // ---------- nothing may bypass the resolver ----------

    private val main = File("src/main/kotlin/com/markfoundry/gallery")

    private fun sources(): Map<String, String> = main.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .associate { it.relativeTo(main).invariantSeparatorsPath to it.readText() }

    @Test
    fun onlyTheTwoMediaStoreReadersResolveDatesAndBothPassTheDateSetInPhotos() {
        assertTrue("run from the app module: ${main.absolutePath}", main.isDirectory)
        val callers = sources().filter { (_, text) -> "DateResolver.resolve(" in text }
        // IndexRow: the library index. MediaSource: the Trash and the People scan's reads.
        assertEquals(setOf("data/IndexRow.kt", "data/MediaSource.kt"), callers.keys)
        for ((file, text) in callers) {
            for (call in Regex("""DateResolver\.resolve\(([^\n]*)""").findAll(text)) {
                assertTrue("$file resolves a date without the date set in ${AppInfo.NAME}: ${call.value}", "setMs" in call.groupValues[1])
            }
        }
    }

    @Test
    fun itemsAreOnlyMadeWhereTheirDateIsResolved() {
        val makers = sources().filter { (_, text) -> Regex("""(^|[^A-Za-z.])MediaItem\(""").containsMatchIn(text) }.keys - "data/MediaItem.kt"
        val allowed = setOf(
            "data/IndexRow.kt", // the library index, through DateResolver
            "data/MediaSource.kt", // the Trash and the People scan, through DateResolver
            "ui/vault/VaultLogic.kt", // Vault tiles: the date the item had in the library when it was moved in
            "vault/android/MediaStoreImport.kt", // an import candidate's own MediaStore date, not a library item
            "actions/OriginalBackups.kt", // a stand-in that finds an original's row again after a restart: no date, never shown
            "ui/open/OpenWithScreen.kt", // formats: a file another app handed over, not a library item; it has no date
            "convert/ConvertPlan.kt", // heicconv: a JPG of the converter's journal for the system Trash and Restore dialogs: no date, never shown
            "freeup/FreeUpMover.kt", // Free up space: a record of its store for the system Trash and Restore dialogs: no date, never shown
            "ui/cloudlib/CloudLibraryController.kt", // Cloud library: grid tiles for the bucket's rows, dated by the day each item was taken (as backed up); not read from MediaStore
            "cloudgrid/MovedTiles.kt", // Photos: a tile for a photo moved to the bucket, dated by the day it was taken as the move recorded it; the file is not on the phone to read
        )
        assertEquals("a new place makes items: route its date through DateResolver with the dates set in ${AppInfo.NAME}", allowed, makers)
        val copies = sources().filter { (_, text) -> Regex("""\.copy\([^)]*\b(takenMs|dateSource)\s*=""").containsMatchIn(text) }.keys
        assertEquals("an item's date is only ever the resolved one", emptySet<String>(), copies)
    }
}
