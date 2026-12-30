package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy.DAY_MS
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy.GB
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy.HOUR_MS
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy.Kept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the phone keeps of what was opened, and what goes first (docs/CLOUD_BACKUP.md section 13.9), on a fake clock. */
class CachePolicyTest {
    private val now = 1_800_000_000_000L
    private val mb = CachePolicy.MB

    private fun kept(id: String, takenMs: Long = now - 400 * DAY_MS, lastAccessMs: Long = now, bytes: Long = mb) = Kept(id, takenMs, lastAccessMs, bytes)

    @Test
    fun anOriginalIsKeptADayAfterItWasLastOpened() {
        val k = kept("a", lastAccessMs = now)
        assertEquals(now + 24 * HOUR_MS, CachePolicy.expiresAtMs(k, now))
        assertFalse(CachePolicy.isExpired(k, now + 24 * HOUR_MS - 1))
        assertTrue(CachePolicy.isExpired(k, now + 24 * HOUR_MS))
        // Opened again: the day starts again from then.
        assertFalse(CachePolicy.isExpired(k.copy(lastAccessMs = now + 20 * HOUR_MS), now + 30 * HOUR_MS))
    }

    @Test
    fun oneTakenInTheLastWeekIsKeptAWeekAfterItWasLastOpenedWhileItIsOfTheLastWeek() {
        val fresh = kept("a", takenMs = now - DAY_MS, lastAccessMs = now)
        assertTrue(CachePolicy.isRecent(fresh.takenMs, now))
        assertEquals(now + 7 * DAY_MS, CachePolicy.expiresAtMs(fresh, now))
        assertFalse("five days later it is still of the last week, and kept", CachePolicy.isExpired(fresh, now + 5 * DAY_MS))
        assertTrue("seven days after the last open it goes", CachePolicy.isExpired(fresh, now + 7 * DAY_MS))
        // Taken six days ago and opened now: in two days it is eight days old, no longer of the last week, and the 24 hours of its last open have passed.
        val aging = kept("b", takenMs = now - 6 * DAY_MS, lastAccessMs = now)
        assertFalse(CachePolicy.isExpired(aging, now + 20 * HOUR_MS))
        assertTrue("judged when asked, not when it was opened", CachePolicy.isExpired(aging, now + 2 * DAY_MS))
        assertEquals("then the day after its last open applies", now + DAY_MS, CachePolicy.expiresAtMs(aging, now + 2 * DAY_MS))
        // The edge of the week.
        assertTrue(CachePolicy.isRecent(now - 7 * DAY_MS + 1, now))
        assertFalse(CachePolicy.isRecent(now - 7 * DAY_MS, now))
    }

    @Test
    fun anUnknownDateIsNeverRecentAndADateInTheFutureIsStillBoundByTheLastOpen() {
        assertFalse(CachePolicy.isRecent(0, now))
        assertFalse(CachePolicy.isRecent(-5, now))
        // A date so far back that "now minus it" wraps around is not one of the last week either.
        assertFalse(CachePolicy.isRecent(Long.MIN_VALUE, now))
        assertEquals(now + DAY_MS, CachePolicy.expiresAtMs(kept("a", takenMs = 0), now))
        val future = kept("b", takenMs = now + 400 * DAY_MS, lastAccessMs = now)
        assertTrue(CachePolicy.isRecent(future.takenMs, now))
        assertEquals("a week after its last open, never longer", now + 7 * DAY_MS, CachePolicy.expiresAtMs(future, now))
        assertTrue(CachePolicy.isExpired(future, now + 7 * DAY_MS))
    }

    @Test
    fun aLastOpenAfterNowCountsAsNowSoAClockSetBackNeverKeepsACopyForWeeks() {
        // Opened while the clock ran 30 days ahead, then the clock was set right: a day (or a week) from now, not from the wrong time.
        assertEquals(now + DAY_MS, CachePolicy.expiresAtMs(kept("a", lastAccessMs = now + 30 * DAY_MS), now))
        assertEquals(now + 7 * DAY_MS, CachePolicy.expiresAtMs(kept("b", takenMs = now - DAY_MS, lastAccessMs = now + 30 * DAY_MS), now))
    }

    @Test
    fun theSizesAreDecimalAsAndroidCountsThem() {
        assertEquals(1_000_000_000L, CachePolicy.GB)
        assertEquals(2_000_000_000L, CachePolicy.DEFAULT_CAP)
        assertEquals(1_000_000_000L, CachePolicy.RESERVE_BYTES)
        assertEquals(256_000_000L, ThumbStore.CAP_BYTES)
    }

    @Test
    fun theCapIsTheOwnersChoiceAndNeverTheLastGigabyteOfFreeSpace() {
        assertEquals(listOf(1 * GB, 2 * GB, 5 * GB, 10 * GB), CachePolicy.CAP_CHOICES)
        assertEquals(2 * GB, CachePolicy.DEFAULT_CAP)
        assertEquals(5 * GB, CachePolicy.capOrDefault(5 * GB))
        for (other in listOf(null, 0L, -1L, 3 * GB, 2 * GB + 1, 3L shl 30, Long.MAX_VALUE)) assertEquals("$other", 2 * GB, CachePolicy.capOrDefault(other))
        // A cap an earlier build saved in binary units is the same choice.
        for (n in listOf(1L, 5L, 10L)) assertEquals("$n GiB", n * GB, CachePolicy.capOrDefault(n shl 30))
        // Plenty of room: the owner's cap.
        assertEquals(2 * GB, CachePolicy.capFor(2 * GB, savedBytes = 0, freeBytes = 50 * GB))
        // What the store holds counts as its own room: 1.5 GB kept and 1 GB free leaves it 1.5 GB, not 0.
        assertEquals(1500 * mb, CachePolicy.capFor(2 * GB, savedBytes = 1500 * mb, freeBytes = GB))
        assertEquals(1500 * mb + 100 * mb, CachePolicy.capFor(2 * GB, savedBytes = 1500 * mb, freeBytes = GB + 100 * mb))
        // Under a gigabyte free with nothing kept: nothing may be kept, never less than nothing.
        assertEquals(0L, CachePolicy.capFor(2 * GB, savedBytes = 0, freeBytes = GB - 1))
        assertEquals(0L, CachePolicy.capFor(2 * GB, savedBytes = 0, freeBytes = 0))
        // Kept, and the phone filled up since: the store gives back what it holds over the line.
        assertEquals(GB - 200 * mb, CachePolicy.capFor(2 * GB, savedBytes = GB, freeBytes = GB - 200 * mb))
    }

    @Test
    fun overTheCapTheExpiredGoFirstThenTheEarliestToExpireThenTheLeastRecentlyOpened() {
        val list = listOf(
            kept("old-recently", lastAccessMs = now - 2 * HOUR_MS),
            kept("expired-late", lastAccessMs = now - 30 * HOUR_MS),
            kept("week-old-open", takenMs = now - DAY_MS, lastAccessMs = now - 3 * DAY_MS),
            kept("old-earlier", lastAccessMs = now - 5 * HOUR_MS),
            kept("expired-early", lastAccessMs = now - 40 * HOUR_MS),
            kept("twin-b", lastAccessMs = now - 3 * HOUR_MS),
        )
        // Under the cap: only the expired go, the earliest first.
        assertEquals(listOf("expired-early", "expired-late"), CachePolicy.toEvict(list, emptySet(), cap = 100 * mb, nowMs = now))
        // A cap of 2 objects: the expired, then by expiry (old-earlier at now+19h, twin-b at now+21h, old-recently at now+22h; the photo of the week at now+4d).
        assertEquals(listOf("expired-early", "expired-late", "old-earlier", "twin-b"), CachePolicy.toEvict(list, emptySet(), cap = 2 * mb, nowMs = now))
        assertEquals(listOf("expired-early", "expired-late", "old-earlier", "twin-b", "old-recently", "week-old-open"), CachePolicy.toEvict(list, emptySet(), cap = 0, nowMs = now))
        // Expiry before the last open: a photo of the last week opened 6 days ago (expires in a day) goes after one opened 2 hours ago (in 22 hours).
        val week = listOf(kept("week", takenMs = now - DAY_MS, lastAccessMs = now - 6 * DAY_MS + HOUR_MS), kept("old", lastAccessMs = now - 2 * HOUR_MS))
        assertEquals(listOf("old"), CachePolicy.toEvict(week, emptySet(), cap = mb, nowMs = now))
        // The same expiry (both in a day): the one opened longer ago goes first, whatever the order they are listed in.
        val same = listOf(Kept("opened-now", 0, now, mb), Kept("opened-6-days-ago", now - DAY_MS, now - 6 * DAY_MS, mb))
        assertEquals(CachePolicy.expiresAtMs(same[0], now), CachePolicy.expiresAtMs(same[1], now))
        assertEquals(listOf("opened-6-days-ago"), CachePolicy.toEvict(same, emptySet(), cap = mb, nowMs = now))
    }

    @Test
    fun anObjectOpenRightNowNeverGoesEvenExpiredOrOverTheCap() {
        val list = listOf(kept("open", lastAccessMs = now - 50 * HOUR_MS, bytes = 3 * mb), kept("other", lastAccessMs = now, bytes = mb))
        assertEquals(listOf("other"), CachePolicy.toEvict(list, setOf("open"), cap = 0, nowMs = now))
        assertEquals(emptyList<String>(), CachePolicy.toEvict(list, setOf("open", "other"), cap = 0, nowMs = now))
    }

    @Test
    fun aWriteThatDoesNotFitEvenWithEverythingElseGoneIsNotKeptAndRemovesNothing() {
        val list = listOf(
            kept("video", lastAccessMs = now, bytes = 6 * mb),
            kept("photo", lastAccessMs = now - HOUR_MS, bytes = 2 * mb),
            kept("stale", lastAccessMs = now - 30 * HOUR_MS, bytes = mb),
        )
        // Fits with room: only the expired go (a write is a sweep too).
        assertEquals(CachePolicy.Admit(true, listOf("stale")), CachePolicy.admit(mb, list, setOf("video"), cap = 20 * mb, nowMs = now))
        // Fits once the photo goes too.
        assertEquals(CachePolicy.Admit(true, listOf("stale", "photo")), CachePolicy.admit(2 * mb, list, setOf("video"), cap = 8 * mb, nowMs = now))
        // The open video alone is 6 MB; 3 MB more of it cannot fit under 8 MB whatever goes: not kept, nothing removed for it.
        assertEquals(CachePolicy.Admit(false, emptyList()), CachePolicy.admit(3 * mb, list, setOf("video"), cap = 8 * mb, nowMs = now))
        // Not open, the video may go to make room.
        assertEquals(CachePolicy.Admit(true, listOf("stale", "photo", "video")), CachePolicy.admit(3 * mb, list, emptySet(), cap = 3 * mb, nowMs = now))
        assertTrue(CachePolicy.admit(0, emptyList(), emptySet(), cap = 0, nowMs = now).admitted)
        assertFalse(CachePolicy.admit(1, emptyList(), emptySet(), cap = 0, nowMs = now).admitted)
        assertFalse(CachePolicy.admit(-1, emptyList(), emptySet(), cap = 10, nowMs = now).admitted)
    }

    @Test
    fun theFreeSpaceIsAskedAtEveryWriteThroughTheCapItGives() {
        // A 4 GiB video being played on a phone with 3 GB free and nothing else kept: it may hold 2 GB (the cap), not more.
        var held = 0L
        while (held < 8 * GB && CachePolicy.admit(mb, listOf(kept("video", bytes = held)), setOf("video"), CachePolicy.capFor(2 * GB, held, 3 * GB - held), now).admitted) held += mb
        assertEquals(2 * GB, held)
        // With 1.5 GB free: it stops when the phone is down to its last gigabyte.
        held = 0L
        while (held < 8 * GB && CachePolicy.admit(mb, listOf(kept("video", bytes = held)), setOf("video"), CachePolicy.capFor(2 * GB, held, 1500 * mb - held), now).admitted) held += mb
        assertEquals(500 * mb, held)
    }

    @Test
    fun thumbnailsGoLeastRecentlyUsedFirstAndThoseOfTheLastWeekLast() {
        val list = listOf(
            kept("week-old-unused", takenMs = now - 2 * DAY_MS, lastAccessMs = now - 300 * DAY_MS),
            kept("old-used-now", lastAccessMs = now),
            kept("old-unused", lastAccessMs = now - 10 * DAY_MS),
            kept("week-used", takenMs = now - HOUR_MS, lastAccessMs = now - 2 * DAY_MS),
            kept("unknown-date", takenMs = 0, lastAccessMs = now - DAY_MS),
        )
        assertEquals(listOf("old-unused", "unknown-date", "old-used-now", "week-old-unused", "week-used"), CachePolicy.thumbsToEvict(list, goal = 0, nowMs = now))
        assertEquals(listOf("old-unused", "unknown-date"), CachePolicy.thumbsToEvict(list, goal = 3 * mb, nowMs = now))
        assertEquals(emptyList<String>(), CachePolicy.thumbsToEvict(list, goal = 5 * mb, nowMs = now))
        // A week later the same thumbnails are old ones: least recently used first, whatever their date.
        assertEquals(listOf("week-old-unused", "old-unused", "week-used", "unknown-date", "old-used-now"), CachePolicy.thumbsToEvict(list, goal = 0, nowMs = now + 8 * DAY_MS))
    }
}
