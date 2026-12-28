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
        assertEquals("the UK spelling finds them too", listOf(5L), ids("favourites"))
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
    fun ordersOfDesign522() {
        // "Best match" is gone: the design's orders are newest, oldest and largest first.
        val terms = QueryParser.parse("img", Locale.UK)
        assertEquals(listOf(2L, 8L, 6L, 5L), Search.run(index, terms, SearchOrder.NEWEST, now, zone).map { it.id })
        assertEquals(listOf(5L, 6L, 8L, 2L), Search.run(index, terms, SearchOrder.OLDEST, now, zone).map { it.id })
        assertEquals(listOf(6L, 2L, 8L, 5L), Search.run(index, terms, SearchOrder.LARGEST, now, zone).map { it.id })
        // Undated items stay at the end when oldest comes first.
        assertEquals(listOf(1L, 7L), Search.run(index, QueryParser.parse("beach", Locale.UK), SearchOrder.OLDEST, now, zone).map { it.id })
    }

    @Test
    fun chosenDatesAndSizes() {
        assertEquals(listOf(4L, 6L), ids(listOf(Term.Date(DateFilter.InMonth(2025, 12)))))
        assertEquals(listOf(4L), ids(listOf(Term.Date(DateFilter.OnDay(java.time.LocalDate.of(2025, 12, 25))))))
        // On this day: 24 Dec in earlier years only (none here), then a library that has one.
        assertEquals(emptyList<Long>(), ids(listOf(Term.Date(DateFilter.OnThisDay))))
        assertEquals(listOf(6L), ids(listOf(Term.MinSize(5_000_000))))
        assertEquals(listOf(4L, 6L), ids(listOf(Term.Date(DateFilter.Between(java.time.LocalDate.of(2025, 12, 1), java.time.LocalDate.of(2025, 12, 31))))))
        assertEquals(2, Search.count(index, listOf(Term.Date(DateFilter.Year(2025))), now, zone, Locale.UK))
        assertEquals(0, Search.count(index, emptyList(), now, zone, Locale.UK))
    }

    @Test
    fun onThisDayFindsTodaysDateInEarlierYears() {
        val idx = SearchIndex.build(listOf(item(1, ms(2025, 12, 24)), item(2, ms(2024, 12, 24, 23)), item(3, ms(2026, 12, 24)), item(4, ms(2025, 12, 23))), zone)
        assertEquals(listOf(1L, 2L), Search.run(idx, listOf(Term.Date(DateFilter.OnThisDay)), nowMs = now, zone = zone).map { it.id })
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
        queries.forEach { Search.run(idx, QueryParser.parse(it, Locale.UK), SearchOrder.LARGEST, now, zone, Locale.UK) }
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
