package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stop using and a new destination (design 4): the restore is stopped through its counted gate and waited for first, then the ledger's rows (the
 * app's), then the keys and what else the destination keeps, through the package's repository (`RepositoryForgetTest` reads the files gone): the
 * library's list, the restore's queue (its hidden rows through the guarded phone port, then the file), the caches, the links, the journal and the
 * state. The calls need a phone, so their order is read from the source; every needle is counted.
 */
class CloudStoresForgetTest {
    private fun source(path: String) = SourceScan.code(SourceScan.files().first { it.first == path }.second)

    private val stores by lazy { source("backup/cloud/CloudStores.kt") }
    private val repository by lazy { source("backup/cloud/Repository.kt") }

    private fun body(text: String, signature: String): String {
        val at = text.indexOf(signature)
        assertTrue(signature, at >= 0)
        val open = text.indexOf('{', SourceScan.close(text, text.indexOf('(', at)))
        return text.substring(at, SourceScan.close(text, open) + 1)
    }

    private fun body(signature: String) = body(stores, signature)

    private fun count(text: String, needle: String) = Regex(Regex.escape(needle)).findAll(text).count()

    /** Each of [order] once in [text], in that order. */
    private fun assertInOrder(text: String, order: List<String>) {
        assertEquals("each once: $order", order.map { 1 }, order.map { count(text, it) })
        val at = order.map { text.indexOf(it) }
        assertTrue("in order: ${order.zip(at)}", at.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun forgettingStopsTheRestoreOnceAndRefusesWhenItDidNotStop() {
        val forget = body("fun forgetNow(context: Context, targetId: String?)")
        // A restore writes this destination's ledger rows: it stops first, and one that did not stop forgets nothing. The keys go after the rows.
        assertInOrder(
            forget,
            listOf(
                // Nothing at all while the format layer cannot read the key: it would only look lost.
                "if (!CloudSession.phoneRepository(app).canForgetKeys()) return ForgetEnd.UNAVAILABLE",
                "if (!RestoreScheduler.stopAndWait(app)) return ForgetEnd.RESTORE_RUNNING",
                "BackupStores.ledger(app).clear(it)",
                "if (!CloudSession.phoneRepository(app).forgetKeys()) return ForgetEnd.KEY_STAYED",
                "clearLocal(app)",
            ),
        )
        // Stopped once: the local files that follow ask nothing again (each ask could wait 30 s).
        assertEquals(1, Regex("""stopAndWait\(""").findAll(forget).count())
        assertFalse(body("private fun clearLocal(app: Context)").contains("stopAndWait"))
        assertTrue(body("fun forget(context: Context, targetId: String?)").contains("forgetNow(context, targetId) == ForgetEnd.DONE"))
        assertEquals("the keys are the secrets file", 1, count(repository, "private fun secretsFile() = File(host.keep, RepoFiles.SECRETS)"))
        assertEquals(1, count(repository, "CloudSecrets(secretsFile(), host.wrap).clear()"))
    }

    /** The setup page's Stop using: the question is asked again after every wait, with nothing between it and the key's removal. */
    @Test
    fun aKeyLeftWithNoDestinationIsLookedAtAgainRightBeforeItGoes() {
        val forget = body("fun forgetLeftKey(context: Context, stillAsked: () -> Boolean): ForgetEnd")
        assertInOrder(
            forget,
            listOf(
                "if (!CloudSession.phoneRepository(app).canForgetKeys()) return ForgetEnd.UNAVAILABLE",
                "if (!RestoreScheduler.stopAndWait(app)) return ForgetEnd.RESTORE_RUNNING",
                "if (!CloudDeleteScheduler.stopAndHold(app)) return ForgetEnd.DELETE_RUNNING",
                "clearLocal(app)",
                "config(app).update { CloudConfig() }",
                "CloudDeleteScheduler.release()",
            ),
        )
        assertTrue(Regex("""if \(!stillAsked\(\)\) return ForgetEnd\.KEPT\s+if \(!CloudSession\.phoneRepository\(app\)\.forgetKeys\(\)\) return ForgetEnd\.KEY_STAYED""").containsMatchIn(forget))
        val page = source("ui/backup/CloudSetupPage.kt")
        assertEquals(1, count(page, "forgetKey = { stillAsked -> CloudStores.forgetLeftKey(context, stillAsked) }"))
        // Back waits for it: a setup begun beside it would be forgotten with the old key.
        assertTrue("Back is held first of all", Regex("""fun back\(\) \{\s*if \(stoppingUse\) return""").containsMatchIn(page))
        assertTrue(Regex("""stoppingUse = true\s+scope\.launch \{\s+val said = withContext\(Dispatchers\.IO\) \{ flow\.stopUsing\(key\) \}\s+stoppingUse = false""").containsMatchIn(page))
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
        assertInOrder(body("fun forgetLocal(context: Context)"), listOf("RestoreScheduler.stopAndWait(app)", "clearLocal(app)"))
        val local = body("private fun clearLocal(app: Context)")
        assertInOrder(local, listOf("CloudSession.phoneRepository(app).forgetLocal(AndroidRestorePhone(app))", "RestoreScheduler.refresh(app)"))
        // The hidden rows go only through the phone port, which deletes a row only when it is this app's own and still hidden.
        assertFalse(local.contains("contentResolver") || local.contains(".delete(Uri"))
        assertInOrder(
            body(repository, "private fun forgetLocalOnKotlin(phone: PhoneSide)"),
            listOf(
                "File(host.keep, RepoFiles.LIBRARY).deleteRecursively()",
                "forgetQueue(File(host.keep, RepoFiles.RESTORE_QUEUE), phone)",
                "caches.forget()",
                "ShareLinks(host, destination, load) { _, _, _ -> null }.forget()",
                "File(host.keep, RepoFiles.JOURNAL).delete()",
                "File(host.keep, RepoFiles.STATE).delete()",
                "File(host.keep, \"\${RepoFiles.STATE}.tmp\").delete()",
            ),
        )
        // With a network for the engine (the app's repository) the engine does all of the above; RepositoryForgetRustTest pins its order.
        // Before the first file goes and after the last, whatever engine is still at work writes nothing more.
        assertEquals(
            "{ shutStores() try { if (onEngine()) forgetLocalOnEngine(phone) else forgetLocalOnKotlin(phone) } finally { shutStores() } }",
            body(repository, "fun forgetLocal(phone: PhoneSide)").trim().replace(Regex("""\s+"""), " ").let { it.substring(it.indexOf('{')) },
        )
        assertInOrder(body(repository, "private fun shutStores()"), listOf("FolderStore.forget(host.keep)", "FolderStore.forget(host.cache)"))
        assertInOrder(
            body(repository, "private fun forgetLocalOnEngine(phone: PhoneSide)"),
            listOf("checkNotNull(engine).forgetLocal(it)", "caches.forget()", "ShareLinks(host, destination, load) { _, _, _ -> null }.forget()"),
        )
        assertTrue(stores.contains("const val LIBRARY_DIR = \"cloud-library\""))
    }

    /** The share site and the list of links (sealed-bucket/spec/WEB_SHARING.md section 7) are the destination's: they go with Stop using and with a new destination. */
    @Test
    fun theShareSiteAndTheListOfLinksGoWithTheDestination() {
        // The app's links are the phone's repository's: its no-backup folder (BackupExclusionTest) and its device key.
        val share = source("backup/cloud/ShareStores.kt")
        assertEquals(1, count(share, "fun links(context: Context): ShareLinks = CloudSession.phoneRepository(context).links(doors)"))
        // The library's Create link writes the list in the package, under the links' own folder and name: the app names no file of it.
        assertEquals(0, count(share, "ShareList.FILE"))
        assertEquals(1, count(source("backup/cloud/LibraryCaches.kt"), "ShareList(File(host.keep, RepoFiles.SHARES), keys, stamp)"))
        assertEquals(ShareList.FILE, CoreKit.localNames.getValue("SHARES"))
        // What goes is the package's to say (ShareLinksTest reads the files gone): the site with its temp file, the list and the list's temp file.
        val links = source("backup/cloud/ShareLinks.kt")
        val forget = body(links, "fun forget()")
        for (step in listOf("sites.clear()", "listFile.delete()", "File(host.keep, \"\${RepoFiles.SHARES}.tmp\").delete()")) assertEquals(step, 1, count(forget, step))
        assertEquals(1, count(links, "File(host.keep, RepoFiles.SHARES)"))
        assertEquals(1, count(links, "ShareSiteStore(File(host.keep, RepoFiles.SHARE_SITE), host.wrap)"))
    }
}
