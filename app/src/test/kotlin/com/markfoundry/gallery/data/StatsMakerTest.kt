package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraDetail
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.domain.StatsCompute
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StatsMakerTest {
    private val ist: ZoneId = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 12, 24, 12, 0).atZone(ist).toInstant().toEpochMilli()
    private lateinit var dir: File
    private lateinit var file: File
    private var clock = 0L

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("stats-maker").toFile()
        file = File(dir, StatsCacheFile.FILE_NAME)
        clock = 1_000_000L
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun maker() = StatsMaker(StatsCacheFile(file)) { clock }

    private fun item(id: Long) = testItem(id, takenMs = now - id * 3_600_000L)

    private val library = (1L..30L).map { item(it) }

    private var detailLoads = 0
    private val details: () -> Map<Long, CameraDetail> = {
        detailLoads++
        emptyMap()
    }

    @Test
    fun nothingIsSavedBeforeTheFirstResult() {
        assertNull(maker().saved())
    }

    @Test
    fun peekAnswersFromMemoryOnlyAndNeverReadsTheFile() {
        maker().make(library, ist, now, 0, details)
        val fresh = maker()
        assertNull("a new maker has not read the file yet", fresh.peek())
        fresh.saved()
        assertNotNull(fresh.peek())
    }

    @Test
    fun aMadeResultIsTheStatsOfTheLibraryAndIsSaved() {
        val m = maker()
        val made = m.make(library, ist, now, detailKey = 0, details = details)
        assertEquals(StatsCompute.of(library, ist, now), made)
        val saved = maker().saved()
        assertNotNull(saved)
        assertEquals(made, saved!!.stats)
        assertTrue(saved.matches(StatsKey.of(library, ist, 0, StatsCompute.epochDayOf(now, ist))))
    }

    @Test
    fun theSameLibraryIsNotMadeAgain() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details)
        val again = m.make(library.reversed(), ist, now + 60_000, 0, details)
        assertSame(first, again)
        assertEquals("camera details were read for the first result only", 1, detailLoads)
    }

    @Test
    fun aSavedResultFromAnEarlierRunIsUsedWhenTheLibraryIsTheSame() {
        maker().make(library, ist, now, 0, details)
        detailLoads = 0
        val restarted = maker()
        val saved = restarted.saved()!!
        val made = restarted.make(library, ist, now + 1_000, 0, details)
        assertSame("the saved result stands, nothing is made", saved.stats, made)
        assertEquals("camera details are not even read", 0, detailLoads)
    }

    @Test
    fun aChangedLibraryIsMadeAgain() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details)
        val next = m.make(library + item(99), ist, now, 0, details)
        assertNotSame(first, next)
        assertEquals(31, next.totals.count)
    }

    @Test
    fun moreCameraDetailsReadIsAChangedLibrary() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details)
        detailLoads = 0
        val rows = mapOf(1L to CameraDetail("Google", "Pixel 9", null, library[0].modifiedSec, library[0].sizeBytes))
        val next = m.make(library, ist, now, 1, { rows })
        assertNotSame(first, next)
        assertEquals(1, next.cameras.read)
    }

    @Test
    fun theNextDayIsMadeAgainBecauseWhatLiesAfterTodayMoves() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details)
        val tomorrow = m.make(library, ist, now + 86_400_000L, 0, details)
        assertNotSame(first, tomorrow)
    }

    @Test
    fun anotherTimeZoneIsMadeAgain() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details)
        val la = m.make(library, ZoneId.of("America/Los_Angeles"), now, 0, details)
        assertNotSame(first, la)
    }

    @Test
    fun whileCameraDetailsAreBeingReadAFullCountIsSavedAtMostEveryFiveSeconds() {
        // A library that changes while the pass runs is counted in full each time; the saves are spaced out.
        val m = maker()
        m.make(library, ist, now, 0, details, final = false)
        assertEquals("the first result is saved at once", 0L, savedDetailCount())
        clock += 1_000
        m.make(library + item(90), ist, now, 25, { emptyMap() }, final = false)
        assertEquals("a second later it is not", 0L, savedDetailCount())
        clock += 5_000
        m.make(library + item(90) + item(91), ist, now, 50, { emptyMap() }, final = false)
        assertEquals("five seconds on it is", 50L, savedDetailCount())
    }

    @Test
    fun theLastResultIsSavedWhenTheWorkEnds() {
        val m = maker()
        m.make(library, ist, now, 0, details, final = false)
        clock += 100
        m.make(library, ist, now, 25, { emptyMap() }, final = false)
        assertEquals(0L, savedDetailCount())
        clock += 100
        m.make(library, ist, now, 25, { emptyMap() }, final = true)
        assertEquals("the same numbers, now final: saved", 25L, savedDetailCount())
    }

    @Test
    fun aSavedStreakIsReadAgainstTheDayItIsShownOn() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details)
        val tomorrow = now + 86_400_000L
        assertEquals(first.currentStreak, first.currentStreakAt(StatsCompute.epochDayOf(now, ist)))
        assertTrue(first.currentStreak > 0)
        assertEquals(first.currentStreak, first.currentStreakAt(StatsCompute.epochDayOf(tomorrow, ist)))
        assertEquals(0, first.currentStreakAt(StatsCompute.epochDayOf(tomorrow + 86_400_000L, ist)))
    }


    private fun detail(index: Int, modifiedSec: Long = library[index].modifiedSec) =
        CameraDetail("Google", "Pixel 9", null, modifiedSec, library[index].sizeBytes)

    @Test
    fun whileCameraDetailsAreReadOnlyTheCamerasPartIsMadeAgainAndNothingIsSaved() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details, final = false)
        val saved = file.readText()
        clock += 60_000
        val rows = mapOf(library[0].id to detail(0), library[1].id to detail(1))
        val next = m.make(library, ist, now, CameraFingerprint.of(rows), { rows }, final = false)
        assertEquals(2, next.cameras.read)
        assertSame("the other numbers are the very ones already counted", first.folders, next.folders)
        assertSame(first.days, next.days)
        assertEquals("nothing is written for a part of the numbers", saved, file.readText())
    }

    @Test
    fun theResultWhenTheWorkEndsIsExactlyTheOneMadeFromScratchAndIsSaved() {
        val m = maker()
        m.make(library, ist, now, 0, details, final = false)
        var rows = emptyMap<Long, CameraDetail>()
        for (i in 0 until 5) {
            rows = rows + (library[i].id to detail(i))
            clock += 100
            m.make(library, ist, now, CameraFingerprint.of(rows), { rows }, final = false)
        }
        val done = m.make(library, ist, now, CameraFingerprint.of(rows), { rows }, final = true)
        assertEquals(StatsCompute.of(library, ist, now, rows), done)
        assertEquals(CameraFingerprint.of(rows), savedDetailCount())
    }

    @Test
    fun aLibraryThatChangedWhileDetailsAreReadIsCountedInFull() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details, final = false)
        val next = m.make(library + item(99), ist, now, 0, details, final = false)
        assertEquals(first.totals.count + 1, next.totals.count)
    }

    @Test
    fun aPhotoReadAgainAfterAnEditIsMadeAgainEvenThoughTheNumberOfRowsIsTheSame() {
        val m = maker()
        val stale = mapOf(library[0].id to detail(0, modifiedSec = library[0].modifiedSec - 500))
        val before = m.make(library, ist, now, CameraFingerprint.of(stale), { stale }, final = true)
        assertEquals("the stored row is for the file as it was", 0, before.cameras.read)
        val fresh = mapOf(library[0].id to detail(0))
        assertEquals(stale.size, fresh.size)
        val after = m.make(library, ist, now, CameraFingerprint.of(fresh), { fresh }, final = true)
        assertEquals(1, after.cameras.read)
    }

    private fun savedDetailCount(): Long? = StatsCacheFile(file).load()?.key?.details
}
