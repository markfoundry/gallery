package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one place that builds a run's pieces (it needs a Context, so it is read, not run) wires what the unit tests of the pieces rely on. */
class CloudSessionWiringTest {
    private val session = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second)

    @Test
    fun theStateAndTheJournalOfARunAreStampedForItsKeyAndPlace() {
        assertTrue("the stamp is made from the destination's ledger id", session.contains("keys.stamp(BackupTargetIds.cloud(config.host, config.bucket, config.prefix))"))
        assertTrue("the state file is read and written for it", session.contains("CloudStores.state(app, stamp)"))
        assertTrue("and so is the journal", session.contains("stamp = stamp"))
    }

    @Test
    fun theSavedMasterKeyIsZeroedOnceTheRunHoldsItsOwnCopy() {
        assertTrue(session.contains("CloudKeys(secrets.master)\n        secrets.master.fill(0)"))
    }

    @Test
    fun theWorkerReleasesTheTargetsKeysHoweverTheRunEnds() {
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        assertTrue(worker.contains("is CloudSession.Made.Ready -> made.target.also { keyed = it }"))
        val finallyBlock = worker.substringAfter("runBackup()\n        } finally {").substringBefore("}")
        assertTrue("released in the finally of doWork", finallyBlock.contains("keyed?.release()"))
    }

    @Test
    fun forgettingABucketAlsoClearsTheLedgerRowsOfItsTarget() {
        assertTrue(session.contains("targetId?.let { forgetLedger(context, it) }"))
        assertTrue(session.contains("BackupStores.ledger(context.applicationContext).clear(targetId)"))
        val entry = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue("the page passes the target it is forgetting", entry.contains("CloudStores.forget(context, cloudTarget)"))
    }
}
