package com.markfoundry.gallery.vault

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ImportJobTest {
    private val envs = mutableListOf<TestEnv>()

    @After
    fun tearDown() = envs.forEach { it.cleanup() }

    private class Setup(val env: TestEnv, val vault: Vault, val lib: FakeLibrary, val picks: List<ImportCandidate>) {
        fun job(space: Long = Long.MAX_VALUE) = vault.importer(lib, lib) { space }
        fun store() = vault.store!!

        /** Simulates the process dying and the user opening the vault again. */
        fun restart(): Setup {
            val again = env.vault()
            assertEquals(UnlockResult.Opened, again.unlockWithPin("135790"))
            return Setup(env, again, lib, picks)
        }
    }

    private fun setup(vararg sizes: Int = intArrayOf(120_000, 1_500_000, 10)): Setup {
        val env = TestEnv().also(envs::add)
        val (vault, _) = env.created()
        val lib = FakeLibrary()
        val picks = sizes.mapIndexed { i, size -> lib.add(i + 1L, bytesOf(size, i + 1)) }
        return Setup(env, vault, lib, picks)
    }

    private fun sha(bytes: ByteArray) = sha256Hex(ByteArrayInputStream(bytes))

    /** The acceptance rule: each item is in the library, or verified in the vault, or both; never neither. */
    private fun Setup.assertNothingLost() {
        val store = store()
        for (c in picks) {
            val copy = store.items.value.firstOrNull { it.sourceId == c.sourceId }
            val good = copy != null && store.hashMedia(copy.uuid) == sha(lib.files.getValue(c.sourceId))
            assertTrue("item ${c.sourceId} is in neither place", lib.inLibrary(c.sourceId) || good)
            if (c.sourceId in lib.trashed) assertTrue("item ${c.sourceId} trashed without a verified copy", good)
        }
    }

    private fun Setup.assertAllMoved() {
        assertNothingLost()
        assertEquals(picks.map { it.sourceId }.toSet(), lib.trashed)
        assertEquals(picks.size, store().items.value.size)
        assertEquals(picks.size, store().items.value.map { it.sourceId }.toSet().size)
        assertNull(vault.pendingImport())
    }

    @Test
    fun everythingMovesAndOriginalsGoToTrashInOneBatch() = runBlocking {
        val s = setup()
        val r = s.job().start(s.picks)
        assertEquals(ImportResult(moved = 3), r)
        assertEquals(listOf(listOf(1L, 2L, 3L)), s.lib.trashCalls)
        s.assertAllMoved()
        val item = s.store().items.value.first { it.sourceId == 2L }
        assertEquals("IMG_2.jpg", item.name)
        assertEquals("Camera", item.album)
        assertTrue(item.hasThumb)
        assertEquals("thumb-2", String(s.store().readThumb(item.uuid)!!))
    }

    @Test
    fun theVaultKeepsTheShownDateAndSeparatelyTheDateMoveOutMayWrite() = runBlocking {
        // Review 1225b, P2 4: an estimated date sorts the vault grid but never goes into the file Move out makes.
        val s = setup(10, 20)
        val estimated = s.picks[0].copy(fileDateMs = 0)
        val recorded = s.picks[1].copy(fileDateMs = 2_000)
        s.job().start(listOf(estimated, recorded))
        val items = s.store().items.value.associateBy { it.sourceId }
        assertEquals(listOf(1_000L, 0L), listOf(items.getValue(1).takenMs, items.getValue(1).fileDateMs))
        assertEquals(listOf(2_000L, 2_000L), listOf(items.getValue(2).takenMs, items.getValue(2).fileDateMs))
        assertEquals(items.getValue(2), VaultItem.fromJson(items.getValue(2).toJson()))
        // An item stored before the field existed writes no date on Move out.
        assertEquals(0L, VaultItem.fromJson(items.getValue(2).toJson().apply { remove("fileDate") }).fileDateMs)
    }

    @Test
    fun aCandidateCarriesOnlyASetOrRecordedDateForNewFiles() {
        val item = com.markfoundry.gallery.testItem(7, takenMs = 5_000_000_000_000L)
        assertEquals(5_000_000_000_000L, ImportCandidate.from(item).fileDateMs)
        val guessed = ImportCandidate.from(item.copy(dateSource = com.markfoundry.gallery.data.DateSource.MODIFIED))
        assertEquals(5_000_000_000_000L, guessed.takenMs)
        assertEquals(0L, guessed.fileDateMs)
        val c = ImportCandidate.from(item)
        assertEquals(c, ImportCandidate.fromJson(c.toJson()))
        assertEquals(0L, ImportCandidate.fromJson(c.toJson().apply { remove("fileDate") }).fileDateMs)
    }

    @Test
    fun progressFillsTheChecklistAndEndsAtOneHundredPercent() = runBlocking {
        val s = setup()
        val seen = mutableListOf<ImportProgress>()
        s.job().start(s.picks, onProgress = { seen += it })
        val last = seen.last()
        assertEquals(ImportProgress.Phase.DONE, last.phase)
        assertEquals(3, last.copied)
        assertEquals(3, last.verified)
        assertEquals(1f, last.fraction)
        assertTrue(seen.any { it.currentName == "IMG_2.jpg" })
        assertTrue(seen.zipWithNext().all { (a, b) -> b.bytesDone >= a.bytesDone })
    }

    @Test
    fun anUnreadableOriginalStaysInTheLibrary() = runBlocking {
        val s = setup()
        s.lib.openFails = { it == 2L }
        val r = s.job().start(s.picks)
        assertEquals(listOf("IMG_2.jpg"), r.failed)
        assertEquals(2, r.moved)
        assertTrue(s.lib.inLibrary(2))
        assertEquals(setOf(1L, 3L), s.lib.trashed)
        s.assertNothingLost()
    }

    @Test
    fun aReadErrorHalfwayLeavesNoPartialFile() = runBlocking {
        val s = setup()
        s.lib.breakAfterBytes = mapOf(2L to 700_000)
        val r = s.job().start(s.picks)
        assertEquals(listOf("IMG_2.jpg"), r.failed)
        val names = s.vault.dir.list()!!.toList()
        assertTrue(names.none { it.endsWith(".part") })
        assertEquals(2, names.count { it.endsWith(".bin") && it != "index.bin" })
        s.assertNothingLost()
    }

    @Test
    fun aFailureBetweenFsyncAndRenameKeepsTheOriginal() = runBlocking {
        val s = setup()
        val job = s.job()
        var renames = 0
        job.faults = { step, _ -> if (step == ImportStep.BEFORE_RENAME && renames++ == 1) throw IOException("rename failed") }
        val r = job.start(s.picks)
        assertEquals(listOf("IMG_2.jpg"), r.failed)
        assertTrue(s.lib.inLibrary(2))
        s.assertNothingLost()
    }

    @Test
    fun aStoredCopyThatFailsItsCheckIsDroppedAndTheOriginalKept() = runBlocking {
        val s = setup()
        val job = s.job()
        var checks = 0
        job.faults = { step, uuid ->
            if (step == ImportStep.VERIFY && checks++ == 0) {
                s.store().mediaFile(uuid).flipByte(100, 0x40)
            }
        }
        val r = job.start(s.picks)
        assertEquals(listOf("IMG_1.jpg"), r.failed)
        assertTrue(s.lib.inLibrary(1))
        assertFalse(s.store().items.value.any { it.sourceId == 1L })
        s.assertNothingLost()
    }

    @Test
    fun anOriginalThatChangesWhileCopyingIsNotMoved() = runBlocking {
        val s = setup()
        s.lib.onOpen = { id, n -> if (id == 2L && n == 1) s.lib.files[2] = bytesOf(1_500_000, 99) }
        val r = s.job().start(s.picks)
        assertEquals(listOf("IMG_2.jpg"), r.failed)
        assertTrue(s.lib.inLibrary(2))
        s.assertNothingLost()
    }

    @Test
    fun anOriginalEditedBeforeTrashIsKeptInBothPlaces() = runBlocking {
        val s = setup()
        val job = s.job()
        job.faults = { step, _ -> if (step == ImportStep.TRASH) s.lib.modified[1] = 1_800_000_000L }
        val r = job.start(s.picks)
        assertEquals(1, r.keptBoth)
        assertEquals(2, r.moved)
        assertTrue(s.lib.inLibrary(1))
        assertEquals(listOf(listOf(2L, 3L)), s.lib.trashCalls)
        assertNull(s.vault.pendingImport())
    }

    @Test
    fun anOriginalReadWithLocationStrippedIsNeverTrashed() = runBlocking {
        val s = setup()
        s.lib.redacted = true
        val r = s.job().start(s.picks)
        assertEquals(ImportResult(keptBoth = 3), r)
        assertTrue(s.lib.trashCalls.isEmpty())
        assertEquals(3, s.store().items.value.size)
        assertNull(s.vault.pendingImport())
    }

    @Test
    fun declinedTrashKeepsBothAndResumeAsksAgain() = runBlocking {
        val s = setup()
        s.lib.refuseTrash = true
        val r = s.job().start(s.picks)
        assertEquals(3, r.awaitingTrash)
        assertEquals(PendingImport(toCopy = 0, toTrash = 3), s.vault.pendingImport())
        s.assertNothingLost()
        s.lib.refuseTrash = false
        assertEquals(3, s.job().resume().moved)
        s.assertAllMoved()
    }

    @Test
    fun aTrashThatThrowsIsTreatedAsDeclined() = runBlocking {
        val s = setup()
        val throwing = object : OriginalsTrasher {
            override suspend fun trash(items: List<ImportCandidate>): Set<Long> = throw SecurityException("no access")
        }
        val r = s.vault.importer(s.lib, throwing) { Long.MAX_VALUE }.start(s.picks)
        assertEquals(3, r.awaitingTrash)
        s.assertNothingLost()
        assertEquals(3, s.job().resume().moved)
    }

    @Test
    fun stoppingTrashesOnlyFinishedItemsAndLeavesTheRest() = runBlocking {
        val s = setup()
        var verified = 0
        val r = s.job().start(s.picks, onProgress = { verified = it.verified }, shouldStop = { verified >= 1 })
        assertEquals(1, r.moved)
        assertEquals(2, r.left)
        assertEquals(setOf(1L), s.lib.trashed)
        assertTrue(s.lib.inLibrary(2) && s.lib.inLibrary(3))
        assertNull(s.vault.pendingImport())
        assertTrue(s.vault.dir.list()!!.none { it.endsWith(".part") })
    }

    @Test
    fun notEnoughSpaceChangesNothing() = runBlocking {
        val s = setup()
        val r = s.job(space = 1_000).start(s.picks)
        assertNotNull(r.notEnoughSpace)
        assertTrue(r.notEnoughSpace!!.neededBytes > 1_620_010)
        assertTrue(s.lib.trashCalls.isEmpty())
        assertTrue(s.store().items.value.isEmpty())
        assertNull(s.vault.pendingImport())
    }

    @Test
    fun lockingMidwayInterruptsSafelyAndResumeFinishes() = runBlocking {
        val s = setup()
        val job = s.job()
        job.faults = { step, _ -> if (step == ImportStep.OPEN && s.store().items.value.size == 1) s.vault.lock() }
        val r = job.start(s.picks)
        assertTrue(r.interrupted)
        assertTrue(s.lib.trashCalls.isEmpty())
        val again = s.restart()
        assertEquals(PendingImport(toCopy = 2, toTrash = 1), again.vault.pendingImport())
        assertEquals(3, again.job().resume().moved)
        again.assertAllMoved()
    }

    @Test
    fun killingTheProcessAtAnyStepNeverLosesAPhoto() {
        val steps = listOf(ImportStep.OPEN, ImportStep.BEFORE_RENAME, ImportStep.VERIFY, ImportStep.RECHECK, ImportStep.THUMB, ImportStep.COMMIT)
        for (step in steps) {
            for (victim in 0..2) {
                val s = setup()
                val job = s.job()
                var hits = 0
                job.faults = { st, _ -> if (st == step && hits++ == victim) throw Killed() }
                try {
                    runBlocking { job.start(s.picks) }
                    fail("$step/$victim did not crash")
                } catch (_: Killed) {
                }
                s.assertNothingLost()
                assertTrue("$step/$victim trashed before finishing", s.lib.trashed.isEmpty())
                val again = s.restart()
                again.assertNothingLost()
                val r = runBlocking { again.job().resume() }
                assertEquals("$step/$victim", 3, r.moved)
                again.assertAllMoved()
                assertTrue(again.vault.dir.list()!!.none { it.endsWith(".part") || it.endsWith(".tmp") })
            }
        }
    }

    @Test
    fun killingTheProcessMidCopyOrJustBeforeTrashNeverLosesAPhoto() {
        val mid = setup()
        mid.lib.breakAfterBytes = mapOf(2L to 600_000)
        mid.lib.breakWith = { Killed() }
        assertThrows(Killed::class.java) { runBlocking { mid.job().start(mid.picks) } }
        mid.assertNothingLost()
        mid.lib.breakAfterBytes = emptyMap()
        val midAgain = mid.restart()
        assertEquals(3, runBlocking { midAgain.job().resume() }.moved)
        midAgain.assertAllMoved()

        val late = setup()
        val job = late.job()
        job.faults = { step, _ -> if (step == ImportStep.TRASH) throw Killed() }
        assertThrows(Killed::class.java) { runBlocking { job.start(late.picks) } }
        late.assertNothingLost()
        val lateAgain = late.restart()
        assertEquals(PendingImport(toCopy = 0, toTrash = 3), lateAgain.vault.pendingImport())
        assertEquals(3, runBlocking { lateAgain.job().resume() }.moved)
        lateAgain.assertAllMoved()
    }

    @Test
    fun aDiskThatStopsSyncingFailsLoudlyAndLosesNothing() {
        val s = setup()
        var syncs = 0
        s.env.durability.failSync = { syncs++ >= 1 } // the journal is written, then the disk fails
        assertThrows(IOException::class.java) { runBlocking { s.job().start(s.picks) } }
        s.env.durability.failSync = null
        assertTrue(s.lib.trashed.isEmpty())
        s.assertNothingLost()
    }

    @Test
    fun leaveThemKeepsUnfinishedItemsInTheLibrary() {
        val s = setup()
        val job = s.job()
        job.faults = { step, _ -> if (step == ImportStep.OPEN && s.store().items.value.size == 1) throw Killed() }
        assertThrows(Killed::class.java) { runBlocking { job.start(s.picks) } }
        val again = s.restart()
        val r = again.job().abandon()
        assertEquals(ImportResult(keptBoth = 1, left = 2), r)
        assertNull(again.vault.pendingImport())
        assertTrue(s.lib.trashed.isEmpty())
        assertEquals(1, again.store().items.value.size)
        again.assertNothingLost()
    }

    @Test
    fun theJournalIsEncrypted() {
        val s = setup()
        val job = s.job()
        job.faults = { _, _ -> throw Killed() }
        assertThrows(Killed::class.java) { runBlocking { job.start(s.picks) } }
        val journal = File(s.vault.dir, "import.journal")
        assertTrue(journal.isFile)
        assertFalse(journal.containsBytes("IMG_1".toByteArray()))
        assertFalse(journal.containsBytes("Camera".toByteArray()))
    }

    @Test
    fun aMissingThumbnailIsNotAFailure() = runBlocking {
        val s = setup()
        s.lib.thumbFails = true
        assertEquals(3, s.job().start(s.picks).moved)
        assertTrue(s.store().items.value.none { it.hasThumb })
    }

    @Test
    fun theSameItemPickedTwiceIsImportedOnce() = runBlocking {
        val s = setup()
        assertEquals(3, s.job().start(s.picks + s.picks.first()).moved)
        assertEquals(3, s.store().items.value.size)
    }

    @Test
    fun aNewBatchWaitsForTheUnfinishedOne() {
        val s = setup()
        s.lib.refuseTrash = true
        runBlocking { s.job().start(s.picks) }
        assertThrows(IllegalStateException::class.java) { runBlocking { s.job().start(s.picks) } }
    }
}
