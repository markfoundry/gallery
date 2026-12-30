package com.markfoundry.gallery.data.drive

import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.FileBackupTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.domain.BackupArrangement
import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The copies a backup made sit in "Photos backup", under the date or under the phone's own folders, and a folder the user
 * blurred on the phone has to stay blurred there. The fixtures are real: a run of the engine into a folder, then the
 * ledger it wrote and the paths it made.
 */
class BackupCopiesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ext = "content://com.android.externalstorage.documents"
    private val tree = "$ext/tree/1234-ABCD%3A"
    private val private = "Pictures/Private/"
    private val blurred = PrivateFolders(keys = setOf(private))
    private val phone = MemoryPhone()
    private val utc = ZoneId.of("UTC")

    private class Backup(val ledger: MemoryLedger, val target: FileBackupTarget, val root: File)

    private fun runBackup(arrangement: BackupArrangement): Backup {
        val root = File(tmp.root, arrangement.name).also { it.mkdirs() }
        val ledger = MemoryLedger()
        val target = FileBackupTarget(root)
        val sources = listOf(
            phone.add(1, name = "IMG_1.jpg", path = "DCIM/Camera/"),
            phone.add(2, name = "SECRET_2.jpg", path = private),
            phone.add(3, name = "SECRET_3.jpg", path = private),
        )
        assertEquals(3, BackupEngine(target, ledger, phone, arrangement, utc) { 1_800_000_000_000L }.run(sources).copied)
        return Backup(ledger, target, root)
    }

    private fun docIdsOf(b: Backup): List<String> =
        b.root.walkTopDown().filter { it.isFile }.map { "1234-ABCD:Photos backup/" + it.relativeTo(b.root).invariantSeparatorsPath }.sorted().toList()

    private fun copies(b: Backup, selected: Set<String> = setOf("DCIM/Camera/", private)) =
        BackupCopies.of(b.ledger.records(b.target.id).values, selected)

    @Test
    fun aMirrorCopyIsBlurredByTheFolderItCameFrom() {
        val b = runBackup(BackupArrangement.MIRROR)
        val c = copies(b)
        val ids = docIdsOf(b)
        assertEquals(3, ids.size)
        for (id in ids) {
            val key = c.folderKeyOf(tree, id, blurred)
            assertEquals("$id: ${if ("SECRET" in id) "private" else "camera"}", "SECRET" in id, blurred.isBlurred(key))
        }
    }

    @Test
    fun aByDateCopyIsBlurredByTheFolderTheLedgerSaysItCameFrom() {
        val b = runBackup(BackupArrangement.BY_DATE)
        val ids = docIdsOf(b)
        assertTrue("by date: ${ids}", ids.all { "/2026/12/" in it })
        val c = copies(b)
        for (id in ids) assertEquals(id, "SECRET" in id, blurred.isBlurred(c.folderKeyOf(tree, id, blurred)))
        assertEquals("DCIM/Camera/", c.folderKeyOf(tree, ids.single { "IMG_1" in it }, blurred))
        assertEquals(private, c.folderKeyOf(tree, ids.first { "SECRET_2" in it }, blurred))
    }

    @Test
    fun aKeyThatSharedANameWithAnotherVolumeStillNamesItsFolder() {
        val b = runBackup(BackupArrangement.BY_DATE)
        val rows = b.ledger.records(b.target.id).values.map { it.copy(key = it.key + "#7") }
        val c = BackupCopies.of(rows, setOf(private))
        assertTrue(blurred.isBlurred(c.folderKeyOf(tree, docIdsOf(b).first { "SECRET_2" in it }, blurred)))
    }

    @Test
    fun theBackupFolderCanSitInsideAPickedFolderAndHaveAnotherNumber() {
        val b = runBackup(BackupArrangement.BY_DATE)
        val c = copies(b)
        val inside = docIdsOf(b).first { "SECRET_2" in it }.replace("1234-ABCD:Photos backup/", "1234-ABCD:Backups/Photos backup (1)/")
        assertTrue(blurred.isBlurred(c.folderKeyOf(tree, inside, blurred)))
    }

    @Test
    fun aCopyTheLedgerDoesNotKnowIsJudgedByTheFoldersTheBackupTakes() {
        // Made by another phone, or the list was lost: a by-date copy cannot be told by its path, so it follows the backup's choice.
        val unknown = "1234-ABCD:Photos backup/2026/12/IMG_9.jpg"
        assertTrue("the backup takes a blurred folder", blurred.isBlurred(BackupCopies(emptyMap(), setOf("DCIM/Camera/", private)).folderKeyOf(tree, unknown, blurred)))
        assertFalse("it takes none", blurred.isBlurred(BackupCopies(emptyMap(), setOf("DCIM/Camera/")).folderKeyOf(tree, unknown, blurred)))
        // A mirror copy of an unknown file is in its own folder's path.
        val mirror = "1234-ABCD:Photos backup/Pictures/Private/IMG_9.jpg"
        assertTrue(blurred.isBlurred(BackupCopies(emptyMap(), setOf("DCIM/Camera/")).folderKeyOf(tree, mirror, blurred)))
    }

    @Test
    fun afterTheBlurIsLiftedForNowNothingIsBlurredAndNothingElseChanges() {
        val b = runBackup(BackupArrangement.BY_DATE)
        val shown = blurred.reveal(true)
        val c = copies(b)
        for (id in docIdsOf(b)) assertFalse(shown.isBlurred(c.folderKeyOf(tree, id, shown)))
    }

    @Test
    fun aFileOutsideAnyBackupFolderIsJudgedByItsOwnPathAsBefore() {
        val c = BackupCopies(emptyMap(), setOf(private))
        assertEquals("Pictures/Private/", c.folderKeyOf(tree, "1234-ABCD:Pictures/Private/a.jpg", blurred))
        assertEquals("DCIM/Camera/", c.folderKeyOf(tree, "1234-ABCD:DCIM/Camera/a.jpg", blurred))
        assertEquals("", c.folderKeyOf(tree, "1234-ABCD:a.jpg", blurred))
        // Not the storage provider: no path to read.
        assertEquals("", c.folderKeyOf("content://com.example.cloud/tree/x", "x:Photos backup/2026/12/a.jpg", blurred))
    }
}
