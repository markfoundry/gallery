package com.markfoundry.gallery.backup

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupMessagesTest {
    private fun result(end: BackupEnd, copied: Int = 0, failed: Int = 0, remaining: Int = 0) = BackupResult(end, copied, 0, failed, 0, remaining)

    private fun say(end: BackupEnd, copied: Int = 0, failed: Int = 0) =
        BackupMessages.finish(result(end, copied, failed), "Backup drive", Locale.US)

    @Test
    fun aCleanRunNeedsNoMessage() {
        assertNull(say(BackupEnd.Complete, copied = 10))
    }

    @Test
    fun failuresAreCounted() {
        assertEquals(BackupMessage(BackupMessage.Tone.WARNING, "1 file could not be copied", "It is still in the not-backed-up count. Back up again to try it once more."), say(BackupEnd.Complete, copied = 9, failed = 1))
        assertEquals("3 files could not be copied", say(BackupEnd.Complete, failed = 3)!!.title)
    }

    @Test
    fun notEnoughRoomSaysBothNumbers() {
        val m = BackupMessages.finish(result(BackupEnd.Refused(12_400_000_000, 3_100_000_000)), "Backup drive", Locale.US)!!
        assertEquals(BackupMessage.Tone.ERROR, m.tone)
        assertEquals("Not enough room on Backup drive", m.title)
        assertEquals("This backup needs 12.4 GB and the drive has 3.1 GB free. Choose fewer folders or free up space on the drive.", m.body)
    }

    @Test
    fun aFullDriveSaysWhatWasCopied() {
        val m = say(BackupEnd.DriveFull, copied = 40)!!
        assertEquals("Backup drive is full", m.title)
        assertEquals("40 files were copied before it filled up. Free up space on the drive and back up again to go on.", m.body)
    }

    @Test
    fun aDisconnectedDriveKeepsWhatWasDone() {
        val m = say(BackupEnd.Unavailable, copied = 1)!!
        assertEquals("Backup drive was disconnected", m.title)
        assertEquals("1 file was copied before it stopped. Plug it back in and back up again to go on. Nothing was lost.", m.body)
    }

    @Test
    fun aDisconnectedDriveWithNothingCopiedYet() {
        assertEquals("Plug it back in and try again.", say(BackupEnd.Unavailable)!!.body)
    }

    @Test
    fun aTakenBackGrantAsksToChooseAgain() {
        val m = say(BackupEnd.NoAccess)!!
        assertEquals("Photos can no longer write to Backup drive", m.title)
        assertEquals("Android took the permission back. Choose the folder or drive again.", m.body)
    }

    @Test
    fun stoppedSaysItGoesOn() {
        val m = say(BackupEnd.Stopped, copied = 12)!!
        assertEquals(BackupMessage.Tone.INFO, m.tone)
        assertEquals("Stopped", m.title)
        assertEquals("12 files were copied. Back up again to go on from there.", m.body)
    }

    @Test
    fun stoppedBeforeAnythingWasCopied() {
        assertEquals("Back up again whenever you like.", say(BackupEnd.Stopped)!!.body)
    }

    @Test
    fun aMissingNameStillReads() {
        assertEquals("Not enough room on the drive", BackupMessages.finish(result(BackupEnd.Refused(2, 1)), "", Locale.US)!!.title)
    }
}
