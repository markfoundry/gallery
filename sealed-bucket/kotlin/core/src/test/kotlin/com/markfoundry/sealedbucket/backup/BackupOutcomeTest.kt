package com.markfoundry.sealedbucket.backup

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupOutcomeTest {
    private val ends = listOf(
        BackupEnd.Complete, BackupEnd.Stopped, BackupEnd.Refused(12_000_000_000, 3_000_000_000), BackupEnd.DriveFull, BackupEnd.Unavailable,
        BackupEnd.NoAccess, BackupEnd.Held, BackupEnd.PhoneFull, BackupEnd.ReadOnly, BackupEnd.NoLibraryAccess,
    )

    @Test
    fun everyEndSurvivesBeingSavedAndRead() {
        for (end in ends) {
            val f = BackupFinish(BackupResult(end, 4, 1, 2, 5_000, 3, skipped = 6), 1_800_000_000_000L, freeAtEnd = 77, seen = true)
            assertEquals("$end", f.copy(target = "saf:x"), BackupFinishCodec.decode(BackupFinishCodec.encode(f), "saf:x"))
        }
    }

    /** The names saved on the phone: renaming an end in the code must not change them, or an ending saved before reads as none. */
    @Test
    fun theSavedNamesOfTheEndsStayAsTheyAre() {
        val saved = { end: BackupEnd -> JSONObject(BackupFinishCodec.encode(BackupFinish(BackupResult(end, 0, 0, 0, 0, 0), 1))).getString("end") }
        assertEquals(
            listOf("complete", "stopped", "refused", "drive_full", "unavailable", "no_access", "vault", "phone_full", "read_only", "no_library"),
            ends.map(saved),
        )
        assertEquals(
            listOf(
                "cloud_wrong_key", "cloud_no_bucket", "cloud_no_connection", "cloud_not_allowed", "cloud_full", "cloud_wrong_endpoint", "cloud_wrong_code",
                "cloud_newer_format", "cloud_no_secrets", "cloud_bad_folder", "cloud_clock", "cloud_bad_repository", "cloud_unverifiable_etag",
                "cloud_format_unavailable",
            ),
            com.markfoundry.sealedbucket.backup.cloud.CloudWhy.entries.map { saved(BackupEnd.Cloud(it)) },
        )
    }

    @Test
    fun theCloudEndsAndWhatIsMissingSurviveBeingSavedAndRead() {
        for (why in com.markfoundry.sealedbucket.backup.cloud.CloudWhy.entries) {
            val f = BackupFinish(BackupResult(BackupEnd.Cloud(why), 4, 1, 2, 5_000, 3, skipped = 0, lost = 7, damaged = 3), 1_800_000_000_000L, freeAtEnd = null, seen = false)
            assertEquals("$why", f.copy(target = "cloud:h/b/"), BackupFinishCodec.decode(BackupFinishCodec.encode(f), "cloud:h/b/"))
        }
        // An ending saved before a bucket could be lost reads as none lost.
        val old = BackupFinishCodec.encode(BackupFinish(BackupResult(BackupEnd.Complete, 1, 0, 0, 1, 0), 1, null, false))
        assertEquals(0, BackupFinishCodec.decode(old.replace(",\"lost\":0", "").replace(",\"damaged\":0", ""), "x")!!.result.lost)
        assertEquals(0, BackupFinishCodec.decode(old.replace(",\"damaged\":0", ""), "x")!!.result.damaged)
    }

    @Test
    fun theFilesSkippedAsDuplicatesSurviveBeingSavedAndAnOlderEndingReadsAsNone() {
        val f = BackupFinish(BackupResult(BackupEnd.Complete, 2, 0, 0, 900, 0, duplicates = 41, duplicateBytes = 7_300_000_000), 1_800_000_000_000L)
        assertEquals(f.copy(target = "cloud:h/b/"), BackupFinishCodec.decode(BackupFinishCodec.encode(f), "cloud:h/b/"))
        val old = BackupFinishCodec.encode(f).replace(",\"dups\":41", "").replace(",\"dupBytes\":7300000000", "")
        assertTrue(old, "dup" !in old)
        val read = BackupFinishCodec.decode(old, "x")!!.result
        assertEquals(0, read.duplicates)
        assertEquals(0L, read.duplicateBytes)
    }

    @Test
    fun aLateWriteThatTheEndingWasShownNeverTurnsALaterEndingIntoAShownOne() {
        val ledger = MemoryLedger()
        val first = BackupFinish(BackupResult(BackupEnd.DriveFull, 2, 0, 0, 10, 5), atMs = 100, target = "t")
        val second = BackupFinish(BackupResult(BackupEnd.Complete, 9, 0, 0, 90, 0), atMs = 200, target = "t")
        ledger.setFinish("t", first)
        // The page showed the first ending; before the write that says so, the next run ended and wrote its own.
        ledger.setFinish("t", second)
        ledger.markFinishShown("t", 100)
        assertEquals(second, ledger.lastFinish("t"))
        ledger.markFinishShown("t", 200)
        assertEquals(second.copy(seen = true), ledger.lastFinish("t"))
    }

    @Test
    fun anEndingIsShownOnlyOnceAndOnlyAtItsOwnTime() {
        val f = BackupFinish(BackupResult(BackupEnd.Complete, 1, 0, 0, 1, 0), atMs = 100)
        assertEquals(f.copy(seen = true), f.shownIfWrittenAt(100))
        assertNull(f.shownIfWrittenAt(101))
        assertNull(f.copy(seen = true).shownIfWrittenAt(100))
    }

    @Test
    fun aFinishWithNoRoomFigureReadsBackWithoutOne() {
        val f = BackupFinish(BackupResult(BackupEnd.Complete, 1, 0, 0, 10, 0), 5)
        assertNull(BackupFinishCodec.decode(BackupFinishCodec.encode(f))!!.freeAtEnd)
    }

    @Test
    fun somethingThatIsNotAFinishReadsAsNone() {
        assertNull(BackupFinishCodec.decode("not json"))
        assertNull(BackupFinishCodec.decode("""{"end":"something new","copied":1,"already":0,"failed":0,"bytes":0,"remaining":0,"at":1}"""))
        assertNull(BackupFinishCodec.decode("""{"end":"complete"}"""))
    }

    @Test
    fun aRunTheSystemStoppedSaysNothingBecauseItWillBeRunAgain() {
        val stopped = BackupResult(BackupEnd.Stopped, 4, 0, 0, 100, 9)
        assertNull(BackupEndings.toShow(stopped, cancelledByUser = false))
        assertEquals(stopped, BackupEndings.toShow(stopped, cancelledByUser = true))
        val done = BackupResult(BackupEnd.Complete, 4, 0, 0, 100, 0)
        assertEquals(done, BackupEndings.toShow(done, cancelledByUser = false))
    }

    private fun cloudEnd(why: com.markfoundry.sealedbucket.backup.cloud.CloudWhy) = BackupResult(BackupEnd.Cloud(why), 40, 0, 0, 5_000, 900)

    @Test
    fun aCloudRunThatCouldNotReachTheBucketWaitsShortAndBoundedWaitsOfItsOwnAndThenSaysSo() {
        val lost = cloudEnd(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION).copy(copied = 0)
        assertEquals(listOf(2L, 4L, 8L, 15L, 15L, 15L), (1..BackupEndings.CLOUD_RETRIES).map { BackupEndings.cloudRetryMinutes(lost, it) })
        assertNull("after the last retry it says so", BackupEndings.cloudRetryMinutes(lost, BackupEndings.CLOUD_RETRIES + 1))
        assertNull("no count, no retry", BackupEndings.cloudRetryMinutes(lost, 0))
        assertTrue("a day of slices cannot make a wait long: the longest is 15 minutes", BackupEndings.CLOUD_RETRY_MINUTES.max() <= 15)
        for (why in com.markfoundry.sealedbucket.backup.cloud.CloudWhy.entries.filter { it != com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION }) {
            assertNull("$why is not a drop of the connection", BackupEndings.cloudRetryMinutes(cloudEnd(why), 1))
        }
        for (end in ends) assertNull("$end", BackupEndings.cloudRetryMinutes(BackupResult(end, 1, 0, 0, 1, 0), 1))
    }

    @Test
    fun theCountOfRunsThatCouldNotReachTheBucketGrowsWithoutProgressAndStartsAgainWhenAFileWasCopied() {
        val none = cloudEnd(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION).copy(copied = 0)
        val some = none.copy(copied = 3)
        assertEquals(1, BackupEndings.unreachableAfter(0, none))
        assertEquals(4, BackupEndings.unreachableAfter(3, none))
        assertEquals("a run that copied a file reached the bucket a moment ago: the series starts again", 1, BackupEndings.unreachableAfter(5, some))
        assertEquals("a run that ended any other way ended the series", 0, BackupEndings.unreachableAfter(5, BackupResult(BackupEnd.Complete, 2, 0, 0, 1, 0)))
        assertEquals(0, BackupEndings.unreachableAfter(5, cloudEnd(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.WRONG_KEY)))
        assertEquals("stopped before it learned anything: as it was", 5, BackupEndings.unreachableAfter(5, BackupResult(BackupEnd.Stopped, 0, 0, 0, 1, 9)))
        assertEquals("stopped after copying: the bucket was reached", 0, BackupEndings.unreachableAfter(5, BackupResult(BackupEnd.Stopped, 4, 0, 0, 1, 9)))
    }

    @Test
    fun theCountIsKeptWhileTriesRemainAndStartsAgainOnceTheSeriesEndedWithTheMessage() {
        val none = cloudEnd(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_CONNECTION).copy(copied = 0)
        for (count in 1..BackupEndings.CLOUD_RETRIES) {
            assertEquals("run $count still has its retry", count, BackupEndings.unreachableToKeep(none, count))
            assertNotNull(BackupEndings.cloudRetryMinutes(none, count))
        }
        val last = BackupEndings.CLOUD_RETRIES + 1
        assertNull("the run after the last retry says it", BackupEndings.cloudRetryMinutes(none, last))
        assertEquals("and the series is over: the next press is a first one", 0, BackupEndings.unreachableToKeep(none, last))
        assertEquals("another ending keeps what it was given", 3, BackupEndings.unreachableToKeep(cloudEnd(com.markfoundry.sealedbucket.backup.cloud.CloudWhy.WRONG_KEY), 3))
    }
}
