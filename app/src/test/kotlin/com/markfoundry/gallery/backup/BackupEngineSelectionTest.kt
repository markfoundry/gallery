package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.DriveEngine
import com.markfoundry.sealedbucket.backup.FileBackupTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.domain.BackupArrangement
import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The engine over the sources the app's selection rule makes of the library ([BackupSelection], an app type): one name on two volumes,
 * and what "already there" means for it. The engine's other cases are in the package's BackupEngineTest.
 */
open class BackupEngineSelectionTest {
    /** The engine these cases run on: each runs on both. */
    internal open val on = DriveEngine.KOTLIN

    @get:Rule val tmp = TemporaryFolder()

    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private val utc = ZoneId.of("UTC")
    private var clock = 1_800_000_000_000L

    private fun root(): File = File(tmp.root, "drive").also { it.mkdirs() }

    private fun engine(target: BackupTarget) = on.of(target, ledger, phone, BackupArrangement.BY_DATE, utc) { clock++ }

    private fun File.under(vararg parts: String) = parts.fold(this) { f, p -> File(f, p) }

    private fun filesAt(root: File): List<String> = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()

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
}

class BackupEngineSelectionRustTest : BackupEngineSelectionTest() {
    override val on = DriveEngine.RUST
}
