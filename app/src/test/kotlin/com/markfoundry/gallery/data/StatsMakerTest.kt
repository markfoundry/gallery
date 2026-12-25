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
        val made = m.make(library, ist, now, detailCount = 0, details = details)
        assertEquals(StatsCompute.of(library, ist, now), made)
        val saved = maker().saved()
        assertNotNull(saved)
        assertEquals(made, saved!!.stats)
        assertTrue(saved.matches(StatsKey.of(library, ist, 0)))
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
    fun anotherTimeZoneIsMadeAgain() {
        val m = maker()
        val first = m.make(library, ist, now, 0, details)
        val la = m.make(library, ZoneId.of("America/Los_Angeles"), now, 0, details)
        assertNotSame(first, la)
    }

    @Test
    fun whileCameraDetailsAreBeingReadASaveWaitsFiveSeconds() {
        val m = maker()
        m.make(library, ist, now, 0, details, final = false)
        assertEquals("the first result is saved at once", 0, savedDetailCount())
        clock += 1_000
        m.make(library, ist, now, 25, { emptyMap() }, final = false)
        assertEquals("a second later it is not", 0, savedDetailCount())
        clock += 5_000
        m.make(library, ist, now, 50, { emptyMap() }, final = false)
        assertEquals("five seconds on it is", 50, savedDetailCount())
    }

    @Test
    fun theLastResultIsSavedWhenTheWorkEnds() {
        val m = maker()
        m.make(library, ist, now, 0, details, final = false)
        clock += 100
        m.make(library, ist, now, 25, { emptyMap() }, final = false)
        assertEquals(0, savedDetailCount())
        clock += 100
        m.make(library, ist, now, 25, { emptyMap() }, final = true)
        assertEquals("the same numbers, now final: saved", 25, savedDetailCount())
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

    private fun savedDetailCount(): Int? = StatsCacheFile(file).load()?.key?.details
}
