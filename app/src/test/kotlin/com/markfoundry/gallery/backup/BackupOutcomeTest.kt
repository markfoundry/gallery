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
}
