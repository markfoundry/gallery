package com.markfoundry.gallery.backup

import androidx.work.NetworkType
import com.markfoundry.gallery.backup.MobileData.Link
import com.markfoundry.gallery.backup.MobileData.No
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.sealedbucket.domain.BackupSource
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.markfoundry.sealedbucket.backup.LedgerFacts

/** "Back up new items on mobile data": which items, how much a day, on which link. The rules alone, no phone. */
class MobileDataTest {
    private val consent = 1_800_000_000_000L
    private val utc = ZoneId.of("UTC")
    private val bucket = BackupConfig(cloudTarget = "cloud:h/b/", destName = "b on h")
    private val allowed = CloudConfig(mobileData = true, mobileConsentAtMs = consent)

    private fun source(id: Long, size: Long) = BackupSource("DCIM/Camera/IMG_$id.jpg", "IMG_$id.jpg", "DCIM/Camera/", size, 0, 0, id, "image/jpeg")

    @Test
    fun onlyAnItemAddedAtOrAfterTheConsentIsNew() {
        assertTrue(MobileData.isNew(consent / 1000, consent))
        assertTrue(MobileData.isNew(consent / 1000 + 1, consent))
        assertFalse("the second before", MobileData.isNew(consent / 1000 - 1, consent))
        assertFalse("the old library", MobileData.isNew(1_700_000_000, consent))
        assertFalse("no date added is never new", MobileData.isNew(0, consent))
        assertFalse("no consent, nothing is new", MobileData.isNew(consent / 1000 + 5, 0))
        assertTrue("the consent's own second counts whole", MobileData.isNew((consent + 999) / 1000, consent + 999))
    }

    @Test
    fun theLimitIsOneOfThreeAndAnythingElseIsTheDefault() {
        assertEquals(listOf(100_000_000L, 300_000_000L, 1_000_000_000L), MobileData.LIMITS)
        assertEquals(300_000_000L, MobileData.DEFAULT_LIMIT)
        for (l in MobileData.LIMITS) assertEquals(l, MobileData.limitOrDefault(l))
        assertEquals(MobileData.DEFAULT_LIMIT, MobileData.limitOrDefault(0))
        assertEquals("never an unlimited day from a damaged file", MobileData.DEFAULT_LIMIT, MobileData.limitOrDefault(Long.MAX_VALUE))
        assertEquals(MobileData.DEFAULT_LIMIT, MobileData.limitOrDefault(-1))
    }

    @Test
    fun theDayIsTheLocalCalendarDay() {
        val midnightUtc = 1_800_057_600_000L // 2027-01-16T00:00:00Z
        assertEquals(MobileData.dayOf(midnightUtc, utc), MobileData.dayOf(midnightUtc + 86_399_999, utc))
        assertEquals(MobileData.dayOf(midnightUtc, utc) + 1, MobileData.dayOf(midnightUtc + 86_400_000, utc))
        assertEquals(MobileData.dayOf(midnightUtc, utc) - 1, MobileData.dayOf(midnightUtc - 1, utc))
        // Half past five in the morning in India is still the day before in UTC.
        val kolkata = ZoneId.of("Asia/Kolkata")
        assertEquals(MobileData.dayOf(midnightUtc, utc), MobileData.dayOf(midnightUtc - 60_000, kolkata))
    }

    @Test
    fun whatWasSentIsCountedForTheDayAndANewDayStartsAtZero() {
        var s = BackupWatchState()
        assertEquals(0, MobileData.spent(s, 100))
        s = MobileData.add(s, 100, 40)
        s = MobileData.add(s, 100, 2)
        assertEquals(100L, s.mobileDay)
        assertEquals(42, MobileData.spent(s, 100))
        assertEquals("the next day starts at nothing", 0, MobileData.spent(s, 101))
        s = MobileData.add(s, 101, 7)
        assertEquals(101L, s.mobileDay)
        assertEquals(7, MobileData.spent(s, 101))
    }

    @Test
    fun aClockSetBackDoesNotGiveTheDayBack() {
        var s = MobileData.add(BackupWatchState(), 100, 90)
        assertEquals("yesterday by the clock is still the day that was counted", 90, MobileData.spent(s, 99))
        s = MobileData.add(s, 99, 5)
        assertEquals("the largest day seen is kept", 100L, s.mobileDay)
        assertEquals(95, MobileData.spent(s, 99))
        assertEquals(95, MobileData.spent(s, 100))
        assertEquals(0, MobileData.spent(s, 101))
    }

    @Test
    fun nothingIsAddedForNothingSentAndTheSameObjectIsKept() {
        val s = MobileData.add(BackupWatchState(), 100, 10)
        assertTrue(MobileData.add(s, 100, 0) === s)
        assertTrue(MobileData.add(s, 100, -5) === s)
    }

    @Test
    fun whatIsLeftOfTodayNeverGoesBelowZero() {
        val s = MobileData.add(BackupWatchState(), 100, 250)
        assertEquals(50, MobileData.left(300, s, 100))
        assertEquals(0, MobileData.left(200, s, 100))
        assertEquals(300, MobileData.left(300, s, 101))
    }

    private val added = mapOf(1L to consent / 1000 + 10, 2L to consent / 1000 + 20, 3L to consent / 1000 + 30, 9L to 1_700_000_000L)

    @Test
    fun aRunTakesOnlyNewItemsThatFitWhatIsLeftSmallestFirst() {
        val pending = listOf(source(1, 60), source(2, 30), source(3, 50), source(9, 1))
        val plan = MobileData.take(pending, { added[it] ?: 0 }, consent, left = 100)
        assertEquals("the old item never goes, however small", 3, plan.fresh)
        assertEquals(listOf(2L, 3L), plan.taken.map { it.mediaId })
        assertEquals("the one that does not fit waits whole", 1, plan.waiting)
        assertEquals(80, plan.taken.sumOf { it.sizeBytes })
    }

    @Test
    fun aFileThatFillsWhatIsLeftExactlyGoesAndOneByteMoreWaits() {
        assertEquals(1, MobileData.take(listOf(source(1, 100)), { added[it] ?: 0 }, consent, left = 100).taken.size)
        val over = MobileData.take(listOf(source(1, 101)), { added[it] ?: 0 }, consent, left = 100)
        assertTrue(over.taken.isEmpty())
        assertEquals(1, over.waiting)
    }

    @Test
    fun withNothingLeftNothingIsTakenAndWithNoConsentNothingIsNew() {
        val pending = listOf(source(1, 10), source(2, 10))
        val none = MobileData.take(pending, { added[it] ?: 0 }, consent, left = 0)
        assertTrue(none.taken.isEmpty())
        assertEquals(2, none.waiting)
        val never = MobileData.take(pending, { added[it] ?: 0 }, consentAtMs = 0, left = 1_000)
        assertEquals(0, never.fresh)
        assertTrue(never.taken.isEmpty())
        assertEquals(0, MobileData.take(pending, { 0 }, consent, left = 1_000).fresh)
    }

    @Test
    fun anEmptyFileStillCountsAsAFileAndASkippedBigOneDoesNotHoldTheSmallOnesBehind() {
        val plan = MobileData.take(listOf(source(1, 500), source(2, 0), source(3, 40)), { added[it] ?: 0 }, consent, left = 50)
        assertEquals(listOf(2L, 3L), plan.taken.map { it.mediaId })
    }

    @Test
    fun theLinkDecidesBeforeAnythingIsRead() {
        assertNull(MobileData.linkNo(Link(Connection.MOBILE, roaming = false, dataSaver = false)))
        assertEquals("on Wi-Fi the other work decides, with its charger", No.ON_WIFI, MobileData.linkNo(Link(Connection.WIFI, roaming = false, dataSaver = false)))
        assertEquals(No.ON_WIFI, MobileData.linkNo(Link(Connection.WIFI, roaming = true, dataSaver = true)))
        assertEquals(No.NO_NETWORK, MobileData.linkNo(Link(Connection.NONE, roaming = false, dataSaver = false)))
        assertEquals(No.ROAMING, MobileData.linkNo(Link(Connection.MOBILE, roaming = true, dataSaver = false)))
        assertEquals(No.DATA_SAVER, MobileData.linkNo(Link(Connection.MOBILE, roaming = false, dataSaver = true)))
        assertEquals("a blocked app sees no network: the reason is Data Saver", No.DATA_SAVER, MobileData.linkNo(Link(Connection.NONE, roaming = false, dataSaver = true)))
        assertEquals(No.DATA_SAVER, MobileData.linkNo(Link(Connection.MOBILE, roaming = true, dataSaver = true)))
    }

    @Test
    fun itIsWantedOnlyForABucketWithBothSwitchesOnAndAConsentOnRecord() {
        assertTrue(MobileData.wanted(bucket, allowed))
        assertFalse("off by default", MobileData.wanted(bucket, CloudConfig()))
        assertFalse("the automatic backup is off", MobileData.wanted(bucket, allowed.copy(autoBackup = false)))
        assertFalse("a switch with no consent time is no consent", MobileData.wanted(bucket, CloudConfig(mobileData = true)))
        assertFalse("a drive", MobileData.wanted(BackupConfig(treeUri = "content://tree/1"), allowed))
        assertFalse(MobileData.wanted(BackupConfig(), allowed))
    }

    @Test
    fun itsWorkWaitsForANetworkThatIsNotRoamingAndABatteryThatIsNotLowAndNoCharger() {
        val c = MobileData.constraints().build()
        assertEquals(NetworkType.NOT_ROAMING, c.requiredNetworkType)
        assertTrue(c.requiresBatteryNotLow())
        assertFalse(c.requiresCharging())
    }

    @Test
    fun theMeterCountsWhatWasSentOffWifiOnly() {
        var wifi = false
        var now = 0L
        val counted = ArrayList<Long>()
        val meter = MobileMeter(onWifi = { wifi }, add = { counted += it }, clock = { now }, everyMs = 1_000, everyBytes = 100)
        meter.seen(40)
        assertTrue("under a step and under a second: nothing written yet", counted.isEmpty())
        meter.seen(120)
        assertEquals(listOf(120L), counted)
        now = 500
        meter.seen(150)
        assertEquals(listOf(120L), counted)
        now = 1_600
        meter.seen(151)
        assertEquals("a second on, the rest is written", listOf(120L, 31L), counted)
        wifi = true
        meter.seen(400)
        assertEquals("sent on Wi-Fi: not counted", listOf(120L, 31L), counted)
        wifi = false
        meter.seen(390)
        meter.seen(420)
        meter.close()
        assertEquals("and never counted later either; a count that fell back to 390 and rose to 420 sent 30 more", listOf(120L, 31L, 30L), counted)
        meter.close()
        assertEquals(181, counted.sum())
    }

    @Test
    fun aFileTheBucketAlreadyHeldMovesTheBarAndIsNotCountedAgainstTheDay() {
        val counted = ArrayList<Long>()
        val meter = MobileMeter(onWifi = { false }, add = { counted += it }, clock = { 0L }, everyMs = 1_000, everyBytes = 1_000)
        fun at(done: Long, skipped: Long) = com.markfoundry.sealedbucket.backup.BackupProgress(1, 3, done, 300_000_000, "", skipped)
        // A 100 MB video the bucket holds already (nothing sent), then 40 MB of a new one, then a second copy of 60 MB skipped.
        meter.seen(at(100_000_000, 100_000_000))
        meter.seen(at(140_000_000, 100_000_000))
        meter.seen(at(200_000_000, 160_000_000))
        meter.close()
        assertEquals("only the 40 MB that were sent", 40_000_000L, counted.sum())
    }

    @Test
    fun theMeterCountsWhatASecondTryOfAFileSendsAgain() {
        val counted = ArrayList<Long>()
        val meter = MobileMeter(onWifi = { false }, add = { counted += it }, clock = { 0L }, everyMs = 1_000, everyBytes = 1_000)
        // A 90 MB video: the first try drops at 85, the engine's count goes back to 0, the second try sends all of it.
        meter.seen(85)
        meter.seen(0)
        meter.seen(40)
        meter.seen(90)
        meter.close()
        assertEquals("85 and then 90 went over mobile data, not the 90 the run ends on", 175, counted.sum())
    }

    // ---- a file that was only dated again is not new

    private fun photo(id: Long, addedMs: Long, takenMs: Long, modifiedMs: Long = takenMs, source: com.markfoundry.gallery.data.DateSource = com.markfoundry.gallery.data.DateSource.TAKEN) =
        com.markfoundry.gallery.testItem(id, takenMs = takenMs, addedSec = addedMs / 1000, modifiedSec = modifiedMs / 1000).copy(dateSource = source)

    @Test
    fun anOldFileWithAFreshDateAddedDoesNotGoOverMobileData() {
        val day = 86_400_000L
        val year = 365 * day
        val after = consent + 60_000
        val items = listOf(
            photo(1, addedMs = after, takenMs = after),
            // A copy of an old photo: the copy is of today, the camera's date is not.
            photo(2, addedMs = after, takenMs = consent - 3 * year, modifiedMs = after),
            // Android rebuilt its media list: every file is "added" today, and neither of its own dates is.
            photo(3, addedMs = after, takenMs = consent - year),
            // A screenshot has no camera date: the file's own time stands in.
            photo(4, addedMs = after, takenMs = 0, modifiedMs = after, source = com.markfoundry.gallery.data.DateSource.MODIFIED),
            photo(5, addedMs = after, takenMs = 0, modifiedMs = consent - year, source = com.markfoundry.gallery.data.DateSource.MODIFIED),
            // A date the user set in Photos is not the file's: the file's last change decides.
            photo(6, addedMs = after, takenMs = consent - 9 * year, modifiedMs = after, source = com.markfoundry.gallery.data.DateSource.SET),
            // Taken within the day before: a camera clock or a time zone that is off must not hold a real photo.
            photo(7, addedMs = after, takenMs = consent - day + 5_000),
            photo(8, addedMs = after, takenMs = consent - day - 5_000),
            // No date of its own at all: never guessed to be new.
            photo(9, addedMs = after, takenMs = 0, modifiedMs = 0, source = com.markfoundry.gallery.data.DateSource.UNKNOWN),
        )
        val added = MobileData.addedOf(items)
        val fresh = items.map { it.id }.filter { MobileData.isNew(added(it), consent) }
        assertEquals(listOf(1L, 4L, 6L, 7L), fresh)
        assertEquals("an id the library does not have", 0L, added(77))
        // The run's own plan reads the same rule.
        val sources = items.map { source(it.id, 10) }
        assertEquals(4, MobileData.plan(sources, LedgerFacts(emptyMap(), emptyMap(), emptyMap()), items, allowed, BackupWatchState(), 100)?.fresh)
    }

    @Test
    fun aRealNewPhotoCountsFromItsDateAddedAndAnOldOneFromItsOwn() {
        assertEquals(500L, MobileData.countsFromSec(addedSec = 500, madeSec = 500))
        assertEquals("made a little before it was added", 500L, MobileData.countsFromSec(addedSec = 500, madeSec = 400))
        assertEquals("made long before: its own date, a day on", 100L + MobileData.MADE_SLACK_SEC, MobileData.countsFromSec(addedSec = 9_000_000, madeSec = 100))
        assertEquals(0L, MobileData.countsFromSec(addedSec = 0, madeSec = 500))
        assertEquals(0L, MobileData.countsFromSec(addedSec = 500, madeSec = 0))
    }

    // ---- a clock that was set far forward and back

    @Test
    fun aTotalCountedOnADayFarAheadIsBroughtBackToTodayAndNotGivenBack() {
        // The clock stood a year ahead when 250 were sent.
        val ahead = MobileData.add(BackupWatchState(), 465, 250)
        assertEquals("today it is still counted: nothing is given back", 250, MobileData.spent(ahead, 100))
        val settled = MobileData.settled(ahead, 100)
        assertEquals(100L, settled.mobileDay)
        assertEquals(250, MobileData.spent(settled, 100))
        assertEquals("and tomorrow starts at nothing, not in a year", 0, MobileData.spent(settled, 101))
        assertEquals("left alone it would hold until the calendar got there", 250, MobileData.spent(ahead, 101))
        // What is sent today is added to it, on today.
        val more = MobileData.add(ahead, 100, 5)
        assertEquals(100L, more.mobileDay)
        assertEquals(255, MobileData.spent(more, 100))
        assertEquals(0, MobileData.spent(more, 101))
    }

    @Test
    fun oneDayBackOrTheSameDayIsLeftAsItWas() {
        val s = MobileData.add(BackupWatchState(), 100, 90)
        assertTrue("a clock put right around midnight is still that day", MobileData.settled(s, 99) === s)
        assertTrue(MobileData.settled(s, 100) === s)
        assertTrue(MobileData.settled(s, 101) === s)
        assertTrue("no day at all changes nothing", MobileData.settled(s, 0) === s)
        assertEquals(98L, MobileData.settled(s, 98).mobileDay)
    }

    @Test
    fun theCloudsListReadOnMobileDataComesOutOfTheDaysLimitAndOnWifiDoesNot() {
        val counted = ArrayList<Long>()
        var wifi = false
        val meter = MobileMeter(onWifi = { wifi }, add = { counted += it }, clock = { 0L }, everyMs = 1_000, everyBytes = 1_000_000)
        meter.read(70_000_000)
        assertEquals("written at once, before a file is sent", listOf(70_000_000L), counted)
        meter.seen(500)
        meter.close()
        assertEquals("and what is sent after it counts beside it", 70_000_500L, counted.sum())
        meter.read(0)
        wifi = true
        meter.read(9_000)
        assertEquals(70_000_500L, counted.sum())
        // What is left of the day is less by it: a later run takes fewer files.
        val state = MobileData.add(BackupWatchState(), 5, counted.sum())
        assertEquals(MobileData.left(100_000_000, BackupWatchState(), 5) - 70_000_500L, MobileData.left(100_000_000, state, 5))
    }
}
