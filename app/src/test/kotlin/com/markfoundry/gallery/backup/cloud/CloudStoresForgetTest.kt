package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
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
    fun forgettingStopsTheRestoreBeforeTheLedgerRowsGo() {
        val forget = body("fun forget(context: Context, targetId: String?)")
        val stop = forget.indexOf("RestoreScheduler.stopAndWait(context.applicationContext)")
        assertTrue("a restore writes this destination's ledger rows: it stops first", stop >= 0 && stop < forget.indexOf("forgetLedger(context, it)"))
        assertTrue(forget.indexOf("secrets(context).clear()") < forget.indexOf("forgetLocal(context)"))
    }

    @Test
    fun clearingTheLedgerStopsTheRestoreFirstWhoeverAsks() {
        // The setup of a new destination clears the rows through here too (CloudSetupPage), before its own forgetLocal.
        val ledger = body("fun forgetLedger(context: Context, targetId: String)")
        val stop = ledger.indexOf("RestoreScheduler.stopAndWait(context.applicationContext)")
        assertTrue(stop >= 0 && stop < ledger.indexOf(".clear(targetId)"))
    }

    @Test
    fun theLocalFilesGoInTheDesignsOrder() {
        val local = body("fun forgetLocal(context: Context)")
        val order = listOf(
            "RestoreScheduler.stopAndWait(app)",
            "File(app.noBackupFilesDir, LIBRARY_DIR).deleteRecursively()",
            "RestoreScheduler.forgetQueue(RestoreScheduler.queueFile(app), AndroidRestorePhone(app))",
            "CloudCaches.forget(app)",
            "journal(context).delete()",
        )
        val at = order.map { local.indexOf(it) }
        assertTrue("each is there: ${order.zip(at)}", at.all { it >= 0 })
        assertTrue("in order: ${order.zip(at)}", at.zipWithNext().all { (a, b) -> a < b })
        // The hidden rows go only through the phone port, which deletes a row only when it is this app's own and still hidden.
        assertFalse(local.contains("contentResolver") || local.contains(".delete(Uri"))
        assertTrue(stores.contains("const val LIBRARY_DIR = \"cloud-library\""))
    }
}
