package com.markfoundry.gallery.backup.selected

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.DriveEngine
import com.markfoundry.sealedbucket.backup.FaultyTarget
import com.markfoundry.sealedbucket.backup.FileBackupTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.SimulatedKill
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupRecord
import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A "Back up" of a selection as the worker runs it ([SelectedRun]): the engine an album run uses, over exactly the files of the set, each leaving
 * the set as the ledger gets it. To a folder here; to a bucket in [SelectedCloudTest].
 */
open class SelectedRunTest {
    /** The engine these cases run on: each runs on both. */
    internal open val on = DriveEngine.KOTLIN

    @get:Rule val tmp = TemporaryFolder()

    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val root by lazy { File(tmp.root, "drive").also { it.mkdirs() } }
    private val setFile by lazy { File(tmp.root, "selected.log") }
    private var store = lazy { FileSelectedStore(setFile) }

    /** Eight photos in the Camera folder, which is also the folder the album backup takes. */
    private var library: List<MediaItem> = (1L..8L).map { id -> testItem(id, sizeBytes = 100 + id).also { phone.put(id, ByteArray(100 + id.toInt()) { (it + id).toByte() }) } }

    private fun target() = FileBackupTarget(root)

    private fun filesAt(): List<String> = root.walkTopDown().filter { it.isFile }.map { it.name }.sorted().toList()

    private fun select(id: String, vararg ids: Long, target: BackupTarget = target(), mobileData: Boolean = false) {
        val items = BackupSelection.explicit(library, ids.toSet()).map { SelectedItem(it.mediaId, it.key, it.sizeBytes, it.modifiedMs) }
        assertTrue(store.value.add(SelectedRequest(id, target.id, items.size, 0, mobileData, clock), items))
    }

    /** One run of the selection work, in the worker's order; null when it has nothing to do. */
    private fun run(target: BackupTarget = target(), control: BackupControl = BackupControl(), mobileDataOnly: Boolean = false): BackupResult? {
        val picked = SelectedRun.of(store.value, target.id, mobileDataOnly, bucket = false)
        if (picked.isEmpty()) return null
        val sources = picked.sources(library, null, ledger)
        if (sources.isEmpty()) return null
        val result = on.of(target, picked.ledger(ledger), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources, control)
        picked.ended(result, on.presence(target), listed = { true })
        return result
    }

    private fun restartTheProcess() {
        store = lazy { FileSelectedStore(setFile) }
    }

    private fun progress(id: String) = store.value.set.value.progress(id)!!

    @Test
    fun exactlyTheSelectedFilesAreCopiedAndNoOtherFileOfTheAlbum() {
        select("r1", 2, 5, 7)
        val r = run()!!
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        assertEquals(listOf("IMG_2.jpg", "IMG_5.jpg", "IMG_7.jpg"), filesAt())
        assertEquals(setOf("DCIM/Camera/IMG_2.jpg", "DCIM/Camera/IMG_5.jpg", "DCIM/Camera/IMG_7.jpg"), ledger.records(target().id).keys)
        assertEquals(listOf(2L, 5L, 7L), phone.opens.distinct().sorted())
        assertTrue(store.value.set.value.rows.isEmpty())
        assertTrue(progress("r1").finished)
        assertEquals(3, progress("r1").done)
    }

    @Test
    fun theLedgerRowsAreTheOnesAnAlbumRunReadsSoItCopiesNothingAgain() {
        select("r1", 2, 5)
        run()
        val album = on.of(target(), ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(BackupSelection.sources(library, BackupSelection.DEFAULT_ALBUMS))
        assertEquals("the album run copies only the six it had left", 6, album.copied)
        assertEquals(0, album.alreadyThere)
        assertEquals(8, filesAt().size)
    }

    @Test
    fun aRunKilledPartWayGoesOnFromTheSetAfterARestartAndCopiesEachFileOnce() {
        select("r1", 1, 2, 3, 4)
        val faulty = FaultyTarget(target()).apply { killAfterCommit = 2 }
        try {
            run(faulty)
            fail("the kill ends the run")
        } catch (e: SimulatedKill) {
            // The process is gone: nothing more is written.
        }
        restartTheProcess()
        assertEquals("the set is still there after the kill", 4, progress("r1").request.total)
        assertTrue(progress("r1").pending in 2..3)
        val r = run()!!
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(4, filesAt().size)
        assertEquals(4, ledger.records(target().id).size)
        assertTrue(progress("r1").finished)
        assertEquals(4, progress("r1").done)
        assertTrue(progress("r1").failed.isEmpty())
    }

    @Test
    fun aFileTheRunDidNotHandToTheEngineStaysWaitingAndIsNotCalledFailed() {
        // A run in the background leaves a file too big for it to a run with the app open: the rest is copied, and that one still waits.
        select("r1", 1, 2, 3)
        val picked = SelectedRun.of(store.value, target().id, false, bucket = false)
        val sources = picked.sources(library, null, ledger)
        val left = sources.filter { it.mediaId == 2L }
        picked.notGiven(left)
        val result = on.of(target(), picked.ledger(ledger), phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(sources - left.toSet(), BackupControl())
        assertEquals(BackupEnd.Complete, result.end)
        picked.ended(result, on.presence(target()), listed = { true })
        val p = progress("r1")
        assertEquals(2, p.done)
        assertFalse("one file still waits: the request is not finished", p.finished)
        val row = store.value.set.value.rows.single()
        assertEquals(2L, row.item.mediaId)
        assertEquals("it has not failed", null, row.failure)
        // The next run, with the foreground, is given it.
        assertEquals(1, run()!!.copied)
        assertTrue(progress("r1").finished)
    }

    @Test
    fun aFileTheLedgerGotJustBeforeAKillLeavesTheSetWithoutASecondCopy() {
        select("r1", 1, 2)
        val one = BackupSelection.explicit(library, setOf(1L)).single()
        // The copy was made and its ledger row written, and the process died before the set heard of it.
        assertEquals(1, on.of(target(), ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(one)).copied)
        phone.opens.clear()
        val r = run()!!
        assertEquals(1, r.copied)
        assertEquals(listOf(2L), phone.opens.distinct())
        assertTrue(progress("r1").finished)
        assertEquals(2, progress("r1").done)
    }

    @Test
    fun aLookAtTheDestinationThatCannotBeMadeAfterTheRunLeavesTheFileWaitingAndEndsNothing() {
        select("r1", 1)
        val picked = SelectedRun.of(store.value, target().id, mobileDataOnly = false, bucket = false)
        val one = picked.sources(library, null, ledger).single()
        picked.ledger(ledger)
        ledger.record(target().id, BackupRecord(one.key, one.sizeBytes, one.modifiedMs, "2026/12/IMG_1.jpg", clock))
        // The run counted the file as there, and the library went before the set asked where its copy is.
        picked.ended(BackupResult(BackupEnd.Complete, 0, 1, 0, 0, 0), isThere = { throw TargetUnavailable("the engine cannot be used") }, listed = { true })
        assertFalse("neither done nor failed", SelectedRun.of(store.value, target().id, mobileDataOnly = false, bucket = false).isEmpty())
    }

    @Test
    fun aCopyTheDestinationLostThatCannotBeCopiedAgainIsNotCalledBackedUp() {
        select("r1", 1, 2)
        val one = BackupSelection.explicit(library, setOf(1L)).single()
        // The ledger has a row for it, and the drive no longer has the copy.
        ledger.record(target().id, BackupRecord(one.key, one.sizeBytes, one.modifiedMs, "2026/12/IMG_1.jpg", clock))
        phone.unreadable = setOf(1L)
        val r = run()!!
        assertEquals(1, r.copied)
        assertEquals(1, r.failed)
        assertEquals(mapOf(1L to SelectedFailure.NOT_COPIED), progress("r1").failed)
    }

    @Test
    fun aFileEditedSinceItsBackupThatCannotBeCopiedNowIsNotDoneOnTheOldCopy() {
        // Backed up as it was, by an earlier run: the ledger has the row and the drive has the copy.
        val old = BackupSelection.explicit(library, setOf(6L)).single()
        assertEquals(1, on.of(target(), ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(old)).copied)
        val oldRow = ledger.records(target().id).getValue(old.key)
        assertTrue("the old copy is still on the drive", on.presence(target())(oldRow))
        for ((what, edit) in listOf<Pair<String, (MediaItem) -> MediaItem>>(
            "a new size" to { it.copy(sizeBytes = 500) },
            "a new modified time only" to { it.copy(modifiedSec = it.modifiedSec + 60) },
        )) {
            restartTheProcess()
            setFile.delete()
            val before = library
            library = library.map { if (it.id == 6L) edit(it) else it }
            select("r1", 6)
            phone.unreadable = setOf(6L)
            val r = run()!!
            assertEquals(what, BackupEnd.Complete, r.end)
            assertEquals(what, 0, r.copied)
            assertEquals("$what: the copy on the drive is of the file as it was, not as it was chosen", SelectedOutcome.Failed(SelectedFailure.NOT_COPIED), progress("r1").outcomeOf(6))
            assertEquals(what, oldRow, ledger.records(target().id).getValue(old.key))
            phone.unreadable = emptySet()
            library = before
        }
    }

    @Test
    fun doneNamesTheLedgerRowOfTheCopyForAFileCopiedNowAndForOneFoundThere() {
        select("r1", 1, 2)
        val one = BackupSelection.explicit(library, setOf(1L)).single()
        // File 1 was copied and its row written just before a kill: this run finds it there. File 2 is copied by it.
        assertEquals(1, on.of(target(), ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(listOf(one)).copied)
        run()!!
        val rows = ledger.records(target().id)
        for (id in 1L..2L) {
            val src = BackupSelection.explicit(library, setOf(id)).single()
            val copy = (progress("r1").outcomeOf(id) as SelectedOutcome.Done).copy!!
            assertEquals(rows.getValue(src.key), copy)
            assertEquals(src.sizeBytes, copy.sizeBytes)
            assertEquals(src.modifiedMs, copy.modifiedMs)
            assertTrue(File(root, copy.destPath).isFile)
        }
        restartTheProcess()
        assertEquals(rows.getValue(one.key), (progress("r1").outcomeOf(1) as SelectedOutcome.Done).copy)
        assertEquals(SelectedOutcome.NotInRequest, progress("r1").outcomeOf(3))
    }

    @Test
    fun aFileThatCannotBeCopiedStaysInTheSetWithItsReasonAndRetryCopiesIt() {
        select("r1", 3, 4, 5)
        phone.unreadable = setOf(4L)
        val r = run()!!
        assertEquals(2, r.copied)
        assertEquals(1, r.failed)
        assertEquals(mapOf(4L to SelectedFailure.NOT_COPIED), progress("r1").failed)
        assertTrue("every item has an ending", progress("r1").finished)
        assertNull("a failed item is not tried again until Retry", run())
        phone.unreadable = emptySet()
        store.value.retry(target().id)
        assertEquals(1, run()!!.copied)
        assertTrue(progress("r1").failed.isEmpty())
        assertEquals(3, progress("r1").done)
        assertEquals(3, filesAt().size)
    }

    @Test
    fun aFileTheDriveRefusesForItsSizeIsSaidToBeTooBig() {
        select("r1", 3, 4)
        // The newer file is copied; the second, a larger one, is refused for its size.
        run(FaultyTarget(target()).apply { tooBigAtFile = 2 })
        assertEquals(mapOf(4L to SelectedFailure.TOO_BIG), progress("r1").failed)
        assertEquals(listOf("IMG_3.jpg"), filesAt())
        // Retry does not copy it either: the drive refused it and the file has not changed.
        store.value.retry(target().id)
        assertNull(run())
        assertEquals(SelectedFailure.TOO_BIG, progress("r1").failed.values.single())
    }

    @Test
    fun aFileDeletedOrTrashedSinceItWasChosenIsSaidToBeGone() {
        select("r1", 3, 4, 5)
        library = library.filterNot { it.id == 3L }.map { if (it.id == 4L) it.copy(expiresSec = 1_900_000_000) else it }
        val r = run()!!
        assertEquals(1, r.copied)
        assertEquals(mapOf(3L to SelectedFailure.GONE, 4L to SelectedFailure.GONE), progress("r1").failed)
        assertEquals(listOf("IMG_5.jpg"), filesAt())
    }

    @Test
    fun aRunThatIsStoppedLeavesTheRestPendingNotFailed() {
        select("r1", 1, 2, 3)
        var files = 0
        val r = run(control = BackupControl(between = { ++files < 1 }))!!
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(1, r.copied)
        assertEquals(2, progress("r1").pending)
        assertTrue(progress("r1").failed.isEmpty())
        assertFalse(progress("r1").finished)
        assertEquals(2, run()!!.copied)
        assertTrue(progress("r1").finished)
    }

    @Test
    fun onMobileDataOnlyTheSelectionThatWasAllowedItIsCopied() {
        select("wifi", 1, 2)
        select("mobile", 3, mobileData = true)
        val r = run(mobileDataOnly = true)!!
        assertEquals(1, r.copied)
        assertEquals(listOf("IMG_3.jpg"), filesAt())
        assertEquals(2, progress("wifi").pending)
        assertEquals(2, run()!!.copied)
    }

    @Test
    fun aSetMadeForAnotherDestinationIsDroppedAndNothingIsCopied() {
        select("r1", 1, 2)
        val other = FileBackupTarget(File(tmp.root, "other").also { it.mkdirs() })
        assertFalse(target().id == other.id)
        assertNull(run(other))
        assertTrue(store.value.set.value.requests.isEmpty())
        assertTrue(filesAt().isEmpty())
    }

    @Test
    fun anEditedPhotoIsBackedUpAsItIsNow() {
        select("r1", 6)
        phone.put(6, ByteArray(500) { it.toByte() })
        library = library.map { if (it.id == 6L) it.copy(sizeBytes = 500, modifiedSec = it.modifiedSec + 60) else it }
        assertEquals(1, run()!!.copied)
        assertEquals(500L, ledger.records(target().id).values.single().sizeBytes)
        assertTrue(progress("r1").finished)
    }
}

class SelectedRunRustTest : SelectedRunTest() {
    override val on = DriveEngine.RUST
}
