package com.markfoundry.gallery.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
