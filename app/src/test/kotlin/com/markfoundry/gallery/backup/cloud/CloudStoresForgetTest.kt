package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stop using and a new destination (design 4): the restore is stopped through its counted gate and waited for first, then the library's list, the
 * restore's queue (its hidden rows through the guarded phone port, then the file) and both cache folders, then what v1 removes. The calls need a
 * phone, so their order is read from the source.
 */
class CloudStoresForgetTest {
    private val stores by lazy { SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second) }

    private fun body(signature: String): String {
        val at = stores.indexOf(signature)
        assertTrue(signature, at >= 0)
        val open = stores.indexOf('{', stores.indexOf(')', at))
        return stores.substring(at, SourceScan.close(stores, open) + 1)
    }

    @Test
    fun forgettingStopsTheRestoreOnceAndRefusesWhenItDidNotStop() {
        val forget = body("fun forgetNow(context: Context, targetId: String?)")
        val stop = forget.indexOf("if (!RestoreScheduler.stopAndWait(app)) return ForgetEnd.RESTORE_RUNNING")
        assertTrue("a restore writes this destination's ledger rows: it stops first, and one that did not stop forgets nothing", stop >= 0 && stop < forget.indexOf("BackupStores.ledger(app).clear(it)"))
        assertTrue(forget.indexOf("BackupStores.ledger(app).clear(it)") < forget.indexOf("secrets(app).clear()"))
        assertTrue(forget.indexOf("secrets(app).clear()") < forget.indexOf("clearLocal(app)"))
        // Stopped once: the local files that follow ask nothing again (each ask could wait 30 s).
        assertEquals(1, Regex("""stopAndWait\(""").findAll(forget).count())
        assertFalse(body("private fun clearLocal(app: Context)").contains("stopAndWait"))
        assertTrue(body("fun forget(context: Context, targetId: String?)").contains("forgetNow(context, targetId) == ForgetEnd.DONE"))
    }

    @Test
    fun clearingTheLedgerStopsTheRestoreFirstWhoeverAsks() {
        // The setup of a new destination clears the rows through here too (CloudSetupPage), before its point of no return: a restore that did
        // not stop makes it keep nothing.
        val ledger = body("fun forgetLedger(context: Context, targetId: String)")
        val stop = ledger.indexOf("if (!RestoreScheduler.stopAndWait(context.applicationContext)) throw RestoreDidNotStop()")
        assertTrue(stop >= 0 && stop < ledger.indexOf(".clear(targetId)"))
    }

    @Test
    fun theLocalFilesGoInTheDesignsOrder() {
        val stop = body("fun forgetLocal(context: Context)")
        assertTrue(stop.indexOf("RestoreScheduler.stopAndWait(app)") in 0 until stop.indexOf("clearLocal(app)"))
        val local = body("private fun clearLocal(app: Context)")
        val order = listOf(
            "File(app.noBackupFilesDir, LIBRARY_DIR).deleteRecursively()",
            "RestoreScheduler.forgetQueue(RestoreScheduler.queueFile(app), AndroidRestorePhone(app))",
            "CloudCaches.forget(app)",
            "journal(app).delete()",
        )
        val at = order.map { local.indexOf(it) }
        assertTrue("each is there: ${order.zip(at)}", at.all { it >= 0 })
        assertTrue("in order: ${order.zip(at)}", at.zipWithNext().all { (a, b) -> a < b })
        // The hidden rows go only through the phone port, which deletes a row only when it is this app's own and still hidden.
        assertFalse(local.contains("contentResolver") || local.contains(".delete(Uri"))
        assertTrue(stores.contains("const val LIBRARY_DIR = \"cloud-library\""))
    }

    /** The share site and the list of links (docs/WEB_SHARING.md section 7) are the destination's: they go with Stop using and with a new destination. */
    @Test
    fun theShareSiteAndTheListOfLinksGoWithTheDestination() {
        assertTrue(body("private fun clearLocal(app: Context)").contains("ShareStores.forget(app)"))
        val share = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/ShareStores.kt" }.second)
        val forget = share.substring(share.indexOf("fun forget(context: Context)")).let { it.substring(0, SourceScan.close(it, it.indexOf('{')) + 1) }
        for (step in listOf("site(context).clear()", "list.delete()", "File(list.parentFile, list.name + \".tmp\").delete()")) assertTrue(step, forget.contains(step))
        assertTrue(share.contains("File(context.applicationContext.noBackupFilesDir, ShareList.FILE)"))
        assertTrue(share.contains("File(context.applicationContext.noBackupFilesDir, ShareSiteStore.FILE)"))
    }
}
