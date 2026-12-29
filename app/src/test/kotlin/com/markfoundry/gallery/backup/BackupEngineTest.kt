package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupLayout
import com.markfoundry.gallery.domain.BackupPlanner
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.testItem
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
        engine(FileBackupTarget(root(), keepsModifiedTime = true)).run(listOf(a))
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
        assertEquals("read to compare, never to copy", listOf(1L), phone.opens)
        assertEquals(listOf("2026/12/IMG_1.jpg"), filesAt(root()))
        // And it is in the ledger again, so the next run does not even look.
        assertEquals("2026/12/IMG_1.jpg", ledger.records(target.id).getValue(a.key).destPath)
    }

    @Test
    fun aDriveThatCannotKeepTimesMatchesByNameAndSize() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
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
        val target = FileBackupTarget(root(), keepsModifiedTime = true)
        engine(target).run(listOf(a))
        root().under("2026", "12", "IMG_1.jpg").setLastModified(1_000L)
        ledger.clear(target.id)
        val r = engine(target).run(listOf(a))
        assertEquals(0, r.alreadyThere)
        assertEquals(1, r.copied)
        assertEquals(listOf("2026/12/IMG_1 (1).jpg", "2026/12/IMG_1.jpg"), filesAt(root()))
    }

    // ---- one name on two volumes, and what "already there" means

    private fun cameraItems(vararg modifiedSec: Long) = modifiedSec.mapIndexed { i, m ->
        testItem(i + 1L, takenMs = 1_798_106_400_000L, name = "IMG_1.jpg", sizeBytes = 100, modifiedSec = m)
    }

    @Test
    fun theSamePhotoOnThePhoneAndOnACardIsCopiedOnceNotOnEveryRun() {
        // One name in one folder on both volumes, same size, different modified times: the library lists two files.
        val photo = ByteArray(100) { (it * 7).toByte() }
        phone.put(1, photo)
        phone.put(2, photo)
        val sources = BackupSelection.sources(cameraItems(1_700_000_001L, 1_700_000_050L), BackupSelection.DEFAULT_ALBUMS)
        val target = FileBackupTarget(root())
        val runs = (1..3).map { engine(target).run(sources) }
        assertEquals("one copy in all", 1, runs.sumOf { it.copied })
        assertEquals(listOf("2026/12/IMG_1.jpg"), filesAt(root()))
        assertEquals("nothing is left to do after the first run", 0, runs[1].copied + runs[2].copied + runs[1].alreadyThere + runs[2].alreadyThere)
        assertEquals(2, ledger.records(target.id).size)
    }

    @Test
    fun twoDifferentPhotosWithOneNameAndSizeAreBothKeptOnceEach() {
        phone.put(1, ByteArray(100) { it.toByte() })
        phone.put(2, ByteArray(100) { (it + 1).toByte() })
        val sources = BackupSelection.sources(cameraItems(1_700_000_001L, 1_700_000_050L), BackupSelection.DEFAULT_ALBUMS)
        val target = FileBackupTarget(root())
        val runs = (1..3).map { engine(target).run(sources) }
        assertEquals(2, runs.sumOf { it.copied })
        assertEquals(listOf("2026/12/IMG_1 (1).jpg", "2026/12/IMG_1.jpg"), filesAt(root()))
        assertEquals(setOf(phone.content(1).toList(), phone.content(2).toList()), filesAt(root()).map { root().under(*it.split('/').toTypedArray()).readBytes().toList() }.toSet())
    }

    /** Two files with one name in one folder, one on the phone and one on a card, read by the ids given. */
    private fun twins(first: Long, second: Long) = listOf(
        testItem(first, takenMs = 1_798_106_400_000L, name = "IMG_1.jpg", sizeBytes = 100, modifiedSec = 1_700_000_001L),
        testItem(second, takenMs = 1_798_106_400_000L, name = "IMG_1.jpg", sizeBytes = 100, modifiedSec = 1_700_000_050L),
    )

    private fun twoDifferentPhotos(first: Long, second: Long) {
        phone.put(first, ByteArray(100) { it.toByte() })
        phone.put(second, ByteArray(100) { (it + 1).toByte() })
    }

    @Test
    fun whenTheCardLeavesThePhoneFileIsFoundUnderItsNumberedNameNotCopiedAgain() {
        // Both were copied under "IMG_1.jpg" and "IMG_1 (1).jpg" by keys that shared a name ("...#1", "...#2"). With the card
        // out the phone's file has the plain key, which no row has: the file with its name and size is not it, the numbered one is.
        twoDifferentPhotos(1, 2)
        val target = FileBackupTarget(root())
        assertEquals(2, engine(target).run(BackupSelection.sources(twins(1, 2), BackupSelection.DEFAULT_ALBUMS)).copied)
        val alone = engine(target).run(BackupSelection.sources(twins(1, 2).drop(1), BackupSelection.DEFAULT_ALBUMS))
        assertEquals(0, alone.copied)
        assertEquals(1, alone.alreadyThere)
        assertEquals(listOf("2026/12/IMG_1 (1).jpg", "2026/12/IMG_1.jpg"), filesAt(root()))
    }

    @Test
    fun whenThePhoneFileLeavesTheCardFileIsFoundUnderTheFirstName() {
        twoDifferentPhotos(1, 2)
        val target = FileBackupTarget(root())
        engine(target).run(BackupSelection.sources(twins(1, 2), BackupSelection.DEFAULT_ALBUMS))
        val alone = engine(target).run(BackupSelection.sources(twins(1, 2).take(1), BackupSelection.DEFAULT_ALBUMS))
        assertEquals(0, alone.copied)
        assertEquals(1, alone.alreadyThere)
        assertEquals(2, filesAt(root()).size)
    }

    @Test
    fun newLibraryIdsOnSharedKeysAreMatchedByTheirBytesAndCopyNothingAgain() {
        // A rescan or a restore gives the same two files new ids, so "...#3" and "...#4" are in no row.
        twoDifferentPhotos(1, 2)
        val target = FileBackupTarget(root())
        engine(target).run(BackupSelection.sources(twins(1, 2), BackupSelection.DEFAULT_ALBUMS))
        phone.put(3, phone.content(1))
        phone.put(4, phone.content(2))
        val r = engine(target).run(BackupSelection.sources(twins(3, 4), BackupSelection.DEFAULT_ALBUMS))
        assertEquals(0, r.copied)
        assertEquals(2, r.alreadyThere)
        assertEquals(2, filesAt(root()).size)
        // And the ledger knows them now: the next run does not even read them.
        phone.opens.clear()
        val again = engine(target).run(BackupSelection.sources(twins(3, 4), BackupSelection.DEFAULT_ALBUMS))
        assertEquals(0, again.copied + again.alreadyThere)
        assertTrue(phone.opens.isEmpty())
    }

    @Test
    fun aNumberedNeighbourOfAnotherSizeIsNotReadAtAll() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        root().under("2026", "12").mkdirs()
        root().under("2026", "12", "IMG_1.jpg").writeBytes(ByteArray(7))
        root().under("2026", "12", "IMG_1 (1).jpg").writeBytes(ByteArray(8))
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.copied)
        assertEquals("nothing of the same size, so the phone's file is only read to copy it", listOf(1L), phone.opens)
        assertEquals(listOf("2026/12/IMG_1 (1).jpg", "2026/12/IMG_1 (2).jpg", "2026/12/IMG_1.jpg"), filesAt(root()))
    }

    @Test
    fun aFileThatTurnsOutDifferentIsCheckedForRoomBeforeItIsWritten() {
        // A lost ledger: the drive has "IMG_1.jpg" of the same size, which is another picture, so the phone's file must be written.
        // The room that was checked first counted only the files that were plainly new.
        val a = phone.add(1)
        engine(FileBackupTarget(root())).run(listOf(a))
        ledger.clear(FileBackupTarget(root()).id)
        phone.put(1, ByteArray(100) { (it * 5 + 3).toByte() })
        val r = engine(FileBackupTarget(root(), free = { 10L })).run(listOf(a))
        assertEquals(BackupEnd.DriveFull, r.end)
        assertEquals(0, r.copied)
        assertEquals(listOf("2026/12/IMG_1.jpg"), filesAt(root()))
    }

    @Test
    fun aStopAskedBeforeTheRunHasLookedAtTheDriveEndsItWithoutTouchingTheDrive() {
        // Stop pressed while the library was being read: the folders are not listed (nor partial files removed) first.
        val a = phone.add(1)
        val inner = FileBackupTarget(root())
        var listed = 0
        val counting = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> {
                listed++
                return inner.list(dir)
            }
        }
        val r = engine(counting).run(listOf(a), BackupControl(stop = { true }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(0, listed)
        assertEquals(emptyList<String>(), filesAt(root()))
    }

    @Test
    fun aStopAskedWhileTheDriveWasBeingListedEndsTheRunBeforeAnythingIsWritten() {
        val a = phone.add(1)
        val inner = FileBackupTarget(root())
        var stop = false
        val listing = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> {
                stop = true
                return inner.list(dir)
            }
        }
        val r = engine(listing).run(listOf(a), BackupControl(stop = { stop }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(0, r.copied)
        assertEquals(emptyList<String>(), filesAt(root()))
    }

    @Test
    fun aFileWithTheSameNameAndSizeButOtherBytesIsNotCalledAlreadyThere() {
        // No ledger row for it (a lost ledger, an old backup): the drive's file is another photo of the same size.
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        root().under("2026", "12").mkdirs()
        val other = ByteArray(100) { (it + 9).toByte() }
        root().under("2026", "12", "IMG_1.jpg").writeBytes(other)
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.copied)
        assertEquals(0, r.alreadyThere)
        assertArrayEquals("the file that was there is never touched", other, root().under("2026", "12", "IMG_1.jpg").readBytes())
        assertArrayEquals(phone.content(1), root().under("2026", "12", "IMG_1 (1).jpg").readBytes())
    }

    @Test
    fun aSameSizeEditWithNoLedgerRowIsCopiedNotTakenForTheOldCopy() {
        val a = phone.add(1, size = 100)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        ledger.clear(target.id)
        // Rotated since: the same size, other bytes.
        phone.put(1, ByteArray(100) { (it * 5 + 3).toByte() })
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.copied)
        assertEquals(2, filesAt(root()).size)
    }

    @Test
    fun theCopyOnTheDriveIsReadAndComparedBeforeItIsCalledThere() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        ledger.clear(target.id)
        phone.opens.clear()
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.alreadyThere)
        assertEquals("the phone's file is read once for the comparison", listOf(1L), phone.opens)
    }

    @Test
    fun aStopWhileComparingEndsTheRunAndRecordsNothing() {
        val a = phone.add(1)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        ledger.clear(target.id)
        var asked = 0
        // The first ask is the run's own, before the file; the next one comes while the two copies are being read.
        val r = engine(target).run(listOf(a), BackupControl(stop = { ++asked > 1 }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertTrue(ledger.records(target.id).isEmpty())
        assertEquals(1, filesAt(root()).size)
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

    /** Files in a real folder, read-only, as the phone's library is to the backup. */
    private class PhoneFolder(val dir: File) : SourceReader {
        fun add(id: Long, size: Int, modifiedMs: Long = 1_700_000_000_000L): BackupSource {
            val f = File(dir, "IMG_$id.jpg")
            f.writeBytes(ByteArray(size) { (it + id.toInt()).toByte() })
            f.setLastModified(modifiedMs)
            return BackupSource("DCIM/Camera/IMG_$id.jpg", f.name, "DCIM/Camera/", size.toLong(), modifiedMs, 1_798_106_400_000L - id, id, "image/jpeg")
        }

        override fun open(source: BackupSource): java.io.InputStream? = File(dir, source.name).takeIf { it.isFile }?.inputStream()

        /** Every file with its size, modified time and a checksum of its bytes. */
        fun snapshot(): List<String> = dir.walkTopDown().sorted().map {
            "${it.relativeTo(dir).path} ${if (it.isFile) it.length() else -1} ${it.lastModified()} ${if (it.isFile) it.readBytes().contentHashCode() else 0}"
        }.toList()

        fun lock() {
            dir.walkBottomUp().forEach { it.setWritable(false) }
        }

        fun unlock() {
            dir.walkTopDown().forEach { it.setWritable(true) }
        }
    }

    @Test
    fun theEngineLeavesTheFilesOfThePhoneAsTheyWereThroughEveryKindOfRun() {
        val folder = File(tmp.root, "phone").also { it.mkdirs() }
        val phoneFolder = PhoneFolder(folder)
        val sources = (1L..4L).map { phoneFolder.add(it, 3_000 * it.toInt()) }
        val before = phoneFolder.snapshot()
        phoneFolder.lock()
        try {
            fun run(target: BackupTarget, control: BackupControl = BackupControl()) =
                BackupEngine(target, ledger, phoneFolder, BackupArrangement.BY_DATE, utc) { clock++ }.run(sources, control)
            // A run that goes through, one that is stopped, one that loses the drive, one with a copy that never verifies,
            // one killed in the middle of a file, and a second whole run over what is there.
            val target = FaultyTarget(FileBackupTarget(root()))
            run(target, BackupControl(stop = { target.started.size >= 2 }))
            target.unavailableAtFile = target.started.size + 2
            run(target)
            target.wrongSizeOnFinish = 2
            run(target)
            target.killAfterBytes = 100
            try {
                run(target)
            } catch (e: SimulatedKill) {
                target.restart()
            }
            run(target)
            run(FileBackupTarget(File(tmp.root, "second").also { it.mkdirs() }))
            assertTrue("the backup copied something", filesAt(root()).isNotEmpty())
        } finally {
            phoneFolder.unlock()
        }
        assertEquals(before, phoneFolder.snapshot())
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
        val target = FaultyTarget(FileBackupTarget(root()))
        // Stop as the second file is begun: the first is whole, the second is thrown away, the third is never looked at.
        val r = engine(target).run(files, BackupControl(stop = { target.started.size >= 2 }))
        assertEquals(BackupEnd.Stopped, r.end)
        assertEquals(1, r.copied)
        assertEquals(2, r.remaining)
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
    fun aTryCutShortByAStopOrAHoldIsNotMadeAgainNorCountedAsFailed() {
        for (byHold in listOf(false, true)) {
            phone.opens.clear()
            var cut = false
            val inner = FileBackupTarget(File(tmp.root, "drive-$byHold").also { it.mkdirs() })
            val target = object : BackupTarget by inner {
                override fun startFile(dir: List<String>, tempName: String): TargetFile {
                    val file = inner.startFile(dir, tempName)
                    return object : TargetFile by file {
                        // What a halt does to an upload: its request fails, at the moment the run is stopped or held.
                        override fun finish(): Long {
                            cut = true
                            throw java.io.InterruptedIOException("cut short")
                        }
                    }
                }
            }
            val control = if (byHold) BackupControl(hold = { cut }) else BackupControl(stop = { cut })
            val r = engine(target).run(listOf(phone.add(if (byHold) 11 else 1), phone.add(if (byHold) 12 else 2)), control)
            assertEquals(if (byHold) BackupEnd.VaultImportOpen else BackupEnd.Stopped, r.end)
            assertEquals(0, r.failed)
            assertEquals("read once, not a second time after the cut", 1, phone.opens.size)
        }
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

    // ---- review fixes

    @Test
    fun aFileEditedInPlaceKeepingItsSizeIsCopiedAgainOnADriveThatKeepsNoTimes() {
        // A rotation or an EXIF date rewrite keeps the size; the drive keeps no modified time to tell them apart.
        val a = phone.add(1, size = 100, modifiedMs = 1_700_000_000_000L)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        val edited = a.copy(modifiedMs = a.modifiedMs + 90_000)
        phone.opens.clear()
        val r = engine(target).run(listOf(edited))
        assertEquals(1, r.copied)
        assertEquals(0, r.alreadyThere)
        assertEquals(listOf("2026/12/IMG_1 (1).jpg", "2026/12/IMG_1.jpg"), filesAt(root()))
        assertEquals(edited.modifiedMs, ledger.records(target.id).getValue(a.key).modifiedMs)
        assertEquals("2026/12/IMG_1 (1).jpg", ledger.records(target.id).getValue(a.key).destPath)
    }

    @Test
    fun aCopyDeletedFromTheDriveIsCopiedAgain() {
        val a = phone.add(1)
        val b = phone.add(2, dateMs = a.dateMs - 5_000)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a, b))
        root().under("2026", "12", "IMG_1.jpg").delete()
        phone.opens.clear()
        val r = engine(target).run(listOf(a, b))
        assertEquals(1, r.copied)
        assertEquals(listOf(1L), phone.opens)
        assertEquals(listOf("2026/12/IMG_1.jpg", "2026/12/IMG_2.jpg"), filesAt(root()))
    }

    @Test
    fun aCopyCutShortOnTheDriveIsCopiedAgainAndTheShortOneIsLeftAlone() {
        val a = phone.add(1, size = 100)
        val target = FileBackupTarget(root())
        engine(target).run(listOf(a))
        root().under("2026", "12", "IMG_1.jpg").writeBytes(ByteArray(10))
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.copied)
        assertEquals(10, root().under("2026", "12", "IMG_1.jpg").length().toInt())
        assertEquals(100, root().under("2026", "12", "IMG_1 (1).jpg").length().toInt())
    }

    @Test
    fun theLedgerIsCheckedWithOneListingPerFolder() {
        val files = (1L..6L).map { phone.add(it, size = 50, dateMs = 1_798_106_400_000L - it) }
        val inner = FileBackupTarget(root())
        engine(inner).run(files)
        var listings = 0
        val counting = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> {
                listings++
                return inner.list(dir)
            }
        }
        val r = engine(counting).run(files)
        assertEquals(0, r.copied)
        assertEquals("six files in one month folder", 1, listings)
    }

    @Test
    fun aDriveThatSaysNoSizesIsBelievedAndNothingIsCopiedTwice() {
        val a = phone.add(1)
        val inner = FileBackupTarget(root())
        engine(inner).run(listOf(a))
        val noSizes = object : BackupTarget by inner {
            override fun list(dir: List<String>): List<TargetEntry> = inner.list(dir).map { it.copy(sizeBytes = -1) }
        }
        assertEquals(0, engine(noSizes).run(listOf(a)).copied)
    }

    @Test
    fun aCopyThatReadsBackDifferentlyIsRetriedAndThenFine() {
        val a = phone.add(1, size = 5_000)
        val target = FaultyTarget(FileBackupTarget(root()))
        target.corruptReadBacks = 1
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.copied)
        assertEquals(0, r.failed)
        assertEquals(2, target.started.size)
        assertArrayEquals(phone.content(1), root().under("2026", "12", "IMG_1.jpg").readBytes())
    }

    @Test
    fun aCopyThatNeverReadsBackRightIsFailedAndLeavesNothingUnderItsName() {
        val a = phone.add(1, size = 5_000)
        val target = FaultyTarget(FileBackupTarget(root()))
        target.corruptReadBacks = 2
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.failed)
        assertEquals(0, r.copied)
        assertTrue(filesAt(root()).isEmpty())
        assertNull(ledger.records(target.id)[a.key])
    }

    @Test
    fun aDriveThatCannotGiveTheCopyBackLeavesItUnchecked() {
        val target = FaultyTarget(FileBackupTarget(root()))
        target.noReadBack = true
        val r = engine(target).run(listOf(phone.add(1)))
        assertEquals(1, r.failed)
        assertTrue(filesAt(root()).isEmpty())
    }

    @Test
    fun aFailureToSyncFailsTheFileAndTheLedgerDoesNotSayItIsDone() {
        val a = phone.add(1)
        val target = FaultyTarget(FileBackupTarget(root()))
        target.syncFailures = 2
        val r = engine(target).run(listOf(a))
        assertEquals(1, r.failed)
        assertNull(ledger.records(target.id)[a.key])
        assertTrue(filesAt(root()).isEmpty())
        // The drive is fine next time.
        assertEquals(1, engine(target).run(listOf(a)).copied)
    }

    @Test
    fun aFileTheDriveRefusesForItsSizeIsNotRetriedAndIsRememberedUntilItChanges() {
        val big = phone.add(1, size = 400)
        val small = phone.add(2, size = 100, dateMs = big.dateMs - 5_000)
        val target = FaultyTarget(FileBackupTarget(root()))
        target.tooBigAtFile = 1
        val r = engine(target).run(listOf(big, small))
        assertEquals(1, r.skipped)
        assertEquals(0, r.failed)
        assertEquals(1, r.copied)
        assertEquals("the big file was tried once", listOf(1L, 2L), phone.opens)
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(listOf("2026/12/IMG_2.jpg"), filesAt(root()))
        // The next run does not even open it.
        phone.opens.clear()
        val again = engine(target).run(listOf(big, small))
        assertEquals(0, again.skipped)
        assertTrue(phone.opens.isEmpty())
        // Edited, it is looked at again.
        val edited = big.copy(modifiedMs = big.modifiedMs + 1)
        target.tooBigAtFile = null
        assertEquals(1, engine(target).run(listOf(edited, small)).copied)
    }

    @Test
    fun onceAFileIsTooBigEveryBiggerOneIsLeftAloneWithoutCopyingIt() {
        val first = phone.add(1, size = 500, dateMs = 1_798_106_400_000L)
        val second = phone.add(2, size = 900, dateMs = first.dateMs - 1_000)
        val third = phone.add(3, size = 200, dateMs = first.dateMs - 2_000)
        val target = FaultyTarget(FileBackupTarget(root()))
        target.tooBigAtFile = 1
        val r = engine(target).run(listOf(first, second, third))
        assertEquals(2, r.skipped)
        assertEquals(1, r.copied)
        assertEquals(listOf(1L, 3L), phone.opens)
        assertEquals(setOf(first.key, second.key), ledger.skipped(target.id).keys)
    }

    @Test
    fun aPhoneWithNoRoomForTheLedgerEndsTheRunWithItsOwnReasonAndTouchesNothing() {
        ledger.room = false
        val target = FaultyTarget(FileBackupTarget(root()))
        val r = engine(target).run(listOf(phone.add(1)))
        assertEquals(BackupEnd.PhoneFull, r.end)
        assertTrue(target.started.isEmpty())
        assertTrue(phone.opens.isEmpty())
    }

    @Test
    fun aLedgerThatFillsUpMidRunEndsItWithoutALostFile() {
        val files = (1L..3L).map { phone.add(it, dateMs = 1_798_106_400_000L - it * 1_000) }
        ledger.fullAfterRecords = 1
        val target = FileBackupTarget(root())
        val r = engine(target).run(files)
        assertEquals(BackupEnd.PhoneFull, r.end)
        assertEquals(1, r.copied)
        // The second file reached the drive but not the ledger: the next run finds it there and does not copy it twice.
        ledger.fullAfterRecords = null
        val again = engine(target).run(files)
        assertEquals(BackupEnd.Complete, again.end)
        assertEquals(1, again.copied)
        assertEquals(1, again.alreadyThere)
        assertEquals(3, filesAt(root()).size)
    }

    @Test
    fun aWriteProtectedDriveEndsTheRunAsReadOnlyNotAsUnplugged() {
        val target = FaultyTarget(FileBackupTarget(root()))
        target.readOnlyAtFile = 1
        val r = engine(target).run(listOf(phone.add(1), phone.add(2)))
        assertEquals(BackupEnd.ReadOnly, r.end)
        assertEquals(0, r.failed)
    }

    @Test
    fun foldersThatDifferOnlyByCaseAreOneFolderAndTheirNamesDoNotClash() {
        val one = phone.add(1, name = "IMG_7.jpg", path = "DCIM/Camera/", size = 100)
        val two = phone.add(2, name = "IMG_7.jpg", path = "dcim/camera/", size = 120, dateMs = one.dateMs - 1_000)
        val target = FileBackupTarget(root())
        val r = engine(target, BackupArrangement.MIRROR).run(listOf(one, two))
        assertEquals(2, r.copied)
        assertEquals(0, r.failed)
        assertEquals(setOf("IMG_7.jpg", "IMG_7 (1).jpg"), root().under("DCIM", "Camera").list()!!.toSet())
    }

    @Test
    fun anUnfinishedVaultImportHoldsTheRunBeforeAnythingIsRead() {
        val target = FaultyTarget(FileBackupTarget(root()))
        val r = engine(target).run(listOf(phone.add(1)), BackupControl(hold = { true }))
        assertEquals(BackupEnd.VaultImportOpen, r.end)
        assertTrue(phone.opens.isEmpty())
        assertTrue(target.started.isEmpty())
    }

    @Test
    fun aVaultImportThatStartsMidRunStopsTheCopyingAndLeavesNoPartialFile() {
        val files = (1L..3L).map { phone.add(it, size = 2_000, dateMs = 1_798_106_400_000L - it * 1_000) }
        val target = FaultyTarget(FileBackupTarget(root()))
        val r = engine(target).run(files, BackupControl(hold = { target.started.size >= 2 }))
        assertEquals(BackupEnd.VaultImportOpen, r.end)
        assertEquals(1, r.copied)
        assertEquals(listOf("2026/12/IMG_1.jpg"), filesAt(root()))
    }

    private object BackupSpaceFixture {
        /** Room for the 1,000-byte file and the reserve, but not for the 5 MB one. */
        const val JUST_ENOUGH_FOR_SMALL = 1_000L + com.markfoundry.gallery.domain.BackupSpace.RESERVE_BYTES
    }
}
