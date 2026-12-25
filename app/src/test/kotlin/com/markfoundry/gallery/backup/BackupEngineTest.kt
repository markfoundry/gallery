package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupLayout
import com.markfoundry.gallery.domain.BackupPlanner
import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val phone = Phone()
    private val ledger = MemoryLedger()
    private val utc = ZoneId.of("UTC")
    private var clock = 1_800_000_000_000L

    private fun root(): File = File(tmp.root, "drive").also { it.mkdirs() }

    private fun engine(target: BackupTarget, arrangement: BackupArrangement = BackupArrangement.BY_DATE) =
        BackupEngine(target, ledger, phone, arrangement, utc) { clock++ }

    private fun File.under(vararg parts: String) = parts.fold(this) { f, p -> File(f, p) }

    private fun filesAt(root: File): List<String> = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()

    // ---- the plain run

    @Test
    fun copiesNewFilesIntoYearAndMonthFolders() {
        val a = phone.add(1)
        val b = phone.add(2, name = "VID_2.mp4", size = 5_000)
        val target = FileBackupTarget(root())
        val r = engine(target).run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(2, r.copied)
        assertEquals(5_100L, r.bytes)
        assertEquals(listOf("2026/12/IMG_1.jpg", "2026/12/VID_2.mp4"), filesAt(root()))
        assertArrayEquals(phone.content(1), root().under("2026", "12", "IMG_1.jpg").readBytes())
        assertArrayEquals(phone.content(2), root().under("2026", "12", "VID_2.mp4").readBytes())
    }

    @Test
    fun theCopyKeepsTheModifiedTimeWhereTheDriveCanHoldIt() {
        val a = phone.add(1, modifiedMs = 1_700_000_123_000L)
        engine(FileBackupTarget(root())).run(listOf(a))
        assertEquals(1_700_000_123_000L, root().under("2026", "12", "IMG_1.jpg").lastModified())
    }

    @Test
    fun mirrorKeepsTheFoldersAsOnThePhone() {
        val a = phone.add(1, path = "DCIM/Camera/")
        val b = phone.add(2, path = "Pictures/Trips/", name = "goa.png")
        engine(FileBackupTarget(root()), BackupArrangement.MIRROR).run(listOf(a, b))
        assertEquals(listOf("DCIM/Camera/IMG_1.jpg", "Pictures/Trips/goa.png"), filesAt(root()))
    }

    @Test
    fun everyCopiedFileIsInTheLedgerWithItsDestination() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        val rec = ledger.records(target.id).getValue(a.key)
        assertEquals("2026/12/IMG_1.jpg", rec.destPath)
        assertEquals(a.sizeBytes, rec.sizeBytes)
        assertEquals(a.modifiedMs, rec.modifiedMs)
        val run = ledger.lastRun(target.id)!!
        assertEquals(1, run.copied)
        assertTrue(run.complete)
    }

    @Test
    fun newestFilesAreCopiedFirst() {
        val old = phone.add(1, dateMs = 1_000_000_000_000L)
        val new = phone.add(2, dateMs = 1_798_000_000_000L)
        engine(FileBackupTarget(root())).run(listOf(old, new))
        assertEquals(listOf(2L, 1L), phone.opens)
    }

    // ---- new since the last backup

    @Test
    fun aSecondRunCopiesOnlyWhatIsNew() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        phone.opens.clear()
        val b = phone.add(2)
        val r = engine(target).run(listOf(a, b))
        assertEquals(1, r.copied)
        assertEquals(listOf(2L), phone.opens)
    }

    @Test
    fun aRunWithNothingNewCopiesNothingAndSaysSo() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        phone.opens.clear()
        val r = engine(target).run(listOf(a))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(0, r.copied)
        assertTrue(phone.opens.isEmpty())
        assertEquals(0, ledger.lastRun(target.id)!!.copied)
    }

    @Test
    fun aFileEditedSinceIsCopiedNextToTheOldOneNotOverIt() {
        val a = phone.add(1, size = 100)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        val old = root().under("2026", "12", "IMG_1.jpg").readBytes()
        val edited = phone.add(1, size = 140, modifiedMs = a.modifiedMs + 60_000)
        val r = engine(target).run(listOf(edited))
        assertEquals(1, r.copied)
        assertArrayEquals(old, root().under("2026", "12", "IMG_1.jpg").readBytes())
        assertEquals(140, root().under("2026", "12", "IMG_1 (1).jpg").length().toInt())
    }

    @Test
    fun aFileAlreadyAtTheDestinationWithTheLedgerLostIsNotCopiedAgain() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        ledger.clear(target.id)
        phone.opens.clear()
        val r = engine(target).run(listOf(a))
        assertEquals(0, r.copied)
        assertEquals(1, r.alreadyThere)
        assertTrue(phone.opens.isEmpty())
        assertEquals(listOf("2026/12/IMG_1.jpg"), filesAt(root()))
        // And it is in the ledger again, so the next run does not even look.
        assertEquals("2026/12/IMG_1.jpg", ledger.records(target.id).getValue(a.key).destPath)
    }

    @Test
    fun aDriveThatCannotKeepTimesMatchesByNameAndSize() {
        val a = phone.add(1)
        val target = FileBackupTarget(root(), keepsModifiedTime = false)
        engine(target).run(listOf(a))
        root().under("2026", "12", "IMG_1.jpg").setLastModified(1_000L)
        ledger.clear(target.id)
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.alreadyThere)
        assertEquals(0, r.copied)
    }

    @Test
    fun aDriveThatKeepsTimesDoesNotCallADifferentTimeTheSameFile() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        root().under("2026", "12", "IMG_1.jpg").setLastModified(1_000L)
        ledger.clear(target.id)
        val r = engine(target).run(listOf(a))
        assertEquals(0, r.alreadyThere)
        assertEquals(1, r.copied)
        assertEquals(listOf("2026/12/IMG_1 (1).jpg", "2026/12/IMG_1.jpg"), filesAt(root()))
    }

    // ---- collisions never overwrite

    @Test
    fun aDifferentFileWithTheSameNameGetsANumberedName() {
        val target = FileBackupTarget(root())
        val first = phone.add(1, name = "IMG_7.jpg", size = 100)
        engine(target).run(listOf(first))
        val other = phone.add(2, name = "IMG_7.jpg", path = "Pictures/Chat/", size = 120, dateMs = first.dateMs)
        engine(target).run(listOf(other))
        assertEquals(listOf("2026/12/IMG_7 (1).jpg", "2026/12/IMG_7.jpg"), filesAt(root()))
        assertEquals(100, root().under("2026", "12", "IMG_7.jpg").length().toInt())
        assertEquals(120, root().under("2026", "12", "IMG_7 (1).jpg").length().toInt())
    }

    @Test
    fun twoSameNamedFilesInOneRunGetDifferentNames() {
        val one = phone.add(1, name = "IMG_7.jpg", size = 100, dateMs = 1_798_106_400_000L)
        val two = phone.add(2, name = "IMG_7.jpg", path = "Pictures/Chat/", size = 100, dateMs = 1_798_106_300_000L)
        engine(FileBackupTarget(root())).run(listOf(one, two))
        assertEquals(listOf("2026/12/IMG_7 (1).jpg", "2026/12/IMG_7.jpg"), filesAt(root()))
    }

    @Test
    fun aFileOfTheDrivesOwnWithTheSameNameIsLeftAlone() {
        val dir = root().under("2026", "12").also { it.mkdirs() }
        File(dir, "IMG_1.jpg").writeBytes(ByteArray(7))
        val a = phone.add(1, size = 100)
        engine(FileBackupTarget(root())).run(listOf(a))
        assertEquals(7, File(dir, "IMG_1.jpg").length().toInt())
        assertEquals(100, File(dir, "IMG_1 (1).jpg").length().toInt())
    }

    @Test
    fun nameCaseDoesNotMakeTwoFilesOnADriveThatIgnoresCase() {
        val dir = root().under("2026", "12").also { it.mkdirs() }
        File(dir, "img_1.JPG").writeBytes(ByteArray(7))
        val a = phone.add(1, name = "IMG_1.jpg", size = 100)
        engine(FileBackupTarget(root())).run(listOf(a))
        assertEquals(setOf("img_1.JPG", "IMG_1 (1).jpg"), dir.list()!!.toSet())
    }

    // ---- safety

    @Test
    fun onlyItsOwnPartialFilesAreEverDeleted() {
        val dir = root().under("2026", "12").also { it.mkdirs() }
        File(dir, "IMG_9.jpg" + BackupLayout.TEMP_SUFFIX).writeBytes(ByteArray(3))
        File(dir, "keep.txt").writeBytes(ByteArray(3))
        File(dir, "notes.part").writeBytes(ByteArray(3))
        val target = FaultyTarget(FileBackupTarget(root()))
        engine(target).run(listOf(phone.add(1)))
        assertEquals(listOf("IMG_9.jpg" + BackupLayout.TEMP_SUFFIX), target.deleted)
        assertTrue(File(dir, "keep.txt").exists())
        assertTrue(File(dir, "notes.part").exists())
    }

    @Test
    fun theEngineReadsThePhoneAndNeverWritesToIt() {
        // The reader has only open(): there is no way to delete, move or rewrite a source. What the engine does to the
        // phone is read it, once per file.
        val a = phone.add(1)
        val b = phone.add(2)
        engine(FileBackupTarget(root())).run(listOf(a, b))
        assertEquals(setOf(1L, 2L), phone.opens.toSet())
        assertEquals(2, phone.opens.size)
    }

    // ---- free space

    @Test
    fun notEnoughSpaceRefusesBeforeCopyingAnything() {
        val a = phone.add(1, size = 1_000)
        val b = phone.add(2, size = 1_000)
        val target = FileBackupTarget(root(), free = { 500L })
        val r = engine(target).run(listOf(a, b))
        val end = r.end as BackupEnd.Refused
        assertEquals(2_000L, end.needed)
        assertEquals(500L, end.free)
        assertEquals(0, r.copied)
        assertTrue(phone.opens.isEmpty())
        assertTrue(filesAt(root()).isEmpty())
        assertTrue(ledger.records(target.id).isEmpty())
    }

    @Test
    fun theSpaceCheckCountsOnlyWhatStillHasToBeCopied() {
        // The drive holds the first file already (ledger lost): only the second needs room.
        val a = phone.add(1, size = 5_000_000)
        val b = phone.add(2, size = 1_000)
        engine(FileBackupTarget(root())).run(listOf(a))
        ledger.clear(FileBackupTarget(root()).id)
        val tight = FileBackupTarget(root(), free = { BackupSpaceFixture.JUST_ENOUGH_FOR_SMALL })
        val r = engine(tight).run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.copied)
        assertEquals(1, r.alreadyThere)
    }

    @Test
    fun anUnknownFreeSpaceStillRuns() {
        val r = engine(FileBackupTarget(root(), free = { null })).run(listOf(phone.add(1)))
        assertEquals(BackupEnd.Complete, r.end)
    }

    @Test
    fun aDriveThatFillsUpMidRunStopsWithItsOwnReason() {
        val files = (1L..3L).map { phone.add(it) }
        val target = FaultyTarget(FileBackupTarget(root()))
        target.fullAtFile = 2
        val r = engine(target).run(files)
        assertEquals(BackupEnd.DriveFull, r.end)
        assertEquals(1, r.copied)
        assertEquals(2, r.remaining)
        assertFalse(ledger.lastRun(target.id)!!.complete)
    }

    // ---- the drive goes away

    @Test
    fun aDriveUnpluggedMidRunStopsAndKeepsWhatIsDone() {
        val files = (1L..4L).map { phone.add(it) }
        val target = FaultyTarget(FileBackupTarget(root()))
        target.unavailableAtFile = 3
        val r = engine(target).run(files)
        assertEquals(BackupEnd.Unavailable, r.end)
        assertEquals(2, r.copied)
        assertEquals(2, r.remaining)
        assertEquals(2, ledger.records(target.id).size)
        // Plugged in again, the next run finishes the other two and nothing twice.
        target.unavailableAtFile = null
        phone.opens.clear()
        val again = engine(target).run(files)
        assertEquals(BackupEnd.Complete, again.end)
        assertEquals(2, again.copied)
        assertEquals(2, phone.opens.size)
    }

    // ---- stopping and resuming

    @Test
    fun stopBetweenFilesKeepsTheFirstOnesAndReportsStopped() {
        val files = (1L..3L).map { phone.add(it) }
        val target = FileBackupTarget(root())
        var asked = 0
        val r = engine(target).run(files, BackupControl(stop = { ++asked > 4 }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertTrue(r.copied in 1..2)
        assertEquals(3 - r.copied, r.remaining)
        assertFalse(filesAt(root()).any { BackupLayout.isTemp(it.substringAfterLast('/')) })
    }

    @Test
    fun stoppedInTheMiddleOfAFileLeavesNoPartialFile() {
        val a = phone.add(1, size = 3_000_000)
        val target = FileBackupTarget(root())
        var chunks = 0
        val r = engine(target).run(listOf(a), BackupControl(stop = { ++chunks > 3 }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(0, r.copied)
        assertTrue(filesAt(root()).isEmpty())
    }

    @Test
    fun resumesAfterTheProcessWasKilledInTheMiddleOfAFile() {
        val files = (1L..4L).map { phone.add(it, size = 600_000) }
        val target = FaultyTarget(FileBackupTarget(root()))
        // Two whole files and half of the third land, then the process dies.
        target.killAfterBytes = 600_000L * 2 + 300_000
        try {
            engine(target).run(files)
            fail("expected the kill")
        } catch (_: SimulatedKill) {
        }
        assertTrue("a partial file is left behind", filesAt(root()).any { BackupLayout.isTemp(it) })
        assertEquals(2, ledger.records(target.id).size)

        target.restart()
        phone.opens.clear()
        val r = engine(target).run(files)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(2, r.copied)
        // Files 1 and 2 were not read again; the half-written one was redone.
        assertEquals(2, phone.opens.size)
        val finished = filesAt(root())
        assertEquals(4, finished.size)
        assertFalse(finished.any { BackupLayout.isTemp(it) })
        assertFalse("no numbered duplicates", finished.any { "(1)" in it })
        for (s in files) assertArrayEquals(phone.content(s.mediaId), root().under("2026", "12", s.name).readBytes())
    }

    @Test
    fun resumesWhenTheKillCameAfterTheFileWasMovedIntoPlaceButBeforeTheLedger() {
        val files = (1L..3L).map { phone.add(it) }
        val target = FaultyTarget(FileBackupTarget(root()))
        target.killAfterCommit = 2
        try {
            engine(target).run(files)
            fail("expected the kill")
        } catch (_: SimulatedKill) {
        }
        // Two files are at the destination; only the first is in the ledger.
        assertEquals(2, filesAt(root()).size)
        assertEquals(1, ledger.records(target.id).size)

        target.restart()
        phone.opens.clear()
        val r = engine(target).run(files)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(1, r.alreadyThere)
        assertEquals(1, r.copied)
        assertEquals(3, filesAt(root()).size)
        assertFalse(filesAt(root()).any { "(1)" in it })
    }

    // ---- verifying the copy

    @Test
    fun aCopyOfTheWrongSizeIsRetriedOnceAndThenFine() {
        val a = phone.add(1)
        val target = FaultyTarget(FileBackupTarget(root()))
        target.wrongSizeOnFinish = 1
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.copied)
        assertEquals(0, r.failed)
        assertEquals(listOf(1L, 1L), phone.opens)
        assertEquals(listOf("2026/12/IMG_1.jpg"), filesAt(root()))
        assertEquals(2, target.started.size)
    }

    @Test
    fun aCopyThatIsWrongTwiceIsReportedAndTheRunCarriesOn() {
        val a = phone.add(1)
        val b = phone.add(2, dateMs = a.dateMs - 5_000)
        val target = FaultyTarget(FileBackupTarget(root()))
        target.wrongSizeOnFinish = 2
        val r = engine(target).run(listOf(a, b))
        assertEquals(1, r.failed)
        assertEquals(1, r.copied)
        assertEquals(listOf("2026/12/IMG_2.jpg"), filesAt(root()))
        assertNull(ledger.records(target.id)[a.key])
        assertNotNull(ledger.records(target.id)[b.key])
        assertEquals(BackupEnd.Complete, r.end)
        assertFalse(filesAt(root()).any { BackupLayout.isTemp(it) })
    }

    @Test
    fun aFileThatChangedWhileItWasCopiedIsNotRecordedAsDone() {
        val a = phone.add(1, size = 100)
        phone.grow(1, 5)
        val r = engine(FileBackupTarget(root())).run(listOf(a))
        assertEquals(1, r.failed)
        assertTrue(filesAt(root()).isEmpty())
    }

    @Test
    fun aFileThePhoneCannotOpenIsCountedAndSkipped() {
        val a = phone.add(1)
        val b = phone.add(2, dateMs = a.dateMs - 5_000)
        phone.unreadable = setOf(1L)
        val r = engine(FileBackupTarget(root())).run(listOf(a, b))
        assertEquals(1, r.failed)
        assertEquals(1, r.copied)
        assertEquals(listOf("2026/12/IMG_2.jpg"), filesAt(root()))
    }

    // ---- progress

    @Test
    fun progressCountsFilesAndBytes() {
        val files = (1L..3L).map { phone.add(it, size = 1_000) }
        val seen = mutableListOf<BackupProgress>()
        engine(FileBackupTarget(root())).run(files, BackupControl(progress = { seen += it }))
        val last = seen.last()
        assertEquals(3, last.done)
        assertEquals(3, last.total)
        assertEquals(3_000L, last.bytesDone)
        assertEquals(3_000L, last.bytesTotal)
        assertTrue(seen.map { it.done }.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun planAndEngineAgreeOnWhatIsPending() {
        val a = phone.add(1)
        val b = phone.add(2)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        assertEquals(listOf(b.key), BackupPlanner.plan(listOf(a, b), ledger.records(target.id)).pending.map { it.key })
    }

    @Test
    fun theLedgerIsPerDestination() {
        val a = phone.add(1)
        val one = FileBackupTarget(File(tmp.root, "one").also { it.mkdirs() })
        val two = FileBackupTarget(File(tmp.root, "two").also { it.mkdirs() })
        engine(one).run(listOf(a))
        phone.opens.clear()
        engine(two).run(listOf(a))
        assertEquals(listOf(1L), phone.opens)
        assertEquals(1, ledger.records(two.id).size)
    }

    private object BackupSpaceFixture {
        /** Room for the 1,000-byte file and the reserve, but not for the 5 MB one. */
        const val JUST_ENOUGH_FOR_SMALL = 1_000L + com.markfoundry.gallery.domain.BackupSpace.RESERVE_BYTES
    }
}
