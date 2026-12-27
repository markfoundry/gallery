package com.markfoundry.gallery.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupOutcomeTest {
    private val ends = listOf(
        BackupEnd.Complete, BackupEnd.Stopped, BackupEnd.Refused(12_000_000_000, 3_000_000_000), BackupEnd.DriveFull, BackupEnd.Unavailable,
        BackupEnd.NoAccess, BackupEnd.VaultImportOpen, BackupEnd.PhoneFull, BackupEnd.ReadOnly, BackupEnd.NoLibraryAccess,
    )

    @Test
    fun everyEndSurvivesBeingSavedAndRead() {
        for (end in ends) {
            val f = BackupFinish(BackupResult(end, 4, 1, 2, 5_000, 3, skipped = 6), 1_800_000_000_000L, freeAtEnd = 77, seen = true)
            assertEquals("$end", f.copy(target = "saf:x"), BackupFinishCodec.decode(BackupFinishCodec.encode(f), "saf:x"))
        }
    }

    @Test
    fun theCloudEndsAndWhatIsMissingSurviveBeingSavedAndRead() {
        for (why in com.markfoundry.gallery.backup.cloud.CloudWhy.entries) {
            val f = BackupFinish(BackupResult(BackupEnd.Cloud(why), 4, 1, 2, 5_000, 3, skipped = 0, lost = 7, damaged = 3), 1_800_000_000_000L, freeAtEnd = null, seen = false)
            assertEquals("$why", f.copy(target = "cloud:h/b/"), BackupFinishCodec.decode(BackupFinishCodec.encode(f), "cloud:h/b/"))
        }
        // An ending saved before a bucket could be lost reads as none lost.
        val old = BackupFinishCodec.encode(BackupFinish(BackupResult(BackupEnd.Complete, 1, 0, 0, 1, 0), 1, null, false))
        assertEquals(0, BackupFinishCodec.decode(old.replace(",\"lost\":0", "").replace(",\"damaged\":0", ""), "x")!!.result.lost)
        assertEquals(0, BackupFinishCodec.decode(old.replace(",\"damaged\":0", ""), "x")!!.result.damaged)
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

    private fun cloudEnd(why: com.markfoundry.gallery.backup.cloud.CloudWhy) = BackupResult(BackupEnd.Cloud(why), 40, 0, 0, 5_000, 900)

    @Test
    fun aCloudRunThatLostItsConnectionIsRunAgainABoundedNumberOfTimesAndOnlyThen() {
        val lost = cloudEnd(com.markfoundry.gallery.backup.cloud.CloudWhy.NO_CONNECTION)
        for (attempt in 0 until BackupEndings.CLOUD_RETRIES) assertEquals("attempt $attempt", true, BackupEndings.retriesLater(lost, attempt))
        assertEquals("after the last retry it says so", false, BackupEndings.retriesLater(lost, BackupEndings.CLOUD_RETRIES))
        for (why in com.markfoundry.gallery.backup.cloud.CloudWhy.entries.filter { it != com.markfoundry.gallery.backup.cloud.CloudWhy.NO_CONNECTION }) {
            assertEquals("$why is not a drop of the connection", false, BackupEndings.retriesLater(cloudEnd(why), 0))
        }
        for (end in ends) assertEquals("$end", false, BackupEndings.retriesLater(BackupResult(end, 1, 0, 0, 1, 0), 0))
    }
}
