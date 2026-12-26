package com.markfoundry.gallery.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultControllerTest {
    private val env = TestEnv()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
        env.cleanup()
    }

    private fun VaultController.await() = runBlocking { while (isBusy) kotlinx.coroutines.delay(5) }

    @Test
    fun importReportsProgressThenTheResult() {
        val (vault, _) = env.created()
        val c = VaultController(vault, scope)
        val lib = FakeLibrary()
        val picks = listOf(lib.add(1, bytesOf(2_000, 1)), lib.add(2, bytesOf(3_000, 2)))
        c.import(picks, lib, lib) { Long.MAX_VALUE }
        c.await()
        assertEquals(VaultController.Task.Imported(ImportResult(moved = 2)), c.task.value)
        c.dismissResult()
        assertEquals(VaultController.Task.Idle, c.task.value)
    }

    @Test
    fun theTrashStepHoldsTheAutoLockAndReleasesItAfter() {
        val (vault, _) = env.created()
        val c = VaultController(vault, scope)
        val lib = FakeLibrary()
        var heldDuringTrash = false
        val trasher = OriginalsTrasher { items ->
            heldDuringTrash = vault.autoLock.onBackground() == AutoLock.HOLD_GRACE_MS
            vault.autoLock.onForeground()
            lib.trash(items)
        }
        c.import(listOf(lib.add(1, bytesOf(100, 1))), lib, trasher) { Long.MAX_VALUE }
        c.await()
        assertTrue(heldDuringTrash)
        assertEquals(0, vault.autoLock.onBackground()) // released afterwards
    }

    @Test
    fun exportThenImportFileThroughTheController() {
        val (a, code) = env.created()
        val lib = FakeLibrary()
        val ca = VaultController(a, scope)
        ca.import(listOf(lib.add(1, bytesOf(5_000, 1))), lib, lib) { Long.MAX_VALUE }
        ca.await()
        val out = ByteArrayOutputStream()
        ca.export({ out }, { ByteArrayInputStream(out.toByteArray()) })
        ca.await()
        assertEquals(VaultController.Task.Exported(ExportOutcome.Saved(1, 5_000)), ca.task.value)

        val other = TestEnv()
        try {
            val (b, _) = other.created()
            val cb = VaultController(b, scope)
            cb.importFile({ ByteArrayInputStream(out.toByteArray()) }, ExportSecret.Recovery(code))
            cb.await()
            assertEquals(VaultController.Task.FileImported(FileImportResult.Imported(1, 0)), cb.task.value)
        } finally {
            other.cleanup()
        }
    }

    @Test
    fun aSecondTaskWhileOneRunsIsRefusedNotThrown() {
        val (vault, code) = env.created()
        val c = VaultController(vault, scope)
        val lib = FakeLibrary()
        c.import(listOf(lib.add(1, bytesOf(1_000, 1))), lib, lib) { Long.MAX_VALUE }
        c.await()
        val gate = java.util.concurrent.CountDownLatch(1)
        val slow = FakeLibrary().apply { onOpen = { _, _ -> gate.await() } }
        assertEquals(VaultController.Start.STARTED, c.import(listOf(slow.add(2, bytesOf(1_000, 2))), slow, slow) { Long.MAX_VALUE })
        try {
            val items = vault.store!!.items.value
            val writer = LibraryWriter { throw java.io.IOException("not reached") }
            assertEquals(VaultController.Start.BUSY, c.moveOut(items, writer))
            assertEquals(VaultController.Start.BUSY, c.copyOut(items, writer))
            assertEquals(VaultController.Start.BUSY, c.resumeImport(lib, lib) { Long.MAX_VALUE })
            assertEquals(VaultController.Start.BUSY, c.export({ ByteArrayOutputStream() }, { ByteArrayInputStream(ByteArray(0)) }))
            assertEquals(VaultController.Start.BUSY, c.importFile({ ByteArrayInputStream(ByteArray(0)) }, ExportSecret.Recovery(code)))
        } finally {
            gate.countDown()
        }
        c.await()
        assertEquals(VaultController.Task.Imported(ImportResult(moved = 1)), c.task.value) // the first task was not disturbed
    }

    @Test
    fun aTaskThatStartsJustAfterALockEndsWithAResultInsteadOfACrash() {
        val (vault, code) = env.created()
        val c = VaultController(vault, scope)
        vault.lock()
        c.export({ ByteArrayOutputStream() }, { ByteArrayInputStream(ByteArray(0)) })
        c.await()
        assertEquals(VaultController.Task.Exported(ExportOutcome.Failed("locked")), c.task.value)
        c.dismissResult()
        c.importFile({ ByteArrayInputStream(ByteArray(0)) }, ExportSecret.Recovery(code))
        c.await()
        assertEquals(VaultController.Task.FileImported(FileImportResult.Stopped(0)), c.task.value)
        c.dismissResult()
        val lib = FakeLibrary()
        c.import(listOf(lib.add(1, bytesOf(100, 1))), lib, lib) { Long.MAX_VALUE }
        c.await()
        assertEquals(VaultController.Task.Idle, c.task.value) // nothing started, nothing to report
        assertTrue(lib.inLibrary(1))
    }

    private fun threeItems(c: VaultController, vault: Vault): List<VaultItem> {
        val lib = FakeLibrary()
        c.import(listOf(lib.add(1, bytesOf(1_000, 1)), lib.add(2, bytesOf(1_000, 2)), lib.add(3, bytesOf(1_000, 3))), lib, lib) { Long.MAX_VALUE }
        c.await()
        return vault.store!!.items.value.also { assertEquals(3, it.size) }
    }

    @Test
    fun deletingEverythingReportsDone() {
        val (vault, _) = env.created()
        val c = VaultController(vault, scope)
        val items = threeItems(c, vault)
        assertTrue(runBlocking { c.delete(items) })
        assertTrue(vault.store!!.items.value.isEmpty())
    }

    @Test
    fun aLockDuringALargeDeleteStopsQuietlyAndLeavesTheRest() {
        val (vault, _) = env.created()
        val c = VaultController(vault, scope)
        val items = threeItems(c, vault)
        var reached = 0
        // Home pressed during the delete: the vault locks after the first item.
        val done = runBlocking { c.delete(items) { if (reached++ == 1) vault.lock() } }
        assertFalse(done) // no crash, and no "Deleted" message for the caller to show
        assertEquals(UnlockResult.Opened, vault.unlockWithPin("135790"))
        assertEquals(items.drop(1).map { it.uuid }.toSet(), vault.store!!.items.value.map { it.uuid }.toSet())
        assertTrue(File(env.dir, "vault").list()!!.none { it.startsWith(items.first().uuid) })
    }

    @Test
    fun deletingAfterTheVaultLockedDoesNothingAndDoesNotCrash() {
        val (vault, _) = env.created()
        val c = VaultController(vault, scope)
        val items = threeItems(c, vault)
        vault.lock()
        assertFalse(runBlocking { c.delete(items) })
        assertEquals(UnlockResult.Opened, vault.unlockWithPin("135790"))
        assertEquals(3, vault.store!!.items.value.size)
    }

    @Test
    fun stopEndsAnExportWithoutSavingIt() {
        val (vault, _) = env.created()
        val c = VaultController(vault, scope)
        val lib = FakeLibrary()
        c.import(listOf(lib.add(1, bytesOf(3_000_000, 1))), lib, lib) { Long.MAX_VALUE }
        c.await()
        c.stop()
        val out = ByteArrayOutputStream()
        c.export({ out.also { c.stop() } }, { ByteArrayInputStream(out.toByteArray()) })
        c.await()
        assertEquals(VaultController.Task.Exported(ExportOutcome.Stopped), c.task.value)
        assertEquals(0L, vault.config.value.lastExportMs)
    }
}
