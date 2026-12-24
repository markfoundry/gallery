package com.markfoundry.gallery.domain

import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.OrganizeFixtures.ms
import com.markfoundry.gallery.domain.OrganizeFixtures.now
import com.markfoundry.gallery.domain.OrganizeFixtures.zone
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val library = listOf(
        item(1, ms(2026, 12, 24, 9), name = "beach.jpg"),
        item(2, ms(2026, 12, 23), name = "IMG_2.jpg", bucket = "WhatsApp Images", path = "Pictures/WhatsApp Images/"),
        item(3, ms(2026, 11, 15), name = "VID_3.mp4", video = true),
        item(4, ms(2025, 12, 25), name = "Screenshot_4.png", bucket = "Screenshots", path = "Pictures/Screenshots/"),
        item(5, ms(2024, 6, 1), name = "IMG_5.jpg", favorite = true),
        item(6, ms(2025, 12, 1), name = "IMG_6.jpg", size = 6_000_000),
        item(7, 0, name = "beach-old.jpg"),
        item(8, ms(2026, 12, 20), name = "IMG_8.jpg"),
    )
    private val index = SearchIndex.build(library, zone)

    private fun ids(text: String, locale: Locale = Locale.UK, order: SearchOrder = SearchOrder.NEWEST) =
        Search.run(index, QueryParser.parse(text, locale), order, now, zone, locale).map { it.id }

    private fun ids(terms: List<Term>, locale: Locale = Locale.UK) = Search.run(index, terms, SearchOrder.NEWEST, now, zone, locale).map { it.id }

    @Test
    fun wordsMatchFileNameOrFolderNewestFirst() {
        assertEquals(listOf(1L, 7L), ids("beach"))
        assertEquals(listOf(2L), ids("whatsapp"))
        assertEquals(listOf(4L), ids("SCREENSHOT_4"))
    }

    @Test
    fun allTermsMustMatch() {
        assertEquals(listOf(2L), ids("img whatsapp"))
        assertEquals(emptyList<Long>(), ids("beach whatsapp"))
        assertEquals(listOf(4L), ids("screenshot 2025"))
    }

    @Test
    fun noTermsMeansNoResults() {
        assertEquals(emptyList<Long>(), ids(""))
    }

    @Test
    fun yearsMonthsAndDays() {
        assertEquals(listOf(4L, 6L), ids("2025"))
        assertEquals(listOf(1L, 2L, 8L, 4L, 6L), ids("dec"))
        assertEquals(listOf(4L, 6L), ids("december 2025"))
        assertEquals(listOf(4L), ids("25 dec"))
        // Two years are alternatives, not a contradiction.
        assertEquals(listOf(4L, 6L, 5L), ids("2024 2025"))
    }

    @Test
    fun relativeDates() {
        assertEquals(listOf(1L), ids("today"))
        assertEquals(listOf(2L), ids("yesterday"))
        assertEquals(listOf(3L), ids("last month"))
        assertEquals(listOf(1L, 2L, 8L), ids("this month"))
        assertEquals(listOf(4L, 6L), ids("last year"))
    }

    @Test
    fun weekFollowsTheLocalesFirstDay() {
        // Thursday 24 Dec 2026: the UK week starts Monday 21, the US week on Sunday 20.
        assertEquals(listOf(1L, 2L), ids("this week", Locale.UK))
        assertEquals(listOf(1L, 2L, 8L), ids("this week", Locale.US))
        assertEquals(listOf(8L), ids("last week", Locale.UK))
    }

    @Test
    fun unknownDatesMatchWordsButNeverDates() {
        assertTrue(7L in ids("beach"))
        assertTrue(7L !in ids("2025") + ids("dec") + ids("today") + ids("this year"))
    }

    @Test
    fun kindKeywords() {
        assertEquals(listOf(3L), ids("video"))
        assertEquals(listOf(4L), ids("screenshots"))
        assertEquals(listOf(5L), ids("favorites"))
        assertEquals(listOf(6L), ids("large"))
        assertEquals(7, ids("photos").size)
        // Photos and videos together means both.
        assertEquals(library.size, ids("photos videos").size)
    }

    @Test
    fun largeMeansStrictlyOverFiveMegabytes() {
        val idx = SearchIndex.build(listOf(item(1, size = 5_000_000), item(2, size = 5_000_001)), zone)
        assertEquals(listOf(2L), Search.run(idx, listOf(Term.Kind(MediaKind.LARGE)), nowMs = now, zone = zone).map { it.id })
    }

    @Test
    fun folderFilterUsesTheAlbumKey() {
        val terms = listOf(Term.Folder("Pictures/Screenshots/", "Screenshots"))
        assertEquals(listOf(4L), ids(terms))
        assertEquals(emptyList<Long>(), ids(terms + Term.Kind(MediaKind.VIDEO)))
    }

    @Test
    fun bestMatchRanksNameHitsAboveFolderHits() {
        val items = listOf(
            item(1, ms(2026, 12, 1), name = "IMG_1.jpg", bucket = "Beach", path = "Pictures/Beach/"),
            item(2, ms(2026, 11, 1), name = "seabeach.jpg"),
            item(3, ms(2026, 10, 1), name = "my-beach.jpg"),
            item(4, ms(2026, 9, 1), name = "beach_party.jpg"),
            item(5, ms(2026, 8, 1), name = "beach.jpg"),
            item(6, ms(2026, 7, 1), name = "beach.png"),
        )
        val idx = SearchIndex.build(items, zone)
        val terms = QueryParser.parse("beach", Locale.UK)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), Search.run(idx, terms, SearchOrder.NEWEST, now, zone).map { it.id })
        // Exact names (newest first among them), then the name start, a word start, anywhere, then the folder.
        assertEquals(listOf(5L, 6L, 4L, 3L, 2L, 1L), Search.run(idx, terms, SearchOrder.BEST, now, zone).map { it.id })
    }

    @Test
    fun suggestionsListYearsAndRecentMonthsThatExist() {
        assertEquals(listOf(2026 to 4, 2025 to 2, 2024 to 1), index.years())
        assertEquals(listOf(Triple(2026, 12, 3), Triple(2026, 11, 1)), index.months(limit = 2))
    }

    @Test
    fun fastOnFiftyThousandItems() {
        val folders = listOf("Camera", "WhatsApp Images", "Screenshots", "Download", "Instagram", "Telegram", "Pictures")
        val big = (1..50_000).map { i ->
            val folder = folders[i % folders.size]
            item(
                id = i.toLong(),
                // One every ~45 minutes going back about four years.
                takenMs = if (i % 50 == 0) 0 else now - i * 2_700_000L,
                name = if (i % 3 == 0) "VID_2025${i % 12 + 1}_$i.mp4" else "IMG_${2020 + i % 6}_$i.jpg",
                bucket = folder,
                path = "DCIM/$folder/",
                video = i % 3 == 0,
                favorite = i % 97 == 0,
                size = (i % 9) * 1_000_000L,
            )
        }
        val t0 = System.nanoTime()
        val idx = SearchIndex.build(big, zone)
        val buildMs = (System.nanoTime() - t0) / 1_000_000
        val queries = listOf(
            "img", "camera", "whatsapp 2025", "dec", "december 2024", "last month", "yesterday", "video large",
            "screenshot", "favorites 2023", "img_2021 telegram", "nothing-matches-this", "this week", "photos dec 2025",
        )
        // Warm the JIT first so the bound measures the search, not class loading.
        queries.forEach { Search.run(idx, QueryParser.parse(it, Locale.UK), SearchOrder.BEST, now, zone, Locale.UK) }
        var worstMs = 0L
        for (q in queries) {
            val terms = QueryParser.parse(q, Locale.UK)
            for (order in SearchOrder.entries) {
                val s = System.nanoTime()
                Search.run(idx, terms, order, now, zone, Locale.UK)
                worstMs = maxOf(worstMs, (System.nanoTime() - s) / 1_000_000)
            }
        }
        assertTrue("index build took $buildMs ms", buildMs < 3_000)
        assertTrue("slowest query took $worstMs ms", worstMs < 250)
        assertTrue(Search.run(idx, QueryParser.parse("img", Locale.UK), nowMs = now, zone = zone).size > 30_000)
    }
}
