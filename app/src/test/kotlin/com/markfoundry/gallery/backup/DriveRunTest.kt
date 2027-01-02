package com.markfoundry.gallery.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.FileBackupTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.cloud.engine.DriveBackup
import com.markfoundry.sealedbucket.domain.BackupArrangement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A drive's run as the worker starts it: inside the app's half of the run flag, with the engine taking the other. */
class DriveRunTest {
    @get:Rule val tmp = TemporaryFolder()

    private val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)

    private fun run() = DriveBackup({ FileBackupTarget(tmp.root) }, AppLog).run(emptyList(), BackupControl(), MemoryLedger(), MemoryPhone(), BackupArrangement.BY_DATE)

    @Test
    fun theHostsHalfOfTheFlagLeavesTheEngineItsOwnAndAHeldFlagIsNoEnding() {
        val flag = BackupRunning.global
        assertTrue(flag.tryEnterHost())
        try {
            assertNotNull("the worker holds its half and the run goes", run())
        } finally {
            flag.exit()
        }
        assertTrue(flag.tryEnter())
        try {
            assertNull("a run is inside: no result, so nothing to save or say", run())
        } finally {
            flag.exit()
        }
    }

    @Test
    fun theWorkerRunsAgainAfterAHeldFlagAndLooksAtTheDriveOnlyWhenAsked() {
        assertTrue("the one way in, for a drive and a bucket", "private fun entered(): Boolean = BackupRunning.global.tryEnterHost()" in worker)
        assertTrue(worker.substringAfter("val result = made ?: run {").substringBefore("}").contains("return RunNext.AGAIN"))
        // The look is made inside the question, never before it: one that throws there must not lose the run's ending.
        assertEquals(1, Regex("""\.look\(\)""").findAll(worker).count())
        assertTrue("{ row -> (look ?: onDrive!!.look().also { look = it }).isThere(row) }" in worker)
        assertTrue(worker.substringAfter("onDrive!!.look()").substringBefore("val changed").contains("look?.close()"))
    }
}
