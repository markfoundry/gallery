package com.markfoundry.gallery.backup

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the app wires the run's notes (docs/CLOUD_BACKUP.md 13.15): read from the worker and the pass, which need Android to run. */
class BackupNotesWiringTest {
    private fun source(name: String) = File("src/main/kotlin/com/markfoundry/gallery/backup/$name").readText()

    @Test
    fun theWorkerGivesTheRunItsLogAndClosesWithWhyHowLongAndHowFast() {
        val worker = source("BackupWorker.kt")
        assertTrue(worker.contains("val runLog = BackupRunLog("))
        assertTrue("the engine tells the log what it does, and the log says the pacer's own reason for a pause", worker.contains("notes = runLog.notes { pacing.deferredFor },"))
        assertTrue("the closing line keeps its counts and adds the reason and the numbers", worker.contains("remaining ${'$'}{result.remaining}, why=${'$'}why${'$'}systemStop, ${'$'}{runLog.closing(result.bytes)}"))
        assertTrue("the reason is the pacer's, else WorkManager's, else a Stop", worker.contains("BackupWhy.ending(result.end, runLog.lastPause, stoppedBy, byUser = changed || (result.end == BackupEnd.Stopped && host.cancelledByUser()))"))
    }

    @Test
    fun aRunTheBudgetDefersBeforeItStartsSaysWhyToo() {
        val pass = source("BackupPass.kt")
        assertTrue(pass.contains("if (deferred) Log.i(tag, \"deferred: nothing was started, ${'$'}{BackupWhy.pauseText(it.deferredFor, held = false, memory = Perf::memoryNumbers)}\")"))
    }
}
