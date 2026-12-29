package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun forgettingABucketClearsTheLedgerFirstSoAFullPhoneLeavesTheKeyWhereItWasAndTheWordsSayWhy() {
        val forget = session.substringAfter("fun forgetNow(context: Context, targetId: String?): ForgetEnd {").substringBefore("\n    }\n")
        assertTrue("the one step that can fail goes first", forget.indexOf("BackupStores.ledger(app).clear(it)") in 0 until forget.indexOf("secrets(app).clear()"))
        assertTrue(forget.contains("catch (e: LedgerFull)") && forget.contains("return ForgetEnd.NO_ROOM"))
        assertTrue(session.contains("fun forget(context: Context, targetId: String?): Boolean = forgetNow(context, targetId) == ForgetEnd.DONE"))
        val entry = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue("the Stop using flow keeps the choices when nothing was forgotten", entry.contains("if (!forgotten) {") && entry.contains("CloudText.COULD_NOT_FORGET"))
    }

    @Test
    fun choosingADriveWhileABucketIsTheDestinationIsRefusedBeforeAnythingChangesAndNeverForgetsTheKey() {
        val entry = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        val pick = entry.substringAfter("val chosen = uri.toString()").substringBefore("BackupOutcomes.consumed(context)")
        val refusal = pick.indexOf("if (store.flow.value.needsStopUsingBeforeADrive) {")
        assertTrue("it asks the configuration", refusal >= 0)
        assertTrue("and refuses before it takes a grant, ends work or changes the choice", refusal < pick.indexOf("SafGrants.take(") && refusal < pick.indexOf("stopAndWait") && refusal < pick.indexOf("withDestination"))
        assertTrue(pick.substring(refusal).take(200).contains("CloudText.STOP_USING_FIRST"))
        assertFalse("the key and the code are only ever removed by Stop using, after its confirmation", pick.contains("CloudStores.forget") || pick.contains("CloudConfig()"))
        assertTrue(
            "Change does not turn \"Only while charging\" back on, nor the saved copies' cap back to its default, nor \"Skip files already backed up\" back on",
            session.contains("config(app).update { done.copy(chargingOnly = it.chargingOnly, savedCapBytes = it.savedCapBytes, skipDuplicates = it.skipDuplicates) }"),
        )
    }

    @Test
    fun aRunReadsWhatTheBucketHoldsOnlyWithTheSwitchOnOverASessionOfItsOwnThatStopsWithTheRun() {
        assertTrue("off: no list is read and nothing is hashed", session.contains("contents = if (config.skipDuplicates) contentsFor(app, config, secrets, keys, stamp, consent, stop) else null"))
        val made = session.substringAfter("private fun contentsFor(").substringBefore("\n    }\n")
        assertTrue("its requests stop with the run's", made.contains("{ s() || stop() }"))
        assertTrue("its own copies of the key and the code, which it wipes", made.contains("CloudKeys(master)") && made.contains("master.fill(0)") && made.contains("code = secrets.code.copy()"))
        assertTrue("the library's saved list, so only new parts of the list are fetched", made.contains("SegmentCache(File(app.noBackupFilesDir, SegmentCache.ROOT), stamp, AppLog)"))
        val target = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/BucketBackupTarget.kt" }.second)
        assertTrue("released with the target however the run ends", target.substringAfter("override fun release() {").substringBefore("}").contains("contents?.close()"))
    }

    @Test
    fun aRunThatCannotMakeAClientWipesTheKeyAndTheCodeItLoaded() {
        val master = ByteArray(32) { (it + 1).toByte() }
        val code = CloudCode.generate()
        val saved = CloudSecrets.Saved("id", "secret", code, master, "cloud:x/y/")
        val bad = com.markfoundry.gallery.domain.CloudConfig(com.markfoundry.gallery.domain.CloudProvider.CUSTOM, "not a host", "us-east-1", "bkt", "")
        assertNull("no policy for that host", CloudSession.clientFor(bad, saved, { _, _ -> true }, { false }))
        assertTrue("the key is zeroed", master.all { it == 0.toByte() })
        assertTrue("and so is the code", CoreKit.codeBytes(code).all { it == 0.toByte() })
        // One that can be made leaves them alone: the caller still needs them.
        val master2 = ByteArray(32) { (it + 1).toByte() }
        val code2 = CloudCode.generate()
        val good = com.markfoundry.gallery.domain.CloudConfig(com.markfoundry.gallery.domain.CloudProvider.B2, "s3.us-west-004.backblazeb2.com", "us-west-004", "bkt", "")
        assertNotNull(CloudSession.clientFor(good, CloudSecrets.Saved("id", "secret", code2, master2, "cloud:x/y/"), { _, _ -> true }, { false }))
        assertTrue(master2.any { it != 0.toByte() } && CoreKit.codeBytes(code2).any { it != 0.toByte() })
    }

    @Test
    fun forgettingABucketAlsoClearsTheLedgerRowsOfItsTarget() {
        assertTrue(session.contains("targetId?.let { BackupStores.ledger(app).clear(it) }"))
        assertTrue(session.contains("BackupStores.ledger(context.applicationContext).clear(targetId)"))
        val entry = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue("the page passes the target it is forgetting", entry.contains("CloudStores.forget(context, cloudTarget)") || entry.contains("CloudStores.forgetNow(context, cloudTarget)"))
    }
}
