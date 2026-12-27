package com.markfoundry.gallery.domain

import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MemoryFixtures.coorg
import com.markfoundry.gallery.domain.MemoryFixtures.item
import com.markfoundry.gallery.domain.MemoryFixtures.library
import com.markfoundry.gallery.domain.MemoryFixtures.ms
import com.markfoundry.gallery.domain.MemoryFixtures.now
import com.markfoundry.gallery.domain.MemoryFixtures.zone
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoriesTest {
    private val en = Locale.ENGLISH

    private fun build(items: List<MediaItem>, at: Long = now, trips: List<Trip> = emptyList(), prefs: MemoryPrefs = MemoryPrefs()) =
        Memories.build(items, at, zone, en, trips, prefs)

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    /** A trip in Coorg, 19 to 21 Dec 2026, with [n] photos. */
    private fun coorgTrip(n: Int = 13, idBase: Long = 900, name: String? = "Coorg"): Trip {
        val items = (0 until n).map { item(idBase + it, ms(2026, 12, 19 + it % 3, 10, it)) }.sortedWith(Memories.chronological)
        return Trip(day(2026, 12, 19), day(2026, 12, 21), items, coorg, 210, name)
    }

    @Test
    fun onThisDayListsEarlierYearsWithPhotosOnThisDateAndNoOthers() {
        val lib = library(
            item(1, ms(2025, 12, 24, 9)),
            item(2, ms(2025, 12, 24, 20)),
            item(3, ms(2023, 12, 24)),
            item(4, ms(2025, 12, 23)), // the day before
            item(5, ms(2026, 12, 24)), // today: not an anniversary
            item(6, ms(2024, 12, 24), source = DateSource.ADDED), // copied that day, not taken
            item(7, ms(2022, 12, 24), bucket = "Screenshots"),
            item(8, ms(2021, 12, 25)),
        )
        val otd = build(lib).onThisDay
        assertEquals(listOf("otd-2025-12-24", "otd-2023-12-24"), otd.map { it.id })
        assertEquals(listOf("1 year ago", "3 years ago"), otd.map { it.title })
        assertEquals(listOf("24 Dec 2025, 2 items", "24 Dec 2023, 1 item"), otd.map { it.subtitle })
        assertEquals("24 Dec 2025", otd[0].shortSubtitle)
        assertEquals(listOf(1L, 2L), otd[0].items.map { it.id })
        assertEquals("On this day, 1 year ago, 24 December 2025, 2 items", otd[0].spoken)
    }

    @Test
    fun leapDayPhotosJoinTheTwentyEighthInCommonYearsAndKeepTheirOwnDayInLeapYears() {
        val lib = library(
            item(1, ms(2024, 2, 28)),
            item(2, ms(2024, 2, 29)),
            item(3, ms(2025, 2, 28)),
            item(4, ms(2020, 2, 29)),
        )
        val common = build(lib, at = ms(2027, 2, 28)).onThisDay
        assertEquals(listOf("otd-2025-02-28", "otd-2024-02-28", "otd-2020-02-29"), common.map { it.id })
        assertEquals("28 to 29 Feb 2024, 2 items", common[1].subtitle)
        assertEquals("7 years ago", common[2].title)

        val leap = build(lib, at = ms(2028, 2, 29)).onThisDay
        assertEquals(listOf("otd-2024-02-29", "otd-2020-02-29"), leap.map { it.id })
        val leapEve = build(lib, at = ms(2028, 2, 28)).onThisDay
        assertEquals(listOf("otd-2025-02-28", "otd-2024-02-28"), leapEve.map { it.id })
        assertEquals("only the 28th on the eve of a leap day", 1, leapEve[1].items.size)
    }

    @Test
    fun recentDaysAreTheSevenNewestDaysOfTheLastThirty() {
        val lib = library(
            item(1, ms(2026, 12, 24, 9)), item(2, ms(2026, 12, 24, 10)),
            item(3, ms(2026, 12, 23), source = DateSource.ADDED), // a saved image still belongs to its day
            item(4, ms(2026, 12, 22)),
            item(5, ms(2026, 12, 21)), item(6, ms(2026, 12, 21, 13)), item(7, ms(2026, 12, 21, 14)),
            item(8, ms(2026, 12, 15)), item(9, ms(2026, 12, 10)), item(10, ms(2026, 12, 5)), item(11, ms(2026, 12, 1)),
            item(12, ms(2026, 11, 20)), // older than 30 days
            item(13, ms(2026, 12, 20), bucket = "Screenshots"),
        )
        val recent = build(lib).recentDays
        assertEquals(listOf("Today", "Yesterday", "Tuesday", "Monday", "15 Dec", "10 Dec", "5 Dec"), recent.map { it.title })
        assertEquals(listOf("2 items", "1 item"), recent.take(2).map { it.subtitle })
        assertEquals("day-2026-12-24", recent[0].id)
        assertEquals("24 Dec 2026, 2 items", recent[0].detailLine)
        assertEquals("Today, 24 December 2026, 2 items", recent[0].spoken)
        assertEquals("Memory: Today, 24 December, 2 items", recent[0].stripSpoken)
        // core-23 and core-27: a weekday title keeps the date after it; an older day's title is the date, said once.
        assertEquals("Memory: Tuesday, 22 December, 1 item", recent[2].stripSpoken)
        assertEquals("Tuesday, 22 December 2026, 1 item", recent[2].spoken)
        assertEquals("Memory: 15 December, 1 item", recent[4].stripSpoken)
        assertEquals("15 December 2026, 1 item", recent[4].spoken)
        assertEquals("story order", listOf(1L, 2L), recent[0].items.map { it.id })
    }

    @Test
    fun dayBoundariesFollowTheTimeZone() {
        val lateYesterday = item(1, ms(2026, 12, 23, 23, 30))
        val earlyToday = item(2, ms(2026, 12, 24, 1, 0)) // 19:30 UTC on the 23rd
        val lib = library(lateYesterday, earlyToday)
        assertEquals(listOf(listOf(2L), listOf(1L)), build(lib).recentDays.map { d -> d.items.map { it.id } })
        val utc = Memories.build(lib, now, ZoneId.of("UTC"), en)
        assertEquals(listOf(listOf(1L, 2L)), utc.recentDays.map { d -> d.items.map { it.id } })

        val london = ZoneId.of("Europe/London")
        val summerMidnight = LocalDateTime.of(2026, 7, 1, 0, 30).atZone(london).toInstant().toEpochMilli()
        assertEquals(LocalDate.of(2026, 7, 1).toEpochDay(), DayClock(london).day(summerMidnight))
    }

    @Test
    fun tripsCarryTheirNameDatesCountAndDistance() {
        val trip = coorgTrip()
        val m = build(library(*trip.items.toTypedArray()), trips = listOf(trip)).trips.single()
        assertEquals("trip-2026-12-19", m.id)
        assertEquals(MemoryKind.TRIP, m.kind)
        assertEquals("Coorg", m.title)
        assertEquals("19 to 21 Dec 2026, 13 items", m.subtitle)
        assertEquals("19 to 21 Dec", m.shortSubtitle)
        assertEquals("Trip, Coorg, 19 to 21 December 2026, 13 items", m.spoken)
        assertEquals("Memory: Coorg, 19 to 21 December, 13 items", m.stripSpoken)
        assertEquals("About 210 km from home", m.note)
        assertEquals("Weekend away", build(emptyList(), trips = listOf(coorgTrip(name = null))).trips.single().title)
    }

    @Test
    fun theStripIsTodayThenTheRecentTripThenOnThisDayThenRecentDaysCappedAtEight() {
        val days = (0 until 10).map { item(100L + it, ms(2026, 12, 24 - it)) } // today and the nine days before
        val lib = library(*(days + item(1, ms(2025, 12, 24)) + item(2, ms(2024, 12, 24))).toTypedArray())
        val book = build(lib, trips = listOf(coorgTrip()))
        assertEquals(
            listOf("day-2026-12-24", "trip-2026-12-19", "otd-2025-12-24", "day-2026-12-23", "day-2026-12-22", "day-2026-12-21", "day-2026-12-20", "day-2026-12-19"),
            book.strip.map { it.id },
        )
        // A trip that ended more than 30 days ago stays on the Memories screen only.
        val old = Trip(day(2026, 10, 1), day(2026, 10, 3), listOf(item(5, ms(2026, 10, 2))), coorg, 210, "Coorg")
        val later = build(lib, trips = listOf(old))
        assertTrue(later.strip.none { it.kind == MemoryKind.TRIP })
        assertEquals(1, later.trips.size)
    }

    @Test
    fun withoutTodayTheStripStartsWithWhatThereIs() {
        val lib = library(item(1, ms(2026, 12, 20)), item(2, ms(2025, 12, 24)))
        assertEquals(listOf("otd-2025-12-24", "day-2026-12-20"), build(lib).strip.map { it.id })
        assertTrue(build(emptyList()).isEmpty)
        assertEquals(emptyList<Memory>(), build(emptyList()).strip)
    }

    @Test
    fun hiddenMemoriesLeaveTheStripAndTheListsAndCanBeFoundToRestore() {
        val lib = library(item(1, ms(2026, 12, 24)), item(2, ms(2026, 12, 23)), item(3, ms(2025, 12, 24)))
        val prefs = MemoryPrefs().hide("day-2026-12-24").hide("otd-2025-12-24")
        val book = build(lib, prefs = prefs)
        assertEquals(listOf("day-2026-12-23"), book.recentDays.map { it.id })
        assertEquals(emptyList<Memory>(), book.onThisDay)
        assertEquals(listOf("day-2026-12-23"), book.strip.map { it.id })
        assertEquals(setOf("day-2026-12-24", "otd-2025-12-24"), book.hidden.map { it.id }.toSet())
        assertNotNull(book.find("day-2026-12-24"))
        val restored = build(lib, prefs = prefs.unhide("day-2026-12-24"))
        assertEquals("day-2026-12-24", restored.strip.first().id)
    }

    @Test
    fun theChosenCoverWinsWhileItIsStillInTheMemory() {
        val fav = item(1, ms(2026, 12, 24, 9), favorite = true)
        val plain = item(2, ms(2026, 12, 24, 10))
        val lib = library(fav, plain)
        assertEquals(1L, build(lib).recentDays.single().cover.id)
        val chosen = MemoryPrefs().withCover("day-2026-12-24", 2)
        assertEquals(2L, build(lib, prefs = chosen).recentDays.single().cover.id)
        assertEquals(1L, build(library(fav), prefs = MemoryPrefs().withCover("day-2026-12-24", 99)).recentDays.single().cover.id)
    }

    @Test
    fun idsAreStableAndSafeInARoute() {
        val trip = coorgTrip()
        val lib = library(item(1, ms(2026, 12, 24)), item(2, ms(2019, 12, 24)), *trip.items.toTypedArray())
        val a = build(lib, trips = listOf(trip))
        val b = build(lib.reversed(), trips = listOf(trip))
        val ids = (a.onThisDay + a.recentDays + a.trips).map { it.id }
        assertEquals(ids, (b.onThisDay + b.recentDays + b.trips).map { it.id })
        assertTrue(ids.all { Regex("^[a-z0-9-]+$").matches(it) })
    }

    @Test
    fun theSameLibraryInAnyOrderGivesTheSameBook() {
        val lib = (1L..200L).map { item(it, ms(2026, 12, 24 - (it % 9).toInt(), (it % 20).toInt()), favorite = it % 17 == 0L) } +
            (201L..260L).map { item(it, ms(2020 + (it % 6).toInt(), 12, 24, 10, (it % 60).toInt())) }
        val sorted = build(library(*lib.toTypedArray()))
        repeat(3) { seed -> assertEquals(sorted, build(lib.shuffled(kotlin.random.Random(seed)))) }
    }

    @Test
    fun aMemoryCanBeRebuiltFromItsIdWhenItIsNoLongerInTheBook() {
        val lib = library(item(1, ms(2026, 10, 3)), item(2, ms(2026, 10, 3, 15)), item(3, ms(2023, 12, 24)))
        val book = build(lib)
        assertNull(book.find("day-2026-10-03"))
        val day = Memories.resolve("day-2026-10-03", lib, now, zone, en)!!
        assertEquals("3 Oct", day.title)
        assertEquals(listOf(1L, 2L), day.items.map { it.id })
        assertEquals("3 years ago", Memories.resolve("otd-2023-12-24", lib, now, zone, en)!!.title)
        assertEquals("Coorg", Memories.resolve("trip-2026-12-19", lib, now, zone, en, listOf(coorgTrip()))!!.title)
        assertNull(Memories.resolve("day-2026-10-04", lib, now, zone, en))
        assertNull(Memories.resolve("day-2026-13-01", lib, now, zone, en))
        assertNull(Memories.resolve("nope", lib, now, zone, en))
        assertNull(Memories.resolve("trip-2026-12-19", lib, now, zone, en))
    }

    @Test
    fun prefsRoundTripAndSurviveDamage() {
        val prefs = MemoryPrefs().hide("a").hide("b").withCover("a", 42).withCover("c", 7)
        assertEquals(prefs, MemoryPrefs.fromJson(prefs.toJson()))
        assertEquals(listOf("a", "b"), prefs.hidden.toList())
        assertEquals("hiding again moves it last", listOf("b", "a"), prefs.hide("a").hidden.toList())
        assertEquals(MemoryPrefs(), MemoryPrefs.fromJson(null))
        assertEquals(MemoryPrefs(), MemoryPrefs.fromJson("{not json"))
        assertEquals(MemoryPrefs(hidden = setOf("x")), MemoryPrefs.fromJson("""{"hidden":["x",""],"covers":{"y":-1}}"""))
        var many = MemoryPrefs()
        repeat(MemoryPrefs.MAX_HIDDEN + 5) { many = many.hide("m$it") }
        assertEquals(MemoryPrefs.MAX_HIDDEN, many.hidden.size)
        assertEquals("the oldest go first", "m5", many.hidden.first())
    }

    @Test
    fun dateRangesReadTheWayTheDesignWritesThem() {
        val t = MemoryText(en, LocalDate.of(2026, 12, 24))
        assertEquals("19 to 21 Dec 2026", t.range(LocalDate.of(2026, 12, 19), LocalDate.of(2026, 12, 21)))
        assertEquals("30 Nov to 2 Dec 2026", t.range(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2)))
        assertEquals("30 Dec 2025 to 2 Jan 2026", t.range(LocalDate.of(2025, 12, 30), LocalDate.of(2026, 1, 2)))
        assertEquals("19 to 21 Dec", t.range(LocalDate.of(2026, 12, 19), LocalDate.of(2026, 12, 21), yearIfOther = true))
        assertEquals("19 to 21 Dec 2025", t.range(LocalDate.of(2025, 12, 19), LocalDate.of(2025, 12, 21), yearIfOther = true))
        assertEquals("24 Dec 2026", t.range(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 24)))
        assertEquals("19 to 21 December 2026", t.longRange(LocalDate.of(2026, 12, 19), LocalDate.of(2026, 12, 21)))
        assertEquals("3 Oct 2025", t.recentTitle(LocalDate.of(2025, 10, 3)))
    }

    @Test
    fun seasonsFollowTheMonthsAndTheHemisphere() {
        assertEquals(Season.WINTER to 2025, Memories.seasonOf(LocalDate.of(2026, 1, 15)))
        assertEquals(Season.WINTER to 2026, Memories.seasonOf(LocalDate.of(2026, 12, 1)))
        assertEquals(Season.SUMMER to 2026, Memories.seasonOf(LocalDate.of(2026, 7, 1)))
        assertEquals(Season.SUMMER to 2025, Memories.seasonOf(LocalDate.of(2026, 1, 15), southern = true))
        assertEquals(Season.SPRING to 2026, Memories.seasonOf(LocalDate.of(2026, 9, 30), southern = true))
    }

    @Test
    fun seasonHighlightsComeFromFinishedSeasonsWithEnoughPhotos() {
        // 40 photos every season of 2026 so far; autumn 2026 is finished, winter 2026 (now) is not.
        val lib = ArrayList<MediaItem>()
        var id = 1L
        for (month in 1..12) for (d in listOf(3, 10, 17, 24)) repeat(3) { lib += item(id++, ms(2026, month, d, 9 + it)) }
        val seasons = Memories.seasons(library(*lib.toTypedArray()), now, zone, en)
        // Winter 2025 is January and February 2026: 24 photos, enough.
        assertEquals(listOf("season-2026-autumn", "season-2026-summer", "season-2026-spring", "season-2025-winter"), seasons.map { it.id })
        assertEquals("Autumn 2026", seasons[0].title)
        assertEquals(Memories.SEASON_PICKS, seasons[0].items.size)
        assertTrue(seasons[0].items.all { LocalDate.ofEpochDay(DayClock(zone).day(it.takenMs)).monthValue in 9..11 })
        val hidden = Memories.seasons(library(*lib.toTypedArray()), now, zone, en, prefs = MemoryPrefs().hide("season-2025-winter"))
        assertTrue(hidden.none { it.id == "season-2025-winter" })
        // Not enough photos: no highlights.
        assertEquals(emptyList<Memory>(), Memories.seasons(library(*lib.take(Memories.SEASON_MIN_PHOTOS - 1).toTypedArray()), now, zone, en))
    }

    @Test
    fun fiftyThousandItemsBuildFast() {
        val lib = com.markfoundry.gallery.syntheticLibrary(50_000)
        val nowMs = lib.first().takenMs + 3_600_000L
        var book = MemoryBook.EMPTY
        val best = bestTimeMs { book = Memories.build(lib, nowMs, zone, en) }
        assertTrue("took $best ms", best < 300)
        assertTrue(book.onThisDay.size >= 10)
        assertEquals(Memories.RECENT_DAYS, book.recentDays.size)
        val seasons = bestTimeMs { Memories.seasons(lib, nowMs, zone, en) }
        assertTrue("seasons took $seasons ms", seasons < 1_500)
    }
}
