package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Replace original" (owner request 12-25): backup first, verified write, never a truncated original. */
class ReplaceEngineTest {
    private val dir = Files.createTempDirectory("replace").toFile()
    private var now = 1_000_000L
    private val backups = OriginalBackups(File(dir, "originals")) { now }
    private val item: MediaItem = testItem(7)
    private val old = ByteArray(5_000) { (it * 7).toByte() }
    private val new = ByteArray(3_000) { (it * 13 + 1).toByte() }
    private val newFile = File(dir, "new.jpg").apply { writeBytes(new) }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** The photo in the library, as a file; every way a write can go wrong is a switch. */
    private inner class Phone : OriginalPort {
        val original = File(dir, "photo.jpg").apply { writeBytes(old) }
        override var canManage = true
        override var canReadLocation = true
        var granted = false
        var answer: Boolean? = true
        var asked = 0
        val writes = ArrayList<ByteArray>()
        val copies = ArrayList<Pair<String, ByteArray>>()
        var changed = 0
        var free = Long.MAX_VALUE

        /** Writes this many bytes, then throws: a write that dies half way (the file stays truncated). */
        var dieAfter: Int? = null

        /** Every write after the first dies too (putting the backup back fails). */
        var everyWriteDies = false

        /** The backup copy comes out different from the original (a read that changed under us). */
        var badCopy = false
        var decodesNew = true
        var readsBackWrong = false

        /** The screen that asked closes while the system dialog is up: the suspended ask is cancelled. */
        var cancelAsk = false

        /** Runs just before each real write (something the test needs to happen while the write is under way). */
        var onWrite: (() -> Unit)? = null

        override fun copyOriginal(item: MediaItem, to: File): Boolean {
            to.writeBytes(if (badCopy) old.copyOf(old.size - 1) else original.readBytes())
            return true
        }

        override fun fingerprint(item: MediaItem): Fingerprint? = if (original.isFile) Fingerprint.of(original) else null

        override fun overwrite(item: MediaItem, from: File) {
            if (!canManage && !granted) throw SecurityException("needs the system dialog")
            onWrite?.invoke()
            val bytes = from.readBytes()
            val cut = dieAfter
            if (cut != null && (writes.isEmpty() || everyWriteDies)) {
                original.writeBytes(bytes.copyOf(minOf(cut, bytes.size)))
                writes += bytes
                throw IOException("storage went away")
            }
            original.writeBytes(if (readsBackWrong && writes.isEmpty()) bytes.copyOf(bytes.size - 1) else bytes)
            writes += bytes
        }

        override suspend fun ask(items: List<MediaItem>): Boolean? {
            asked++
            if (cancelAsk) throw CancellationException("the screen closed")
            if (answer == true) granted = true
            return answer
        }

        override fun decodes(file: File, mime: String) = decodesNew
        override fun originalDecodes(item: MediaItem) = original.length() > 0
        override fun freeBytes() = free

        override fun saveAsCopy(item: MediaItem, file: File, name: String): Boolean {
            copies += name to file.readBytes()
            return true
        }

        override fun changed(item: MediaItem) {
            changed++
        }
    }

    private val phone = Phone()
    private val engine = ReplaceEngine(phone, backups)

    private fun replace(keep: Boolean = true, ask: Boolean = true) = runBlocking { engine.replace(item, newFile, keep, ask) }

    @Test
    fun aReplaceWritesTheNewBytesInTheSameFileAndKeepsTheOldOnesForUndo() {
        val r = replace()
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), r)
        assertArrayEquals(new, phone.original.readBytes())
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertTrue(engine.canUndo(item.id))
        assertEquals(1, phone.changed)
        assertEquals(0, phone.asked)
    }

    @Test
    fun aSecondReplaceInsideTheHourStillKeepsTheCameraOriginalForUndo() {
        // Replace, then Remove location (or another edit) on the same photo: the kept file used to become edit one and the original was gone.
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        now += 10 * 60_000L
        val second = ByteArray(2_000) { (it * 5 + 3).toByte() }
        val r = runBlocking { engine.replace(item, File(dir, "second.jpg").apply { writeBytes(second) }) }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), r)
        assertArrayEquals(second, phone.original.readBytes())
        assertArrayEquals("the backup is still the camera original", old, backups.keptFile(item.id).readBytes())
        assertEquals(Fingerprint.of(File(dir, "second.jpg")), backups.note(item.id)!!.target)
        assertEquals("the hour starts again", now, backups.note(item.id)!!.atMs)
        assertTrue(backups.note(item.id)!!.chained)
        // Undo goes back past the first edit as well, and says so.
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false, pastEarlierReplace = true), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun anUndoOfASingleReplaceDoesNotSayItWentPastAnEarlierOne() {
        replace()
        assertFalse(backups.note(item.id)!!.chained)
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false, pastEarlierReplace = false), runBlocking { engine.undo(item) })
    }

    @Test
    fun theChainedMarkSurvivesAStartAfterAWriteTheAppDiedIn() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        phone.original.writeBytes(second.readBytes())
        runBlocking { engine.recover(now) }
        assertTrue(backups.note(item.id)!!.chained)
    }

    /** A first replace, an hour-less wait, and the photo as the second replace finds it (the first edit); [second] is what it would write. */
    private fun firstReplaceThenSecondBytes(): File {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        now += 10 * 60_000L
        return File(dir, "second.jpg").apply { writeBytes(ByteArray(2_000) { (it * 5 + 3).toByte() }) }
    }

    private fun assertCameraOriginalStillUndoable() {
        assertArrayEquals("the kept file is still the camera original", old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertTrue(engine.canUndo(item.id))
        assertFalse(backups.pendingFile(item.id).exists())
        phone.cancelAsk = false
        phone.canManage = true
        assertTrue(runBlocking { engine.undo(item) } is ReplaceOutcome.Replaced)
        assertArrayEquals(old, phone.original.readBytes())
    }

    /** What swap leaves on disk the moment a second replace starts writing: the first edit as the pending copy, the camera original still kept. */
    private fun secondReplaceStartedWriting(second: File, noPending: Boolean = false) {
        val older = backups.kept(item.id)!!
        backups.prepare(item.id)!!.writeBytes(phone.original.readBytes())
        backups.begin(
            BackupNote(item.id, false, item.mime, item.name, item.relativePath, Fingerprint.of(phone.original), Fingerprint.of(second), BackupState.WRITING, 0, older = older),
        )
        if (noPending) backups.pendingFile(item.id).delete()
    }

    @Test
    fun aSecondReplaceCancelledInTheSystemDialogKeepsTheCameraOriginalForUndo() {
        val second = firstReplaceThenSecondBytes()
        // The app was restarted since: no media management, so the system dialog shows, and the viewer closes while it is up.
        phone.canManage = false
        phone.cancelAsk = true
        assertThrows(CancellationException::class.java) { runBlocking { engine.replace(item, second) } }
        assertArrayEquals("the photo was not touched", new, phone.original.readBytes())
        assertTrue("Undo is back at once, before any restart", engine.canUndo(item.id))
        runBlocking { engine.recover(now) }
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aDateWriteCancelledInTheSystemDialogKeepsTheCameraOriginalForUndo() {
        val second = firstReplaceThenSecondBytes()
        phone.canManage = false
        phone.cancelAsk = true
        assertThrows(CancellationException::class.java) { runBlocking { engine.replace(item, second, keep = false) } }
        assertTrue("Undo is back at once, before any restart", engine.canUndo(item.id))
        runBlocking { engine.recover(now) }
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun atStartASecondReplaceTheAppDiedInKeepsTheCameraOriginalWhenNothingWasWritten() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        assertEquals(0, runBlocking { engine.recover(now) })
        assertArrayEquals(new, phone.original.readBytes())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun atStartASecondReplaceThatLandedKeepsTheCameraOriginalAndNamesTheNewBytes() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        phone.original.writeBytes(second.readBytes())
        assertEquals(0, runBlocking { engine.recover(now) })
        assertEquals(Fingerprint.of(second), backups.note(item.id)!!.target)
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun atStartASecondReplaceCutShortPutsTheFirstEditBackAndKeepsTheCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        phone.original.writeBytes(second.readBytes().copyOf(100))
        assertEquals(1, runBlocking { engine.recover(now) })
        assertArrayEquals("the first edit is back", new, phone.original.readBytes())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun theSweepKeepsTheCameraOriginalOfAWriteWhoseCopyIsGone() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second, noPending = true)
        assertTrue(backups.sweep().isEmpty())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun anEarlierBackupAnHourOldDoesNotComeBackFromAWriteNote() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        phone.original.writeBytes(second.readBytes())
        now += OriginalBackups.KEEP_MS
        runBlocking { engine.recover(now) }
        // The camera original was past its hour: the write that landed keeps the first edit, as a replace of a photo with no backup does.
        assertArrayEquals(new, backups.keptFile(item.id).readBytes())
        assertEquals(Fingerprint.of(second), backups.note(item.id)!!.target)
    }

    @Test
    fun aKeptBackupWhoseFileIsNotWhatTheNoteSaysIsNotTrustedAsTheCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        backups.keptFile(item.id).writeBytes(byteArrayOf(1, 2, 3))
        runBlocking { engine.recover(now) }
        assertFalse(engine.canUndo(item.id))
        assertArrayEquals(new, phone.original.readBytes())
    }

    @Test
    fun aSecondReplaceWhoseNoteCannotBeSavedNeverReplacesTheKeptCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        // The final note cannot be written (its temp name is taken by a folder) once the new bytes are in.
        phone.onWrite = { File(backups.dir, "${item.id}.json.tmp").mkdir() }
        val r = runBlocking { engine.replace(item, second) }
        assertEquals("the write counts, but no Undo is promised", ReplaceOutcome.Replaced(item, undoable = false), r)
        assertArrayEquals(second.readBytes(), phone.original.readBytes())
        assertArrayEquals("the camera original is still kept", old, backups.keptFile(item.id).readBytes())
        assertTrue("the first edit waits next to it", backups.pendingFile(item.id).exists())
        // The next start finishes the job.
        File(backups.dir, "${item.id}.json.tmp").delete()
        runBlocking { engine.recover(now) }
        assertEquals(Fingerprint.of(second), backups.note(item.id)!!.target)
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aPendingCopyLeftBesideAKeptNoteIsSweptAndTheKeptFileStays() {
        val second = firstReplaceThenSecondBytes()
        assertTrue(runBlocking { engine.replace(item, second) } is ReplaceOutcome.Replaced)
        backups.prepare(item.id)!!.writeBytes(new)
        assertTrue(backups.sweep().isEmpty())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aSecondReplaceAfterAnotherAppChangedThePhotoStartsFreshAndKeepsThatChange() {
        val second = firstReplaceThenSecondBytes()
        // Another app rewrote the photo in between: the kept file is no longer this photo's history, and Undo must not throw that change away.
        val other = ByteArray(4_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, second) })
        assertArrayEquals(other, backups.keptFile(item.id).readBytes())
        assertTrue(runBlocking { engine.undo(item) } is ReplaceOutcome.Replaced)
        assertArrayEquals(other, phone.original.readBytes())
    }

    private val dated = ByteArray(3_100) { (it * 11 + 2).toByte() }

    private fun secondReplaceAfterwards(): ByteArray {
        val second = File(dir, "afterwards.jpg").apply { writeBytes(ByteArray(2_500) { (it * 17 + 5).toByte() }) }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, second) })
        return second.readBytes()
    }

    @Test
    fun aDateWrittenIntoThePhotoKeepsTheChainSoTheNextReplaceKeepsTheCameraOriginal() {
        firstReplaceThenSecondBytes()
        // Edit date, Write to the file: this app rewrites the photo (no Undo of its own) and the kept backup follows.
        val datedFile = File(dir, "dated.jpg").apply { writeBytes(dated) }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.replace(item, datedFile, keep = false) })
        assertEquals(Fingerprint.of(datedFile), backups.note(item.id)!!.target)
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertFalse(backups.pendingFile(item.id).exists())
        // Remove location (or another edit) afterwards: the camera original is still the kept file.
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aDateWriteTheAppDiedInAfterTheLastByteKeepsTheChainToo() {
        val second = firstReplaceThenSecondBytes()
        val datedFile = File(dir, "dated.jpg").apply { writeBytes(dated) }
        secondReplaceStartedWriting(datedFile)
        phone.original.writeBytes(dated)
        runBlocking { engine.recover(now) }
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
        assertTrue(second.isFile)
    }

    @Test
    fun aTurnInPlaceIsFollowedByTheKeptBackupSoTheNextReplaceKeepsTheCameraOriginal() {
        firstReplaceThenSecondBytes()
        val before = Fingerprint.of(phone.original)
        phone.original.writeBytes(dated)
        engine.followWrite(item, before)
        assertEquals(Fingerprint.of(File(dir, "dated.jpg").apply { writeBytes(dated) }), backups.note(item.id)!!.target)
        assertEquals("the hour does not restart for a turn", 1_000_000L, backups.note(item.id)!!.atMs)
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aChangeFromAnotherAppIsNotFollowedAndAnUnchangedPhotoIsLeftAlone() {
        firstReplaceThenSecondBytes()
        val target = backups.note(item.id)!!.target
        // Another app changed it first: what this app saw "before" is not what the backup was made for.
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        val other = Fingerprint.of(phone.original)
        phone.original.writeBytes(dated)
        engine.followWrite(item, other)
        assertEquals(target, backups.note(item.id)!!.target)
        // A turn that did not change the bytes (put back, or refused) moves nothing.
        phone.original.writeBytes(new)
        engine.followWrite(item, Fingerprint.of(phone.original))
        assertEquals(target, backups.note(item.id)!!.target)
    }

    @Test
    fun anUndoTheAppDiedInAfterTheLastByteLeavesNothingToUndo() {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        val older = backups.kept(item.id)!!
        // Undo was writing the kept original back; it landed, and the app died before the files were cleared.
        backups.prepare(item.id)!!.writeBytes(phone.original.readBytes())
        backups.begin(BackupNote(item.id, false, item.mime, item.name, item.relativePath, Fingerprint.of(phone.original), older.original, BackupState.WRITING, 0, older = older))
        phone.original.writeBytes(old)
        runBlocking { engine.recover(now) }
        assertFalse(engine.canUndo(item.id))
        assertTrue(backups.dir.listFiles()!!.isEmpty())
        assertArrayEquals(old, phone.original.readBytes())
    }

    @Test
    fun aWriteThatDiesHalfWayPutsTheOriginalBackAndNeverLeavesItTruncated() {
        phone.dieAfter = 1_000
        val r = replace()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.RESTORED), r)
        assertTrue((r as ReplaceOutcome.Failed).untouched)
        assertArrayEquals(old, phone.original.readBytes())
        // Nothing is kept: there is nothing to undo.
        assertFalse(engine.canUndo(item.id))
        assertFalse(backups.pendingFile(item.id).exists())
        assertTrue(phone.copies.isEmpty())
    }

    @Test
    fun aWriteThatReadsBackWrongIsPutBackToo() {
        phone.readsBackWrong = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.RESTORED), replace())
        assertArrayEquals(old, phone.original.readBytes())
    }

    @Test
    fun whenTheOriginalCannotBePutBackItsBytesAreSavedAsANewItem() {
        phone.dieAfter = 10
        phone.everyWriteDies = true
        val r = replace()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.SAVED_AS_COPY), r)
        assertFalse((r as ReplaceOutcome.Failed).untouched)
        assertEquals("IMG_7_original.jpg", phone.copies.single().first)
        assertArrayEquals(old, phone.copies.single().second)
    }

    @Test
    fun nothingIsTouchedWithoutAGoodBackupRoomOrAnOpeningNewFile() {
        phone.badCopy = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.BACKUP), replace())
        phone.badCopy = false
        phone.free = old.size.toLong()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.NO_SPACE), replace())
        phone.free = Long.MAX_VALUE
        phone.decodesNew = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.BAD_OUTPUT), replace())
        phone.decodesNew = true
        File(dir, "empty.jpg").apply { writeBytes(ByteArray(0)) }.let {
            assertEquals(ReplaceOutcome.Failed(ReplaceProblem.BAD_OUTPUT), runBlocking { engine.replace(item, it) })
        }
        assertTrue(phone.writes.isEmpty())
        assertArrayEquals(old, phone.original.readBytes())
        assertFalse(backups.pendingFile(item.id).exists())
    }

    @Test
    fun withoutLocationAccessTheOriginalIsNeverRewritten() {
        phone.canReadLocation = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.LOCATION_HIDDEN), replace())
        assertTrue(phone.writes.isEmpty())
    }

    @Test
    fun withoutMediaManagementTheSystemIsAskedOnceAndANoChangesNothing() {
        phone.canManage = false
        phone.answer = false
        assertEquals(ReplaceOutcome.Declined, replace())
        assertEquals(1, phone.asked)
        assertArrayEquals(old, phone.original.readBytes())
        assertNull(backups.note(item.id))
        phone.answer = null
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.COULD_NOT_ASK), replace())
        // A batch asks for everything first, so one item never opens a dialog of its own.
        phone.answer = true
        assertEquals(ReplaceOutcome.NeedsAccess, replace(ask = false))
        assertEquals(2, phone.asked)
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        assertEquals(3, phone.asked)
    }

    @Test
    fun undoPutsTheOriginalBackAndDeletesTheBackup() {
        replace()
        val r = runBlocking { engine.undo(item) }
        assertTrue(r is ReplaceOutcome.Replaced)
        assertArrayEquals(old, phone.original.readBytes())
        assertFalse(engine.canUndo(item.id))
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun anUndoThatFailsKeepsTheEditAndCanBeTriedAgain() {
        replace()
        phone.dieAfter = 100
        phone.everyWriteDies = false
        phone.writes.clear()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.RESTORED), runBlocking { engine.undo(item) })
        assertArrayEquals(new, phone.original.readBytes())
        assertTrue(engine.canUndo(item.id))
        phone.dieAfter = null
        assertTrue(runBlocking { engine.undo(item) } is ReplaceOutcome.Replaced)
        assertArrayEquals(old, phone.original.readBytes())
    }

    @Test
    fun aBackupLastsAnHourThenUndoIsGoneAndTheSweepDeletesIt() {
        replace()
        now += OriginalBackups.KEEP_MS - 1
        assertTrue(engine.canUndo(item.id))
        now += 1
        assertFalse(engine.canUndo(item.id))
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.GONE), runBlocking { engine.undo(item) })
        assertArrayEquals(new, phone.original.readBytes())
        assertTrue(backups.sweep().isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aDamagedBackupIsNeverWrittenOverThePhoto() {
        replace()
        backups.keptFile(item.id).writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.GONE), runBlocking { engine.undo(item) })
        assertArrayEquals(new, phone.original.readBytes())
    }

    @Test
    fun atStartAWriteTheAppDiedInIsPutRight() {
        // The app died half way through writing: the note says WRITING and the original is cut short.
        val before = Fingerprint.of(phone.original)
        backups.prepare(item.id)!!.writeBytes(old)
        backups.begin(BackupNote(item.id, false, item.mime, item.name, item.relativePath, before, Fingerprint.of(newFile), BackupState.WRITING, 0))
        phone.original.writeBytes(new.copyOf(100))
        assertEquals(1, runBlocking { engine.recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
        assertNull(backups.note(item.id))

        // It died after the last byte: the new bytes stay, and Undo still has the old ones.
        backups.prepare(item.id)!!.writeBytes(old)
        backups.begin(BackupNote(item.id, false, item.mime, item.name, item.relativePath, before, Fingerprint.of(newFile), BackupState.WRITING, 0))
        phone.original.writeBytes(new)
        assertEquals(0, runBlocking { engine.recover(now) })
        assertTrue(engine.canUndo(item.id))
    }

    @Test
    fun atStartAWriteThatCannotBeRewrittenIsSavedAsACopyInstead() {
        phone.canManage = false
        val before = Fingerprint.of(phone.original)
        backups.prepare(item.id)!!.writeBytes(old)
        backups.begin(BackupNote(item.id, false, item.mime, item.name, item.relativePath, before, Fingerprint.of(newFile), BackupState.WRITING, 0))
        phone.original.writeBytes(new.copyOf(10))
        runBlocking { engine.recover(now) }
        assertEquals(0, phone.asked)
        assertArrayEquals(old, phone.copies.single().second)
        assertNull(backups.note(item.id))
    }

    @Test
    fun copyNamesKeepTheExtension() {
        assertEquals("IMG_1_original.jpg", CopyNames.original("IMG_1.jpg"))
        assertEquals("clip_copy.mp4", CopyNames.copy("clip.mp4"))
        assertEquals("noext_copy", CopyNames.copy("noext"))
        assertEquals(".hidden_copy", CopyNames.copy(".hidden"))
    }
}
