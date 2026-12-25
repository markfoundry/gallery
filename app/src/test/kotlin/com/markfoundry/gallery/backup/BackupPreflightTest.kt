package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.vault.FakeLibrary
import com.markfoundry.gallery.vault.ImportCandidate
import com.markfoundry.gallery.vault.TestEnv
import com.markfoundry.gallery.vault.UnlockResult
import com.markfoundry.gallery.vault.bytesOf
import com.markfoundry.gallery.vault.created
import com.markfoundry.gallery.vault.vault
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A cancelled "move the originals to Trash" dialog leaves photos that are in the Vault, encrypted, and also still in
 * the library in the clear. A backup must not copy those. The Vault's own import journal is the evidence, made here by
 * the real Vault, not by a stand-in.
 */
class BackupPreflightTest {
    private val envs = mutableListOf<TestEnv>()

    @After
    fun tearDown() = envs.forEach { it.cleanup() }

    private val config = BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/1234-ABCD%3A")
    private val library = (1L..3L).map { testItem(it, name = "IMG_$it.jpg") }

    private class Case(val env: TestEnv, val lib: FakeLibrary, val picks: List<ImportCandidate>)

    private fun case(): Case {
        val env = TestEnv().also(envs::add)
        val lib = FakeLibrary()
        val picks = (1L..3L).map { lib.add(it, bytesOf(2_000, it.toInt())) }
        return Case(env, lib, picks)
    }

    @Test
    fun noJournalMeansTheBackupGoesAhead() {
        val c = case()
        val (vault, _) = c.env.created()
        val sources = BackupPreflight.sources(config, library, vault.dir)
        assertNotNull(sources)
        assertEquals(listOf(1L, 2L, 3L), sources!!.map { it.mediaId }.sorted())
    }

    @Test
    fun aCancelledTrashDialogHoldsTheBackupWhileTheVaultIsOpenAndAfterItLocks() = runBlocking {
        val c = case()
        val (vault, _) = c.env.created()
        c.lib.refuseTrash = true
        val result = vault.importer(c.lib, c.lib) { Long.MAX_VALUE }.start(c.picks)
        assertEquals(3, result.awaitingTrash)
        assertTrue(VaultImportHold.isOpen(vault.dir))
        assertNull("the originals are in the library, in the clear: nothing is backed up", BackupPreflight.sources(config, library, vault.dir))

        // The worker runs with the Vault locked, in another process start: the journal needs no key to be seen.
        val locked = c.env.vault()
        assertTrue(VaultImportHold.isOpen(locked.dir))
        assertNull(BackupPreflight.sources(config, library, locked.dir))

        // Opened again, the import is finished: the originals go to Trash and the backup is free to run.
        assertEquals(UnlockResult.Opened, locked.unlockWithPin("135790"))
        c.lib.refuseTrash = false
        locked.importer(c.lib, c.lib) { Long.MAX_VALUE }.resume()
        assertFalse(File(locked.dir, "import.journal").exists())
        assertNotNull(BackupPreflight.sources(config, library, locked.dir))
    }

    @Test
    fun leavingTheUnfinishedItemsAloneFreesTheBackupToo() = runBlocking {
        val c = case()
        val (vault, _) = c.env.created()
        c.lib.refuseTrash = true
        vault.importer(c.lib, c.lib) { Long.MAX_VALUE }.start(c.picks)
        assertTrue(VaultImportHold.isOpen(vault.dir))
        vault.importer(c.lib, c.lib) { Long.MAX_VALUE }.abandon()
        assertFalse(VaultImportHold.isOpen(vault.dir))
        assertNotNull(BackupPreflight.sources(config, library, vault.dir))
    }

    @Test
    fun theHoldNamesTheFileTheVaultReallyWrites() = runBlocking {
        val c = case()
        val (vault, _) = c.env.created()
        c.lib.refuseTrash = true
        vault.importer(c.lib, c.lib) { Long.MAX_VALUE }.start(c.picks)
        assertEquals(listOf(VaultImportHold.JOURNAL), vault.dir.list()!!.filter { it.endsWith(".journal") })
    }

    @Test
    fun theStatusAndTheAutoStartAskTheSameQuestionAsTheRun() = runBlocking {
        val c = case()
        val (vault, _) = c.env.created()
        c.lib.refuseTrash = true
        vault.importer(c.lib, c.lib) { Long.MAX_VALUE }.start(c.picks)
        val overview = BackupStatus.overview(config, library, emptyMap(), null, held = VaultImportHold.isOpen(vault.dir))
        assertTrue(overview.heldByVault)
        assertEquals("a held backup counts nothing as waiting", 0, overview.pending)
        assertFalse(BackupAutoRule.shouldStart(reachable = true, canWrite = true, pending = overview.pending + 3, running = false, held = overview.heldByVault))
    }

    @Test
    fun theWatcherLooksAtTheFileAtMostOncePerInterval() {
        var looks = 0
        var clock = 0L
        val watcher = VaultImportHold.watcher(everyMs = 1_000, now = { clock }) { looks++; false }
        repeat(50) { watcher() }
        assertEquals(1, looks)
        clock = 1_001
        watcher()
        assertEquals(2, looks)
    }

    @Test
    fun theWatcherSaysYesAsSoonAsTheFileAppears() {
        var present = false
        var clock = 0L
        val watcher = VaultImportHold.watcher(everyMs = 1_000, now = { clock }) { present }
        assertFalse(watcher())
        present = true
        clock = 1_500
        assertTrue(watcher())
        present = false
        clock = 1_600
        assertTrue("it stays held until the next look", watcher())
        clock = 2_600
        assertFalse(watcher())
    }
}
