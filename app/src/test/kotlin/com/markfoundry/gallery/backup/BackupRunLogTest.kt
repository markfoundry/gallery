package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.BackupRunNotes
import com.markfoundry.sealedbucket.backup.PauseKind
import com.markfoundry.sealedbucket.backup.UploadSlots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lines a backup run writes to the log (docs/CLOUD_BACKUP.md 13.15), with a clock the test moves. */
class BackupRunLogTest {
    private val lines = ArrayList<String>()
    private var now = 1_000_000L
    private val bigSize = UploadSlots.SMALL_BELOW

    private fun run(network: String = "wifi", charging: Boolean? = true, auto: Boolean = false, memory: String? = null, systemStop: Int? = null) =
        BackupRunLog({ lines += it }, { now }, { memory }, network, charging, auto, { systemStop })

    @Test
    fun theStartSaysWhatIsPlannedAndWhatThePhoneIsDoing() {
        run(network = "wifi", charging = true, auto = false).planned(files = 1_204, bytes = 76_543_210_000, uploads = 3)
        assertEquals(listOf("run: start files=1204 mb=76543 uploads=3 network=wifi charging=yes auto=no"), lines)
        lines.clear()
        run(network = "mobile", charging = false, auto = true).planned(0, 0, 1)
        assertEquals(listOf("run: start files=0 mb=0 uploads=1 network=mobile charging=no auto=yes"), lines)
        lines.clear()
        run(charging = null).planned(1, 1, 1)
        assertTrue(lines.single(), "charging=unknown" in lines.single())
    }

    @Test
    fun aHeartbeatComesOnceAMinuteWithTheSpeedOfThatMinute() {
        val log = run()
        log.planned(100, 10_000_000_000, 3)
        lines.clear()
        // Nothing before a minute is up, however often it is asked.
        repeat(5) { now += 10_000; log.heartbeat(done = 2, total = 100, bytesDone = 100_000_000, inFlight = 3) }
        assertEquals(emptyList<String>(), lines)
        now += 10_000
        log.heartbeat(done = 7, total = 100, bytesDone = 600_000_000, inFlight = 3)
        assertEquals(listOf("heartbeat: done=7/100 mb=600/10000 avg=10.0MB/s inflight=3 small=0 big=0"), lines)
        // The next minute is measured from the last line: 300 MB more in 60 s is 5 MB/s, not the average of the run.
        now += 59_000
        log.heartbeat(done = 9, total = 100, bytesDone = 900_000_000, inFlight = 2)
        assertEquals(1, lines.size)
        now += 1_000
        log.heartbeat(done = 9, total = 100, bytesDone = 900_000_000, inFlight = 2)
        assertEquals("heartbeat: done=9/100 mb=900/10000 avg=5.0MB/s inflight=2 small=0 big=0", lines.last())
    }

    @Test
    fun aMinuteWhereNothingMovedIsStillALineWithZeroSpeedAndASpeedNeverGoesBelowZero() {
        val log = run()
        log.planned(10, 1_000_000_000, 2)
        now += 60_000
        log.heartbeat(done = 0, total = 10, bytesDone = 0, inFlight = 2)
        assertTrue(lines.last(), "avg=0.0MB/s inflight=2" in lines.last())
        // A try that started again (its bytes went back to the start) is not a negative speed.
        now += 60_000
        log.heartbeat(done = 0, total = 10, bytesDone = 50_000_000, inFlight = 2)
        now += 60_000
        log.heartbeat(done = 0, total = 10, bytesDone = 10_000_000, inFlight = 2)
        assertTrue(lines.last(), "avg=0.0MB/s" in lines.last())
    }

    @Test
    fun aSmallFileThatWentFastIsOnlyCountedAndEveryOtherEndIsALine() {
        val log = run()
        log.planned(10, 1_000_000_000, 2)
        lines.clear()
        log.fileEnded(11, 3_000_000, 2, BackupRunNotes.FILE_COPIED)
        log.fileEnded(12, 4_000_000, 1, BackupRunNotes.FILE_ALREADY)
        assertEquals(emptyList<String>(), lines)
        // Big, slow, or not copied: a line each.
        log.fileEnded(21, bigSize, 40, BackupRunNotes.FILE_COPIED)
        log.fileEnded(22, 5_000_000, 31, BackupRunNotes.FILE_COPIED)
        log.fileEnded(23, 5_000_000, 3, BackupRunNotes.FILE_FAILED)
        log.fileEnded(24, 5_000_000, 3, BackupRunNotes.FILE_TOO_BIG)
        log.fileEnded(25, bigSize + 500_000_000, 900, BackupRunNotes.FILE_STOPPED)
        assertEquals(
            listOf(
                "file: id=21 size=big mb=33 seconds=40 outcome=copied",
                "file: id=22 size=small mb=5 seconds=31 outcome=copied",
                "file: id=23 size=small mb=5 seconds=3 outcome=failed",
                "file: id=24 size=small mb=5 seconds=3 outcome=too_big",
                "file: id=25 size=big mb=533 seconds=900 outcome=stopped",
            ),
            lines,
        )
    }

    @Test
    fun theHeartbeatCountsTheFilesThatCopiedBySizeClass() {
        val log = run()
        log.planned(10, 1_000_000_000, 2)
        repeat(3) { log.fileEnded(it.toLong(), 1_000_000, 1, BackupRunNotes.FILE_COPIED) }
        log.fileEnded(9, 2_000_000, 1, BackupRunNotes.FILE_ALREADY)
        log.fileEnded(10, 2_000_000, 1, BackupRunNotes.FILE_FAILED)
        log.fileEnded(20, bigSize, 5, BackupRunNotes.FILE_COPIED)
        lines.clear()
        now += 60_000
        log.heartbeat(5, 10, 100_000_000, 1)
        assertTrue(lines.single(), lines.single().endsWith("small=4 big=1"))
    }

    @Test
    fun aPauseSaysWhyAndAPauseForMemoryCarriesTheNumbers() {
        val log = run(memory = "availMb=900 thresholdMb=500 lineMb=1000 swapUsedPct=93 systemLow=no")
        log.paused(Reason.LOW_MEMORY, held = false)
        log.paused(Reason.THERMAL, held = false)
        log.paused(Reason.NOT_CHARGING, held = false)
        log.paused(null, held = true)
        log.paused(null, held = false)
        assertEquals(
            listOf(
                "pause: why=memory detail=low_memory availMb=900 thresholdMb=500 lineMb=1000 swapUsedPct=93 systemLow=no",
                "pause: why=heat detail=thermal",
                "pause: why=battery detail=not_charging",
                "pause: why=vault_hold",
                "pause: why=stop",
            ),
            lines,
        )
    }

    @Test
    fun theEngineIsGivenNotesThatTellAPauseWithThePacersOwnReason() {
        val log = run()
        var asked = 0
        val notes = log.notes { asked++; Reason.NOT_CHARGING }
        notes.planned(2, 3_000_000, 3)
        notes.fileEnded(7, bigSize, 4, BackupRunNotes.FILE_COPIED)
        now += 60_000
        notes.heartbeat(1, 2, 2_000_000, 1)
        // The engine knows only that the uploads may finish; the line says the pacer's own reason, and the closing line gets it too.
        notes.paused(PauseKind.LET_UPLOADS_FINISH, held = false)
        assertEquals(Reason.NOT_CHARGING, log.lastPause)
        // A pause the pacer did not make (the Vault hold, a Stop) says so, and the pacer is not asked.
        notes.paused(null, held = true)
        notes.paused(null, held = false)
        assertEquals(null, log.lastPause)
        assertEquals(1, asked)
        assertEquals(
            listOf(
                "run: start files=2 mb=3 uploads=3 network=wifi charging=yes auto=no",
                "file: id=7 size=big mb=33 seconds=4 outcome=copied",
                "heartbeat: done=1/2 mb=2/3 avg=0.0MB/s inflight=1 small=0 big=1",
                "pause: why=battery detail=not_charging",
                "pause: why=vault_hold",
                "pause: why=stop",
            ),
            lines,
        )
    }

    @Test
    fun aChangeOfTheUploadLimitIsALineAtMostOnceAMinuteAndTheLastStateIsNotLost() {
        val log = run(memory = "availMb=1482 thresholdMb=390 lineMb=780 swapUsedPct=94 systemLow=no trimLevel=0")
        val notes = log.notes { null }
        notes.planned(10, 1_000_000_000, 3)
        lines.clear()
        notes.uploadsLimit(1, 3)
        assertEquals(listOf("uploads: limit=1 of 3 availMb=1482 thresholdMb=390 lineMb=780 swapUsedPct=94 systemLow=no trimLevel=0"), lines)
        // A reading that flaps says nothing more inside the minute, and one that ends where the line already says adds nothing at all.
        repeat(5) {
            now += 5_000
            notes.uploadsLimit(3, 3)
            now += 1
            notes.uploadsLimit(1, 3)
        }
        assertEquals(1, lines.size)
        // It goes back to 3 and stays: held back until the minute is up, then said by the next look the run takes (the heartbeat's poll).
        notes.uploadsLimit(3, 3)
        now += 30_000
        notes.heartbeat(1, 10, 1_000_000, 1)
        assertEquals(1, lines.count { it.startsWith("uploads:") })
        now += 6_000
        notes.heartbeat(1, 10, 1_000_000, 1)
        assertEquals(2, lines.count { it.startsWith("uploads:") })
        assertTrue(lines.toString(), lines.any { it.startsWith("uploads: limit=3 of 3 ") })
        // Said once: the next looks do not say it again.
        now += 120_000
        notes.heartbeat(1, 10, 1_000_000, 1)
        assertEquals(2, lines.count { it.startsWith("uploads:") })
    }

    @Test
    fun theClosingSaysALimitChangeThatWasHeldBackSoTheLastStateIsSaidAtTheEnd() {
        val log = run(memory = "availMb=3000 thresholdMb=390 lineMb=780 swapUsedPct=60 systemLow=no trimLevel=0")
        val notes = log.notes { null }
        notes.planned(10, 1_000_000_000, 3)
        lines.clear()
        notes.uploadsLimit(1, 3)
        now += 10_000
        notes.uploadsLimit(3, 3)
        assertEquals("the second change is held back", 1, lines.count { it.startsWith("uploads:") })
        assertEquals("elapsed=10s mb=5 avg=0.5MB/s", log.closing(5_000_000))
        assertEquals(2, lines.count { it.startsWith("uploads:") })
        assertEquals("uploads: limit=3 of 3 availMb=3000 thresholdMb=390 lineMb=780 swapUsedPct=60 systemLow=no trimLevel=0", lines.last())
        // Said once, and a run with nothing held back says nothing more.
        log.closing(5_000_000)
        assertEquals(2, lines.count { it.startsWith("uploads:") })
    }

    @Test
    fun theUploadLimitLineCarriesOnlyWordsAndNumbersAndNothingWithoutMemoryNumbers() {
        val log = run()
        val notes = log.notes { null }
        notes.planned(1, 1, 3)
        lines.clear()
        notes.uploadsLimit(1, 3)
        assertEquals(listOf("uploads: limit=1 of 3"), lines)
        for (line in lines) assertTrue(line, Regex("""[a-z]+: [A-Za-z0-9_=/.:, ]+""").matches(line))
    }

    @Test
    fun theLastReasonThePacerGaveIsKeptForTheClosingLine() {
        val log = run()
        assertEquals(null, log.lastPause)
        log.paused(Reason.THERMAL, held = false)
        assertEquals(Reason.THERMAL, log.lastPause)
        log.paused(null, held = false)
        assertEquals("a Stop after a pause is a Stop", null, log.lastPause)
    }

    @Test
    fun theClosingNumbersAreTheTimeTheBytesAndTheAverageSpeedOfTheWholeRun() {
        val log = run()
        now += 2 * 3_600_000L + 13 * 60_000L
        // 76 GB in 2 h 13 min is 9.5 MB/s.
        assertEquals("elapsed=7980s mb=76000 avg=9.5MB/s", log.closing(76_000_000_000))
        assertEquals("elapsed=7980s mb=0 avg=0.0MB/s", log.closing(0))
        // A run that has not taken a second does not divide by it.
        val quick = run()
        assertEquals("elapsed=0s mb=5 avg=0.0MB/s", quick.closing(5_000_000))
    }

    @Test
    fun noLineCarriesAnythingButWordsNumbersAndTheKeysOfTheLine() {
        val log = run(memory = "availMb=900 thresholdMb=500 lineMb=1000 swapUsedPct=93 systemLow=no")
        log.planned(3, 4_000_000, 2)
        log.fileEnded(1, bigSize, 100, BackupRunNotes.FILE_COPIED)
        log.paused(Reason.LOW_MEMORY, false)
        now += 60_000
        log.heartbeat(1, 3, 1_000_000, 1)
        lines += "ended: " + log.closing(1_000_000)
        for (line in lines) assertTrue(line, Regex("""[a-z]+: [A-Za-z0-9_=/.:, ]+""").matches(line))
    }

    @Test
    fun aFileOfThirtySecondsGetsALineAndOneOfTwentyNineDoesNot() {
        val log = run()
        log.fileEnded(1, 5_000_000, BackupRunLog.SLOW_SECONDS - 1, BackupRunNotes.FILE_COPIED)
        assertEquals("a small file that took 29 s is only counted", emptyList<String>(), lines)
        log.fileEnded(2, 5_000_000, BackupRunLog.SLOW_SECONDS, BackupRunNotes.FILE_COPIED)
        assertEquals(listOf("file: id=2 size=small mb=5 seconds=30 outcome=copied"), lines)
    }

    @Test
    fun theTimeSpentPlanningIsNotInTheFirstSpeed() {
        val log = run()
        // The bucket's index took twenty minutes to read before the plan was made.
        now += 20 * 60_000L
        log.planned(100, 10_000_000_000, 3)
        lines.clear()
        now += 60_000
        log.heartbeat(done = 7, total = 100, bytesDone = 600_000_000, inFlight = 3)
        assertEquals(listOf("heartbeat: done=7/100 mb=600/10000 avg=10.0MB/s inflight=3 small=0 big=0"), lines)
        // The run's own elapsed time still counts from when it began.
        assertTrue(log.closing(600_000_000), log.closing(600_000_000).startsWith("elapsed=1260s"))
    }

    @Test
    fun aPauseTheSystemAskedForSaysSoAndAnyOtherStopStaysAStop() {
        run(systemStop = WorkInfo.STOP_REASON_TIMEOUT).paused(null, held = false)
        run(systemStop = WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY).paused(null, held = false)
        // The Vault hold and the phone's own reasons come first, whatever the system says.
        run(systemStop = WorkInfo.STOP_REASON_TIMEOUT).paused(null, held = true)
        run(systemStop = WorkInfo.STOP_REASON_TIMEOUT).paused(Reason.THERMAL, held = false)
        run(systemStop = null).paused(null, held = false)
        assertEquals(
            listOf(
                "pause: why=time_limit systemStop=timeout",
                "pause: why=network_lost systemStop=connectivity",
                "pause: why=vault_hold",
                "pause: why=heat detail=thermal",
                "pause: why=stop",
            ),
            lines,
        )
    }
}
