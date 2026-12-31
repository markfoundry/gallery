package com.markfoundry.gallery.backup

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What keeps a backup run from ending for good without a word: a restore in its way, a library that does not answer, an error nobody expected. */
class RunGuardTest {
    private val now = 1_800_000_000_000L

    // ---- a restore holds the run flag

    @Test
    fun workThatFindsARestoreInItsWayIsRunAgainAndASecondBackupRunEndsAtOnce() {
        assertEquals("a restore: the backup waits for it", RunNext.AGAIN, RunGuard.whenBusy(restoreActive = true))
        assertEquals("another backup run: this one has nothing to do", RunNext.DONE, RunGuard.whenBusy(restoreActive = false))
        // Work that carries files of its own (a run for chosen files) is never dropped because another run is going: its files are in no other run.
        assertEquals(RunNext.AGAIN, RunGuard.whenBusy(restoreActive = false, ownFiles = true))
        assertEquals(RunNext.AGAIN, RunGuard.whenBusy(restoreActive = true, ownFiles = true))
    }

    // ---- the library does not answer

    @Test
    fun aLibraryThatDoesNotAnswerIsTriedAgainWhateverTheSliceNumber() {
        // The count is the run's own: a long backup in its fortieth slice gets the same tries as a new one.
        var s = BackupWatchState()
        repeat(RunGuard.MAX_LIBRARY_FAILS) { i ->
            val step = RunGuard.libraryFailed(s)
            assertEquals("failure ${i + 1}", RunNext.AGAIN, step.next)
            assertFalse(step.gaveUp)
            assertEquals(i + 1, step.state.libraryFails)
            s = step.state
        }
        val last = RunGuard.libraryFailed(s)
        assertEquals("one more in a row ends it", RunNext.DONE, last.next)
        assertTrue(last.gaveUp)
        assertEquals("and the next start begins its own count", 0, last.state.libraryFails)
    }

    @Test
    fun aReadThatWorksEndsTheCount() {
        val failedTwice = BackupWatchState(libraryFails = 2, lastAutoStartMs = 5)
        assertEquals(failedTwice.copy(libraryFails = 0), RunGuard.libraryRead(failedTwice))
        val clean = BackupWatchState(lastAutoStartMs = 5)
        assertTrue("nothing to write when nothing was counted", RunGuard.libraryRead(clean) === clean)
    }

    // ---- an error nobody expected

    @Test
    fun anErrorIsRunAgainThreeTimesAndThenLeftToTheNextStart() {
        var s = BackupWatchState()
        repeat(RunGuard.MAX_ERRORS - 1) { i ->
            val step = RunGuard.failed(s, now + i)
            assertEquals("error ${i + 1}", RunNext.AGAIN, step.next)
            assertFalse(step.gaveUp)
            assertEquals(i + 1, step.state.errors)
            assertEquals("the page can say it", now + i, step.state.errorAtMs)
            s = step.state
        }
        val last = RunGuard.failed(s, now + 9)
        assertEquals("the third in a row is not asked for again: a run that can only crash must not spin", RunNext.DONE, last.next)
        assertTrue(last.gaveUp)
        assertEquals("the next start (a press, the automatic look) has its own tries", 0, last.state.errors)
        assertEquals(now + 9, last.state.errorAtMs)
    }

    @Test
    fun aRunThatEndsItsOwnWayForgetsTheError() {
        val s = BackupWatchState(errors = 2, errorAtMs = now, lastCopiedAtMs = 3)
        assertEquals(s.copy(errors = 0, errorAtMs = 0), RunGuard.ended(s))
        val clean = BackupWatchState(lastCopiedAtMs = 3)
        assertTrue(RunGuard.ended(clean) === clean)
    }

    // ---- the run uses them

    private val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
    private val guarded = worker.substringAfter("suspend fun guarded(): RunNext {").substringBefore("private suspend fun runBackup(): RunNext {")

    @Test
    fun theRunAsksWhoHoldsTheFlagAndCatchesWhatGetsOut() {
        assertTrue(guarded.contains("return RunGuard.whenBusy(restoreActive = RestoreScheduler.active(app), ownFiles = host.keepsAsking || host.selected != null, behindSelection = host.selected == null && BackupScheduler.selectionRunning(app))"))
        assertTrue("a cancel is never swallowed", guarded.indexOf("catch (e: CancellationException)") in 0 until guarded.indexOf("catch (e: Exception)"))
        assertEquals("only the cancel goes on up", 1, Regex("""\bthrow e\b""").findAll(guarded).count())
        assertEquals("an exception and memory that ran out both end as an error that is told", 2, guarded.split("return crashed(e.javaClass.simpleName)").size - 1)
        assertTrue("memory that ran out is an error like another", guarded.contains("catch (e: OutOfMemoryError)"))
        val crashed = worker.substringAfter("private fun crashed(").substringBefore("private suspend fun runBackup(): RunNext {")
        assertTrue(crashed.contains("RunGuard.failed("))
        assertTrue("told when no screen shows", crashed.contains("BackupTell.tell(app, BackupAlerts.error(done.gaveUp)"))
        assertTrue("the log names the reason and the kind, never the error's own text", crashed.contains("why=\${BackupWhy.ERROR} kind=\$kind"))
        assertFalse(crashed.contains(".message"))
        assertTrue("the keys are released and the flag given back whatever happened", guarded.contains("keyed?.release()") && guarded.contains("BackupRunning.global.exit()"))
    }

    @Test
    fun theLibrarysTriesAreTheRunsOwnCount() {
        val run = worker.substringAfter("private suspend fun runBackup(): RunNext {").substringBefore("internal object SliceEnd")
        assertFalse("WorkManager's attempt count grows with every slice and says nothing of the library", run.contains("host.attempt"))
        assertTrue(run.contains("RunGuard.libraryFailed("))
        assertTrue(run.contains("RunGuard.libraryRead("))
        assertTrue("a run that ended its own way forgets an earlier error", run.contains("RunGuard.ended("))
        // One value says whether the run is for the whole library; a run for a few chosen files reads false there and then leaves the
        // library's error line, its notice and its watch alone (docs/BACKUP_UNATTENDED.md section 11).
        assertTrue(run.contains("val wholePlan = picked == null"))
        assertTrue(run.contains("if (wholePlan && watch.flow.value.let { it.errors != 0 || it.errorAtMs != 0L }) watch.update { RunGuard.ended(it) }"))
        assertTrue(run.contains("BackupTell.ended(app, result, cloud != null, wholePlan, leftOut)"))
        assertTrue(run.contains("BackupTruth.afterRun(it, result.copied, nothingLeft, System.currentTimeMillis(), wholePlan)"))
    }

    @Test
    fun theRunSaysInTheLogWhatItCannotSee() {
        val run = worker.substringAfter("private suspend fun runBackup(): RunNext {").substringBefore("internal object SliceEnd")
        assertTrue(run.contains("only some photos and videos can be seen, those are backed up"))
        assertTrue(run.contains("the Photo locations permission is missing, copies are stored without their place"))
    }
}
