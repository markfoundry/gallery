package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The process dying at that point: an Error, so no `catch (Exception)` or cancellation handler of the engine sees it, like a kill. */
private class Died(message: String) : Error(message)

/** At most [most] bytes per read, as a provider's pipe hands them out: chunks that do not fall on page bounds. */
private class Trickle(input: InputStream, private val most: Int = 4_097) : FilterInputStream(input) {
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, most))
}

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
        private var canRead = true

        /** Asking for the location access throws (a failure nothing else in a settle would show). */
        var canReadThrows = false
        override var canReadLocation: Boolean
            get() {
                if (canReadThrows) throw IllegalStateException("the permission check failed")
                return canRead
            }
            set(value) {
                canRead = value
            }
        /**
         * A live write grant for the photo. Null: the one media management gets without a dialog in a session where the app already wrote.
         * Media management is no write access by itself: a power cut takes the grants away (false), it or not.
         */
        var granted: Boolean? = null

        /** Writes refused with SecurityException for want of a grant ([granted]). */
        var refusedWrites = 0
        var answer: Boolean? = true
        var asked = 0
        val writes = ArrayList<ByteArray>()
        val copies = ArrayList<Pair<String, ByteArray>>()
        var changed = 0
        var free = Long.MAX_VALUE

        /** Writes this many bytes, then throws: a write that dies half way (the file stays truncated). */
        var dieAfter: Int? = null

        /** Every put-back (a write from the pending copy) is cut at this many bytes, whatever the write before it left. */
        var putBackCut: Int? = null

        /** Every write after the first dies too (putting the backup back fails). */
        var everyWriteDies = false

        /** The backup copy comes out different from the original (a read that changed under us). */
        var badCopy = false
        var decodesNew = true
        var readsBackWrong = false

        /** The screen that asked closes while the system dialog is up: the suspended ask is cancelled. */
        var cancelAsk = false

        /** The answer to the dialog arrives just as the screen closes: access is granted, and the ask is cancelled. */
        var grantOnCancel = false

        /** The process is killed with the system dialog up, half way through a write, or after its last byte. */
        var dieInAsk = false
        var dieMidWrite = false
        var dieAfterLastByte = false

        /** Saving a copy throws (a query after the row was published). */
        var saveThrows = false

        /** Saving a copy throws AFTER the row is in the library (the query that follows its insert fails). */
        var saveThrowsAfterInsert = false

        /** Telling the library about a put-back throws, after the photo was put right. */
        var changedThrows = false

        /** Saving a copy of the original fails too. */
        var saveWorks = true

        /** A copy is written but reads back different (a power cut, a full card): the port removes it again and says no, as [CopyCheck] decides. */
        var saveLandsWrong = false

        /** Runs once, just before the next read of the photo's bytes (something else acts while a hash is under way). */
        var onFingerprint: (() -> Unit)? = null

        /** The dialog's answer comes from here (as in the app), so a dialog nobody answers ends by itself. */
        var dialog: DialogAnswer? = null

        /** Runs just before each real write (something the test needs to happen while the write is under way). */
        var onWrite: (() -> Unit)? = null

        /** The photo cannot be read through for a comparison (the provider is busy): a part of it comes, then the read fails. */
        var readFails = false

        /** The read for a comparison comes out one byte short and ends as if that were all. */
        var readShort = false

        /** The app's own folder has no room left: a copy of the photo into it fails part way. */
        var appFolderFull = false

        /** How many times the photo was copied into the app's own folder (each such copy holds its location). */
        var copiedIntoTheApp = 0

        override fun copyOriginal(item: MediaItem, to: File): Boolean {
            if (to.parentFile == backups.dir) {
                copiedIntoTheApp++
                if (appFolderFull) {
                    to.writeBytes(original.readBytes().copyOf(10))
                    throw IOException("write failed: ENOSPC (No space left on device)")
                }
            }
            to.writeBytes(if (badCopy) old.copyOf(old.size - 1) else original.readBytes())
            return true
        }

        override fun read(item: MediaItem): InputStream? {
            if (!original.isFile) return null
            val bytes = original.readBytes()
            if (readShort) return Trickle(bytes.copyOf(bytes.size - 1).inputStream())
            if (readFails) {
                return object : InputStream() {
                    private var at = 0

                    override fun read(): Int {
                        if (at >= 10) throw IOException("the provider went away")
                        return bytes[at++].toInt() and 0xFF
                    }
                }
            }
            return Trickle(bytes.inputStream())
        }

        override fun fingerprint(item: MediaItem): Fingerprint? {
            onFingerprint?.let {
                onFingerprint = null
                it()
            }
            return if (original.isFile) Fingerprint.of(original) else null
        }

        override fun overwrite(item: MediaItem, from: File) {
            if (!(granted ?: canManage)) {
                refusedWrites++
                throw SecurityException("needs a write grant")
            }
            onWrite?.invoke()
            val bytes = from.readBytes()
            if (dieMidWrite) {
                original.writeBytes(bytes.copyOf(minOf(100, bytes.size)))
                throw Died("killed half way through a write")
            }
            // A put-back (a write from the pending copy) can be cut at a size of its own: it leaves a start of the ORIGINAL's bytes, which can
            // be longer than the new file it replaced.
            val putBack = putBackCut != null && from.name.endsWith(".pending")
            val cut = if (putBack) putBackCut else dieAfter
            if (cut != null && (writes.isEmpty() || everyWriteDies || putBack)) {
                original.writeBytes(bytes.copyOf(minOf(cut, bytes.size)))
                writes += bytes
                throw IOException("storage went away")
            }
            original.writeBytes(if (readsBackWrong && writes.isEmpty()) bytes.copyOf(bytes.size - 1) else bytes)
            writes += bytes
        }

        override suspend fun ask(items: List<MediaItem>): Boolean? {
            asked++
            dialog?.let { d ->
                val r = d.await(d.open())
                if (r == true) granted = true
                return r
            }
            if (dieInAsk) throw Died("killed with the dialog up")
            if (cancelAsk) {
                if (grantOnCancel) granted = true
                throw CancellationException("the screen closed")
            }
            if (answer == true) granted = true
            return answer
        }

        override fun decodes(file: File, mime: String) = decodesNew
        override fun originalDecodes(item: MediaItem): Boolean {
            if (dieAfterLastByte) throw Died("killed after the last byte")
            return original.length() > 0
        }
        override fun freeBytes() = free

        /** Copies whose name contains this are refused (the library takes one name and not another: a folder rule, a name it will not number). */
        var refuseCopyNamed: String? = null

        override fun saveAsCopy(item: MediaItem, file: File, name: String): Boolean {
            if (saveThrows) throw IOException("the library query failed")
            if (refuseCopyNamed?.let { name.contains(it) } == true) return false
            if (saveThrowsAfterInsert) {
                copies += name to file.readBytes()
                throw IOException("the library query failed after the row was published")
            }
            if (!saveWorks) return false
            // The same decision the phone takes (VerifiedCopy): a copy is kept only when it reads back equal, else it is removed again.
            return VerifiedCopy.save(
                file,
                insert = { (name to file.readBytes()).also { copies += it } },
                readBack = { copy -> if (saveLandsWrong) Fingerprint(copy.second.size.toLong(), "00".repeat(32)) else Fingerprint.of(copy.second.inputStream()) },
                remove = { copy -> copies.remove(copy) },
            )
        }

        override fun changed(item: MediaItem) {
            if (changedThrows) throw IllegalStateException("the library could not be told")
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
    private fun secondReplaceStartedWriting(second: File) {
        val older = backups.kept(item.id)!!
        writeNote(phone.original.readBytes(), second, older)
    }

    /** What swap leaves on disk the moment it starts writing [edit] over a photo that holds [photo]: the pending copy, the copy of the new bytes, the write note. */
    private fun writeNote(photo: ByteArray, edit: File, older: BackupNote? = null, id: Long = item.id) {
        backups.prepare(id)!!.writeBytes(photo)
        assertTrue(backups.keepEdit(id, edit, Fingerprint.of(edit)))
        backups.begin(BackupNote(id, false, item.mime, item.name, item.relativePath, Fingerprint.of(photo.inputStream()), Fingerprint.of(edit), BackupState.WRITING, 0, older = older))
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
    fun anEarlierBackupAnHourOldDoesNotComeBackFromAWriteNote() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        phone.original.writeBytes(second.readBytes())
        // The camera original's hour is over, the hour of the write that landed is not.
        now += OriginalBackups.KEEP_MS - 5 * 60_000L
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
    fun aReplaceOverABackupThatNoLongerMatchesThePhotoWritesWithoutANewBackupAndTheCameraOriginalStays() {
        val second = firstReplaceThenSecondBytes()
        // Another app rewrote the photo in between: the kept file is no longer this photo's history. A landed write must not take the place of
        // the camera original (Remove location had promised Undo): this write makes no backup of its own, and says so.
        val other = ByteArray(4_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        val noteBefore = backups.note(item.id)
        assertEquals(BackupPlan.NONE, runBlocking { engine.backupFor(item) })
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.replace(item, second) })
        assertArrayEquals("the new bytes are in the photo", second.readBytes(), phone.original.readBytes())
        assertEquals("the kept note is untouched", noteBefore, backups.note(item.id))
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertFalse(backups.pendingFile(item.id).exists())
    }

    @Test
    fun theWayForwardAfterThatIsUndoWhichSavesTheKeptOriginalAsACopyAndFreesThePhoto() {
        val second = firstReplaceThenSecondBytes()
        val other = ByteArray(4_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertEquals("IMG_7_original.jpg", phone.copies.single().first)
        assertArrayEquals("the camera original is not lost", old, phone.copies.single().second)
        assertArrayEquals("that change is not thrown away", other, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, second) })
    }

    @Test
    fun aTurnWhoseFollowUpNoteCouldNotBeSavedLeavesTheCameraOriginalReachableThroughUndo() {
        val second = firstReplaceThenSecondBytes()
        // A real turn: the photo is rewritten, and the note that should follow it cannot be written (the same disk a kill before it leaves).
        val turned = ByteArray(2_900) { (it * 19 + 7).toByte() }
        runBlocking {
            engine.writeInPlace(item, { error("not refused") }) {
                phone.original.writeBytes(turned)
                File(backups.dir, "${item.id}.json.tmp").mkdir()
            }
        }
        File(backups.dir, "${item.id}.json.tmp").delete()
        assertTrue("the backup still looks usable", engine.canUndo(item.id))
        assertEquals("a Remove location now would not chain onto it", BackupPlan.NONE, runBlocking { engine.backupFor(item) })
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.replace(item, second) })
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertArrayEquals("the camera original is back as a copy", old, phone.copies.single().second)
        assertArrayEquals("the new photo is as it is", second.readBytes(), phone.original.readBytes())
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

    private fun died(block: () -> Unit) {
        try {
            block()
            fail("the process should have died there")
        } catch (_: Died) {
            // The disk is what the kill left. Nothing of this process survives: the next start has a new engine over the same folder.
        }
    }

    private fun restart() = ReplaceEngine(phone, OriginalBackups(backups.dir) { now })

    @Test
    fun aDateWriteTheAppDiedInAfterTheLastByteKeepsTheChainAndTheHourAsTheyWere() {
        firstReplaceThenSecondBytes()
        val datedFile = File(dir, "dated.jpg").apply { writeBytes(dated) }
        phone.dieAfterLastByte = true
        died { runBlocking { engine.replace(item, datedFile, keep = false) } }
        assertFalse("the write note says it makes no backup", backups.note(item.id)!!.keep)
        phone.dieAfterLastByte = false
        runBlocking { restart().recover(now) }
        val note = backups.note(item.id)!!
        assertEquals(Fingerprint.of(datedFile), note.target)
        assertFalse("a date write is not a chained replace", note.chained)
        assertEquals("a date write does not restart the hour of the original", 1_000_000L, note.atMs)
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aDateWriteTheAppDiedInOnAPhotoNeverReplacedLeavesNoBackup() {
        val datedFile = File(dir, "dated.jpg").apply { writeBytes(dated) }
        phone.dieAfterLastByte = true
        died { runBlocking { engine.replace(item, datedFile, keep = false) } }
        phone.dieAfterLastByte = false
        runBlocking { restart().recover(now) }
        assertArrayEquals(dated, phone.original.readBytes())
        assertFalse("a live date write makes no Undo backup, and neither does its recovery", engine.canUndo(item.id))
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aSecondReplaceKilledWithTheDialogUpKeepsTheCameraOriginalAtTheNextStart() {
        val second = firstReplaceThenSecondBytes()
        phone.canManage = false
        phone.dieInAsk = true
        died { runBlocking { engine.replace(item, second) } }
        assertEquals("the real swap left the write note", BackupState.WRITING, backups.note(item.id)!!.state)
        phone.dieInAsk = false
        phone.canManage = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(new, phone.original.readBytes())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aSecondReplaceKilledHalfWayThroughTheWriteIsPutBackAndKeepsTheCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        assertTrue("the photo is cut short", phone.original.length() < new.size)
        phone.dieMidWrite = false
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the first edit is back", new, phone.original.readBytes())
        assertTrue("a start of the second edit is ours: no copy of it", phone.copies.isEmpty())
        assertNoWriteLeftOver()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aSecondReplaceKilledAfterTheLastByteChainsAtTheNextStart() {
        val second = firstReplaceThenSecondBytes()
        phone.dieAfterLastByte = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieAfterLastByte = false
        runBlocking { restart().recover(now) }
        assertEquals(Fingerprint.of(second), backups.note(item.id)!!.target)
        assertTrue(backups.note(item.id)!!.chained)
        assertCameraOriginalStillUndoable()
    }

    /** Nothing a write keeps beside the photo while it runs is left once its note is settled. */
    private fun assertNoWriteLeftOver() {
        assertFalse("the copy of the new bytes goes with the write note", backups.editFile(item.id).exists())
        assertFalse(backups.pendingFile(item.id).exists())
        assertTrue(backups.note(item.id)?.state != BackupState.WRITING)
    }

    @Test
    fun aFirstReplaceKilledHalfWayThroughTheWriteIsPutBackWithNoCopy() {
        phone.dieMidWrite = true
        died { replace() }
        phone.dieMidWrite = false
        assertTrue("the copy of the new bytes is kept beside the original while the write runs", backups.editFile(item.id).isFile)
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the original is back, silently", old, phone.original.readBytes())
        assertTrue("a cut-short start of the edit, with its location, is never published as a copy", phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aDateWriteKilledHalfWayThroughTheWriteIsPutBackWithNoCopy() {
        val datedFile = File(dir, "dated.jpg").apply { writeBytes(dated) }
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, datedFile, keep = false) } }
        phone.dieMidWrite = false
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    /** A replace, then its Undo killed half way through the write: the photo is a start of the camera original. */
    private fun undoKilledHalfWay() {
        replace()
        phone.dieMidWrite = true
        died { runBlocking { engine.undo(item) } }
        phone.dieMidWrite = false
        assertArrayEquals("the photo is a start of the camera original", old.copyOf(100), phone.original.readBytes())
        assertFalse("an Undo keeps no copy of what it writes: the kept file is that", backups.editFile(item.id).exists())
    }

    @Test
    fun anUndoKilledHalfWayIsFinishedAtTheNextStartWithNoCopyAtAnyHour() {
        // What the owner asked for is done: the camera original goes over the cut-short photo, inside the hour and after it. The app was
        // killed, the phone not restarted: the grant the Undo wrote with is still there.
        for (late in listOf(0L, OriginalBackups.KEEP_MS + 60_000L)) {
            phone.original.writeBytes(old)
            undoKilledHalfWay()
            phone.granted = true
            now += late
            assertEquals("late=$late", 1, runBlocking { restart().recover(now) })
            assertArrayEquals("late=$late: the camera original is back", old, phone.original.readBytes())
            assertTrue("late=$late: no cut-short camera original is published", phone.copies.isEmpty())
            assertTrue("late=$late: nothing is left to undo", backups.dir.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun anUndoKilledHalfWayWithoutWriteAccessSavesTheOriginalBeforeTheKeptFileGoesAtAnyHour() {
        // A power cut takes the write grant with it, media management or not: the cut-short photo cannot be written without asking, and a
        // recovery never asks.
        for (late in listOf(0L, OriginalBackups.KEEP_MS + 60_000L)) for (manage in listOf(true, false)) {
            phone.canManage = true
            phone.granted = null
            phone.copies.clear()
            phone.original.writeBytes(old)
            undoKilledHalfWay()
            phone.canManage = manage
            phone.granted = false
            now += late
            runBlocking { restart().recover(now) }
            assertEquals("late=$late manage=$manage", 0, phone.asked)
            assertArrayEquals("late=$late: the photo cannot be written, so it stays", old.copyOf(100), phone.original.readBytes())
            assertEquals("late=$late: the camera original is saved next to it", listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
            assertArrayEquals(old, phone.copies.single().second)
            assertTrue("late=$late: only then does the kept file go", backups.dir.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun anUndoWhoseOriginalCannotBeSavedYetKeepsTheKeptFileThroughEverySweepUntilItIs() {
        undoKilledHalfWay()
        phone.granted = false
        phone.saveWorks = false
        now += OriginalBackups.KEEP_MS + 60_000L
        repeat(2) {
            runBlocking { restart().recover(now) }
            runBlocking { ExpirySweeper.sweepOnce(backups) }
            runBlocking { restart().sweepExpired() }
        }
        assertTrue(phone.copies.isEmpty())
        assertArrayEquals("the kept file is never deleted before it is safe somewhere else", old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        phone.saveWorks = true
        runBlocking { restart().recover(now) }
        assertArrayEquals(old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun anotherAppsSaveAfterACutShortUndoIsLeftAndTheOriginalIsSavedNextToIt() {
        // Larger than both files, the camera original's size, and smaller than the edit: none is a start of either.
        for (size in listOf(6_000, 5_000, 2_000)) {
            phone.copies.clear()
            phone.original.writeBytes(old)
            undoKilledHalfWay()
            val other = ByteArray(size) { (it * 3 + 9).toByte() }
            phone.original.writeBytes(other)
            now += OriginalBackups.KEEP_MS + 60_000L
            assertEquals("size=$size", 0, runBlocking { restart().recover(now) })
            assertArrayEquals("size=$size: another app's save is not written over", other, phone.original.readBytes())
            assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
            assertArrayEquals(old, phone.copies.single().second)
            assertTrue(backups.dir.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun anUndoWhoseSettleStopsAfterTheOriginalIsSavedSavesItOnlyOnce() {
        undoKilledHalfWay()
        phone.granted = false
        // The copy is in the library, then the settle stops before the note and the kept file go (here: telling the library fails).
        phone.changedThrows = true
        runBlocking { restart().recover(now) }
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        phone.changedThrows = false
        runBlocking { restart().recover(now) }
        assertEquals("not saved a second time", 1, phone.copies.size)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aMarkThatAnEarlierUndosOriginalWasSavedNeverLetsALaterOneGoWithoutACopy() {
        // The mark of an earlier Undo was not removed (a delete that failed): the next write starts afresh.
        File(backups.dir.apply { mkdirs() }, "${item.id}.keptcopied").createNewFile()
        undoKilledHalfWay()
        phone.granted = false
        runBlocking { restart().recover(now) }
        assertArrayEquals("this Undo's original is saved, not taken for saved already", old, phone.copies.single().second)
        // A mark that cannot be removed at all: nothing is written.
        phone.granted = null
        phone.original.writeBytes(old)
        File(backups.dir, "${item.id}.keptcopied").apply { mkdirs() }.let { File(it, "x").writeText("x") }
        phone.writes.clear()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.BACKUP), replace())
        assertTrue(phone.writes.isEmpty())
    }

    @Test
    fun aCutShortUndoWhoseKeptFileIsDamagedNeverWritesThatFileOverThePhoto() {
        undoKilledHalfWay()
        backups.keptFile(item.id).writeBytes(old.copyOf(old.size - 1))
        runBlocking { restart().recover(now) }
        // Nothing proves the photo ours any more: it is left as it is, the edit (all that is whole) is saved next to it, and that is all.
        assertArrayEquals(old.copyOf(100), phone.original.readBytes())
        assertEquals(listOf("IMG_7_earlier.jpg"), phone.copies.map { it.first })
        assertArrayEquals(new, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun anUndoWhosePhotoStaysUnreadableIsGivenUpAfterThirtyDaysWithTheOriginalSavedFirst() {
        undoKilledHalfWay()
        val cutShort = phone.original.readBytes()
        phone.original.delete()
        now += ReplaceEngine.ABANDON_MS + 1
        runBlocking { restart().recover(now) }
        assertEquals("what the owner asked for is what is saved", listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
        phone.original.writeBytes(cutShort)
    }

    @Test
    fun anUndoWhoseKeptFileGoesWithItsHourJustBeforeTheWriteWritesNothing() {
        replace()
        phone.writes.clear()
        // The hour ends between the Undo's own read of the kept note and the write's: the kept file is deleted on the way.
        phone.onFingerprint = { now += OriginalBackups.KEEP_MS }
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.GONE), runBlocking { engine.undo(item) })
        assertTrue("nothing is written from a file that is gone", phone.writes.isEmpty())
        assertArrayEquals(new, phone.original.readBytes())
    }

    @Test
    fun anUndoOnANearlyFullPhoneNeedsRoomForThePhotoOnlyAndMakesNoSecondCopyOfTheOriginal() {
        replace()
        // The photo (the edit) and the spare, what an Undo always needed: the bytes it writes are the kept file, in the folder already.
        phone.free = new.size + ReplaceEngine.SPARE_BYTES
        var copyOfTheNewBytes = false
        phone.onWrite = { copyOfTheNewBytes = copyOfTheNewBytes || backups.editFile(item.id).exists() }
        assertTrue(runBlocking { engine.undo(item) } is ReplaceOutcome.Replaced)
        assertArrayEquals(old, phone.original.readBytes())
        assertFalse("the kept original is not copied a second time", copyOfTheNewBytes)
        // One byte less: refused before anything is touched, and the kept original is still there.
        phone.onWrite = null
        phone.free = Long.MAX_VALUE
        replace()
        phone.free = new.size + ReplaceEngine.SPARE_BYTES - 1
        phone.writes.clear()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.NO_SPACE), runBlocking { engine.undo(item) })
        assertTrue(phone.writes.isEmpty())
        assertTrue(engine.canUndo(item.id))
    }

    @Test
    fun anUndoKilledHalfWayKeepsTheKeptFileItWasWritingPastItsHourUntilItIsSettled() {
        undoKilledHalfWay()
        now += OriginalBackups.KEEP_MS + 60_000L
        // The hour job runs before the app starts again. The kept file is what the Undo was writing: what the owner asked for.
        assertNull("not on the timer, like the write's own pending copy", backups.nextExpiryMs())
        runBlocking { ExpirySweeper.sweepOnce(backups) }
        assertTrue(backups.keptFile(item.id).isFile)
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the Undo is finished", old, phone.original.readBytes())
        assertTrue("no cut-short camera original is published", phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aCopyOfTheNewBytesThatIsNotWhatTheNoteSaysProvesNothing() {
        phone.dieMidWrite = true
        died { replace() }
        phone.dieMidWrite = false
        // The disk damaged the copy of the new bytes, and the photo is now a start of the damaged bytes: that is no proof it is ours.
        val damaged = ByteArray(new.size) { (it * 5 + 9).toByte() }
        backups.editFile(item.id).writeBytes(damaged)
        phone.original.writeBytes(damaged.copyOf(2_000))
        assertEquals(0, runBlocking { restart().recover(now) })
        assertOriginalSavedAsACopyAndPhotoLeft(damaged.copyOf(2_000))
    }

    @Test
    fun withoutMediaManagementAKillHalfWaySavesOnlyTheOriginalNotADuplicateOfThePhotoInPlace() {
        phone.dieMidWrite = true
        died { replace() }
        phone.dieMidWrite = false
        phone.canManage = false
        val cutShort = phone.original.readBytes()
        assertEquals(1, runBlocking { restart().recover(now) })
        assertEquals(0, phone.asked)
        assertArrayEquals("the photo cannot be written back without asking, so it stays", cutShort, phone.original.readBytes())
        assertEquals("the original is saved next to it, and nothing else", listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun repeatedSettlesWhileTheOriginalCannotBeSavedPileNothingUp() {
        phone.dieMidWrite = true
        died { replace() }
        phone.dieMidWrite = false
        phone.canManage = false
        phone.refuseCopyNamed = "_original"
        repeat(3) { assertEquals(1, runBlocking { restart().recover(now) }) }
        assertTrue("no copy of any kind while the original's cannot be saved", phone.copies.isEmpty())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertArrayEquals("the original waits in the app", old, backups.pendingFile(item.id).readBytes())
        phone.refuseCopyNamed = null
        runBlocking { restart().recover(now) }
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    /** No note of [item] can be written from now on (its temp name is a folder that cannot be removed): a full disk, as far as notes go. */
    private fun notesCannotBeWritten() {
        File(backups.dir, "${item.id}.json.tmp").apply { mkdirs() }.let { File(it, "x").writeText("x") }
    }

    private fun notesCanBeWrittenAgain() {
        File(backups.dir, "${item.id}.json.tmp").deleteRecursively()
    }

    @Test
    fun anotherAppsSaveWhoseSettleCannotWriteItsNoteSavesTheFirstEditOnceHoweverOftenItIsSettled() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        val other = ByteArray(6_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        notesCannotBeWritten()
        repeat(3) { assertEquals(0, runBlocking { restart().recover(now) }) }
        assertEquals("one copy, however many settles found the note still unwritten", listOf("IMG_7_earlier.jpg"), phone.copies.map { it.first })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        notesCanBeWrittenAgain()
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(1, phone.copies.size)
        assertArrayEquals(new, phone.copies.single().second)
        assertArrayEquals("the other app's save is not written over", other, phone.original.readBytes())
        assertEquals("the camera original stays as it was", BackupState.KEPT, backups.note(item.id)!!.state)
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertNoWriteLeftOver()
        assertFalse("the mark goes with the write note", File(backups.dir, "${item.id}.copied").exists())
    }

    @Test
    fun aPutBackWithoutWriteAccessWhoseSettleCannotWriteItsNoteSavesTheFirstEditOnce() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        phone.canManage = false
        val cutShort = phone.original.readBytes()
        notesCannotBeWritten()
        repeat(3) { runBlocking { restart().recover(now) } }
        assertEquals(listOf("IMG_7_earlier.jpg"), phone.copies.map { it.first })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        notesCanBeWrittenAgain()
        runBlocking { restart().recover(now) }
        assertEquals(1, phone.copies.size)
        assertArrayEquals(cutShort, phone.original.readBytes())
        assertEquals("the camera original follows the photo as it is", Fingerprint.of(cutShort.inputStream()), backups.note(item.id)!!.target)
        assertNoWriteLeftOver()
        phone.canManage = true
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aFailedReplaceWhoseCopyWasSavedIsPutRightAtTheNextStartWithoutASecondCopy() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.everyWriteDies = true
        // The disk fills once the write has begun: the copy is saved, the note that should follow it is not.
        phone.onWrite = { notesCannotBeWritten() }
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.SAVED_AS_COPY), runBlocking { engine.replace(item, second) })
        phone.onWrite = null
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue("the photo is cut short", phone.original.length() < new.size)
        // A start with the disk still full and writes still failing: no second copy.
        runBlocking { restart().recover(now) }
        assertEquals(listOf("IMG_7_earlier.jpg"), phone.copies.map { it.first })
        // Room again and the photo writable: the first edit is written back over the broken photo (the copy saved before is then a known
        // duplicate of it, never a second one), and the camera original stays for Undo.
        notesCanBeWrittenAgain()
        phone.dieAfter = null
        phone.everyWriteDies = false
        runBlocking { restart().recover(now) }
        assertEquals(1, phone.copies.size)
        assertArrayEquals("the photo is whole again", new, phone.original.readBytes())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertNoWriteLeftOver()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aMarkLeftByAnEarlierSettleNeverLetsALaterWritesOriginalGoWithoutACopy() {
        // The mark of a copy saved for an earlier write was not removed (a delete that failed): the next write starts afresh.
        File(backups.dir.apply { mkdirs() }, "${item.id}.copied").createNewFile()
        phone.dieAfter = 10
        phone.everyWriteDies = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.SAVED_AS_COPY), replace())
        assertArrayEquals("this write's original is saved, not taken for saved already", old, phone.copies.single().second)
        // A mark that cannot be removed at all: nothing is written.
        phone.dieAfter = null
        phone.everyWriteDies = false
        phone.original.writeBytes(old)
        File(backups.dir, "${item.id}.copied").apply { mkdirs() }.let { File(it, "x").writeText("x") }
        phone.writes.clear()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.BACKUP), replace())
        assertTrue(phone.writes.isEmpty())
    }

    @Test
    fun theWriteDoesNotStartWithoutRoomForTheCopyOfTheNewBytesToo() {
        phone.free = old.size + new.size + ReplaceEngine.SPARE_BYTES - 1
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.NO_SPACE), replace())
        assertTrue(phone.writes.isEmpty())
        phone.free = Long.MAX_VALUE
        // The copy cannot be made (its name is taken by a folder that cannot be removed): nothing is written and nothing is left.
        File(backups.dir, "${item.id}.new").apply { mkdirs() }.let { File(it, "x").writeText("x") }
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.BACKUP), replace())
        assertTrue(phone.writes.isEmpty())
        assertArrayEquals(old, phone.original.readBytes())
        assertNull(backups.note(item.id))
        assertFalse(backups.pendingFile(item.id).exists())
    }

    @Test
    fun aKillBetweenTheCopiesAndTheWriteNoteLeavesNothingTheNextStartKeeps() {
        // The pending copy and the copy of the new bytes are made, the write note is not: nothing was written, the strays go.
        backups.prepare(item.id)!!.writeBytes(old)
        assertTrue(backups.keepEdit(item.id, newFile, Fingerprint.of(newFile)))
        assertEquals(0, runBlocking { restart().recover(now) })
        assertTrue(backups.dir.listFiles()!!.isEmpty())
        // The same beside a kept backup (a second replace): the kept original stays, the strays go.
        val second = firstReplaceThenSecondBytes()
        backups.prepare(item.id)!!.writeBytes(new)
        assertTrue(backups.keepEdit(item.id, second, Fingerprint.of(second)))
        assertEquals(0, runBlocking { restart().recover(now) })
        assertNoWriteLeftOver()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun everyKillPointOfAChainedWriteLeavesNoCopyOfTheNewBytesBehind() {
        val second = firstReplaceThenSecondBytes()
        phone.canManage = false
        phone.dieInAsk = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieInAsk = false
        phone.canManage = true
        runBlocking { restart().recover(now) }
        assertNoWriteLeftOver()
        phone.dieAfterLastByte = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieAfterLastByte = false
        runBlocking { restart().recover(now) }
        assertNoWriteLeftOver()
        assertTrue(phone.copies.isEmpty())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aHalfWrittenPhotoLeftWhereNothingCouldWriteItBackStillChainsToTheCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        // The next start has no media management (the grant died with the process): the first edit is saved as a copy, the photo stays cut short.
        phone.canManage = false
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the first edit is saved as a copy", new, phone.copies.single { it.first == "IMG_7_earlier.jpg" }.second)
        assertTrue(phone.original.length() < new.size)
        assertEquals("the kept backup follows the photo as it is", Fingerprint.of(phone.original), backups.note(item.id)!!.target)
        phone.canManage = true
        // The next write of it chains (the camera original is kept) instead of taking the cut-short photo for the original and deleting it.
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aHalfWrittenPhotoWhoseCopyIsDamagedOnDiskKeepsTheCameraOriginalForUndo() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        // The disk damaged the copy of the first edit that the dead write left: it is no good to put back.
        backups.pendingFile(item.id).writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(0, runBlocking { restart().recover(now) })
        assertTrue(phone.copies.isEmpty())
        assertEquals(Fingerprint.of(phone.original), backups.note(item.id)!!.target)
        // Undo puts the camera original over the broken photo.
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aSecondReplaceThatCouldNotBePutBackKeepsTheCameraOriginalFollowingThePhoto() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.everyWriteDies = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.SAVED_AS_COPY), runBlocking { engine.replace(item, second) })
        assertEquals(Fingerprint.of(phone.original), backups.note(item.id)!!.target)
        phone.dieAfter = null
        phone.everyWriteDies = false
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun askingWhetherAnExpiredBackupCanBeUndoneDeletesNothingTheSweepDoes() {
        replace()
        now += OriginalBackups.KEEP_MS
        assertFalse(engine.canUndo(item.id))
        assertTrue("a reader without the photo's lock deletes nothing", backups.keptFile(item.id).isFile)
        runBlocking { engine.sweepExpired() }
        assertFalse(backups.keptFile(item.id).exists())
    }

    @Test
    fun aWriteNoteLeftByARealSwapInThisProcessIsSettledBeforeTheNextWrite() {
        val second = firstReplaceThenSecondBytes()
        // The final note cannot be saved (its temp name is taken by a folder), so the write counts but its note stays a write note.
        phone.onWrite = { File(backups.dir, "${item.id}.json.tmp").mkdir() }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.replace(item, second) })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertFalse("a write note hides the kept backup from canUndo", engine.canUndo(item.id))
        // Same process, no restart: the next write settles it first, so the camera original is not taken for "no backup" and deleted.
        File(backups.dir, "${item.id}.json.tmp").delete()
        phone.onWrite = null
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aWriteThatCouldNeitherBeUndoneNorSavedIsRefusedUntilItCanBeSettledAndThenKeepsTheCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.everyWriteDies = true
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.replace(item, second) })
        val afterwards = File(dir, "afterwards.jpg").apply { writeBytes(ByteArray(2_500) { (it * 17 + 5).toByte() }) }
        // Still failing, same process: the state is uncertain, so nothing is written and nothing is deleted.
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED), runBlocking { engine.replace(item, afterwards) })
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertTrue(backups.pendingFile(item.id).exists())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        // The phone works again: the write settles the old one first (the first edit is put back), then goes on.
        phone.dieAfter = null
        phone.everyWriteDies = false
        phone.saveWorks = true
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, afterwards) })
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aCancelInTheDialogThatAsksToPutTheBackupBackLeavesTheNoteAndTheNextWriteSettlesIt() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        // Access goes away while the write runs, so putting the backup back asks, and the screen closes with that dialog up.
        phone.onWrite = { phone.canManage = false }
        phone.cancelAsk = true
        assertThrows(CancellationException::class.java) { runBlocking { engine.replace(item, second) } }
        assertTrue("the photo is half written", phone.original.length() < new.size)
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        phone.canManage = true
        phone.cancelAsk = false
        phone.onWrite = null
        phone.dieAfter = null
        val afterwards = File(dir, "afterwards.jpg").apply { writeBytes(ByteArray(2_500) { (it * 17 + 5).toByte() }) }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, afterwards) })
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aCancelInThatDialogPutsTheBackupBackAtOnceWhenAccessIsThere() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.onWrite = { phone.canManage = false }
        phone.cancelAsk = true
        phone.grantOnCancel = true
        assertThrows(CancellationException::class.java) { runBlocking { engine.replace(item, second) } }
        assertArrayEquals("not left half written", new, phone.original.readBytes())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun anUndoIsRefusedWhenAnotherAppChangedThePhotoSinceTheReplaceAndTheCopyCannotBeSaved() {
        replace()
        val other = ByteArray(4_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.CHANGED_SINCE), runBlocking { engine.undo(item) })
        assertArrayEquals("that change is not thrown away", other, phone.original.readBytes())
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
    }

    @Test
    fun aKillAndADeclineLeaveTheEarlierBackupTheSameWayWhenAnotherAppChangedThePhoto() {
        val second = firstReplaceThenSecondBytes()
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        phone.canManage = false
        phone.answer = false
        // A date write (no backup of its own) is not refused by the stale note, so it is the way a write gets this far.
        assertEquals(ReplaceOutcome.Declined, runBlocking { engine.replace(item, second, keep = false) })
        val afterDecline = backups.note(item.id)
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        phone.answer = true
        phone.dieInAsk = true
        died { runBlocking { engine.replace(item, second, keep = false) } }
        phone.dieInAsk = false
        runBlocking { restart().recover(now) }
        assertEquals(afterDecline, backups.note(item.id))
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
    }

    @Test
    fun aNoteThatCannotBeSavedLeavesThePendingCopyInsteadOfDeletingItFirst() {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        val previous = backups.kept(item.id)!!
        backups.prepare(item.id)!!.writeBytes(new)
        File(backups.dir, "${item.id}.json.tmp").mkdir()
        backups.drop(item.id, previous)
        assertTrue("a note that is not written must not cost the copy", backups.pendingFile(item.id).exists())
        File(backups.dir, "${item.id}.json.tmp").delete()
        backups.drop(item.id, previous)
        assertFalse(backups.pendingFile(item.id).exists())
        assertEquals(previous, backups.note(item.id))
    }

    @Test
    fun theKeptNoteMovesOnlyWhileItIsStillTheNoteThatWasRead() {
        firstReplaceThenSecondBytes()
        val kept = backups.kept(item.id)!!
        val moved = Fingerprint(10, "ab".repeat(32))
        // A newer kept note (another write finished since): the stale copy is not written over it.
        backups.keepOlder(item.id, kept, Fingerprint(11, "cd".repeat(32)))
        assertFalse(backups.retarget(item.id, kept, moved))
        assertEquals(Fingerprint(11, "cd".repeat(32)), backups.note(item.id)!!.target)
        // A write note (a write began since): the same.
        val current = backups.kept(item.id)!!
        backups.begin(BackupNote(item.id, false, item.mime, item.name, item.relativePath, current.target, kept.original, BackupState.WRITING, 0, older = current))
        assertFalse(backups.retarget(item.id, current, moved))
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertEquals(current, backups.note(item.id)!!.older)
    }

    @Test
    fun aTurnInPlaceIsFollowedByTheKeptBackupSoTheNextReplaceKeepsTheCameraOriginal() {
        firstReplaceThenSecondBytes()
        runBlocking { engine.writeInPlace(item, { error("not refused") }) { phone.original.writeBytes(dated) } }
        assertEquals(Fingerprint.of(File(dir, "dated.jpg").apply { writeBytes(dated) }), backups.note(item.id)!!.target)
        assertEquals("the hour does not restart for a turn", 1_000_000L, backups.note(item.id)!!.atMs)
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aTurnThatFailsHalfWayStillFollowsWhateverThePhotoHoldsNow() {
        firstReplaceThenSecondBytes()
        try {
            runBlocking {
                engine.writeInPlace(item, { error("not refused") }) {
                    phone.original.writeBytes(dated)
                    error("the turn failed after writing")
                }
            }
            fail("the failure must come through")
        } catch (e: IllegalStateException) {
            assertEquals("the turn failed after writing", e.message)
        }
        assertEquals(Fingerprint.of(File(dir, "dated.jpg").apply { writeBytes(dated) }), backups.note(item.id)!!.target)
    }

    @Test
    fun aChangeFromAnotherAppIsNotFollowedAndAnUnchangedPhotoIsNotRewritten() {
        firstReplaceThenSecondBytes()
        val target = backups.note(item.id)!!.target
        // Another app changed it first: what this app saw "before" is not what the backup was made for.
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        val other = Fingerprint.of(phone.original)
        phone.original.writeBytes(dated)
        assertFalse(engine.followWrite(item, other))
        assertEquals(target, backups.note(item.id)!!.target)
        // A turn that did not change the bytes (put back, or refused) moves nothing, and says so.
        phone.original.writeBytes(new)
        assertFalse(engine.followWrite(item, Fingerprint.of(phone.original)))
        assertEquals(target, backups.note(item.id)!!.target)
    }

    @Test
    fun aWriteWaitsForATurnOfTheSamePhotoAndThenChainsOntoItsFollowUp() {
        firstReplaceThenSecondBytes()
        val afterwards = File(dir, "afterwards.jpg").apply { writeBytes(ByteArray(2_500) { (it * 17 + 5).toByte() }) }
        runBlocking {
            val turning = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val turn = launch(Dispatchers.Default) {
                engine.writeInPlace(item, { error("not refused") }) {
                    phone.original.writeBytes(dated)
                    turning.complete(Unit)
                    release.await()
                }
            }
            withTimeout(10_000) { turning.await() }
            val replace = async(Dispatchers.Default) { engine.replace(item, afterwards) }
            delay(300)
            assertFalse("the replace must wait for the turn and its follow-up", replace.isCompleted)
            assertArrayEquals(dated, phone.original.readBytes())
            release.complete(Unit)
            turn.join()
            assertEquals(ReplaceOutcome.Replaced(item, undoable = true), withTimeout(10_000) { replace.await() })
        }
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aWriteThatHoldsThePhotoOverItsWholeReadAndWriteCanStillCallTheEngine() {
        // Remove location holds the photo from the read of its bytes to the end of the replace, and the replace takes the same lock.
        val r = runBlocking { withTimeout(10_000) { PhotoWriteLocks.withLock(item.id) { engine.replace(item, newFile) } } }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), r)
    }

    @Test
    fun anHourOldBackupGoesWithoutAnyoneReadingItAndAnUnfinishedWriteIsPutRightFirst() {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        now += OriginalBackups.KEEP_MS
        runBlocking { engine.sweepExpired() }
        assertTrue("the original, with its location, is gone with the hour", backups.dir.listFiles()!!.isEmpty())
        // A write note is not a kept backup: the sweep never deletes it unsettled, but it puts the unfinished write right first.
        val second = File(dir, "second.jpg").apply { writeBytes(ByteArray(2_000) { (it * 5 + 3).toByte() }) }
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        now += OriginalBackups.KEEP_MS
        runBlocking { engine.sweepExpired() }
        assertArrayEquals("the unfinished write was put right, the photo is as it was", new, phone.original.readBytes())
        assertTrue("nothing of it is left", backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun theScreensTreatAWriteNoteAsABackupThatIsStillNeeded() {
        assertEquals(emptySet<Long>(), backups.protectedIds(now))
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        assertEquals(setOf(item.id), backups.protectedIds(now))
        assertEquals("an hour old, it is not needed", emptySet<Long>(), backups.protectedIds(now + OriginalBackups.KEEP_MS))
        val second = File(dir, "second.jpg").apply { writeBytes(ByteArray(2_000) { (it * 5 + 3).toByte() }) }
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        assertEquals("a write the app has not finished is never 'no backup'", setOf(item.id), backups.protectedIds(now + OriginalBackups.KEEP_MS))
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
        writeNote(old, newFile)
        phone.original.writeBytes(new.copyOf(100))
        assertEquals(1, runBlocking { engine.recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
        assertNull(backups.note(item.id))
        assertTrue("nothing of what was cut short is saved", phone.copies.isEmpty())

        // It died after the last byte: the new bytes stay, and Undo still has the old ones.
        writeNote(old, newFile)
        phone.original.writeBytes(new)
        assertEquals(0, runBlocking { engine.recover(now) })
        assertTrue(engine.canUndo(item.id))
        assertFalse("the copy of the new bytes goes with the write note", backups.editFile(item.id).exists())
    }

    @Test
    fun atStartAWriteThatCannotBeRewrittenIsSavedAsACopyInstead() {
        phone.canManage = false
        writeNote(old, newFile)
        phone.original.writeBytes(new.copyOf(10))
        runBlocking { engine.recover(now) }
        assertEquals(0, phone.asked)
        assertEquals("only the original is saved: the cut-short photo still in place is not saved again beside itself", listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(old, phone.copies.single().second)
        assertNull(backups.note(item.id))
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    /** What an older build left on disk the moment it started writing [edit] over [photo]: the pending copy and the write note, no copy of the new bytes. */
    private fun olderBuildsWriteNote(photo: ByteArray = old, edit: File = newFile, older: BackupNote? = null) {
        backups.prepare(item.id)!!.writeBytes(photo)
        backups.begin(BackupNote(item.id, false, item.mime, item.name, item.relativePath, Fingerprint.of(photo.inputStream()), Fingerprint.of(edit), BackupState.WRITING, 0, older = older))
        assertFalse(backups.editFile(item.id).exists())
    }

    @Test
    fun aWriteNoteAnOlderBuildLeftLeavesWhatItCannotProveOursAndSavesTheOriginalNextToIt() {
        // An older build kept no copy of the new bytes: a start of them cannot be proved ours. With media management and no live grant (a
        // power cut), without it and with one (a kill), or with both: nothing is written, and only the original is saved next to it.
        for ((manage, grant) in listOf(true to false, false to true, true to true)) {
            phone.copies.clear()
            phone.writes.clear()
            phone.canManage = manage
            phone.granted = grant
            olderBuildsWriteNote()
            phone.original.writeBytes(new.copyOf(100))
            assertEquals("manage=$manage grant=$grant", 0, runBlocking { restart().recover(now) })
            assertArrayEquals("manage=$manage grant=$grant", new.copyOf(100), phone.original.readBytes())
            assertTrue("manage=$manage grant=$grant: nothing is written", phone.writes.isEmpty())
            assertEquals("manage=$manage grant=$grant: no duplicate of the photo", listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
            assertArrayEquals(old, phone.copies.single().second)
            assertTrue(backups.dir.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun aWriteNoteAnOlderBuildLeftOverAStartOfTheOriginalPutsItBackWithNoCopy() {
        olderBuildsWriteNote()
        phone.original.writeBytes(old.copyOf(1_000))
        assertEquals(1, runBlocking { engine.recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aWriteNoteAnOlderBuildLeftOverAPhotoLongerThanTheNewBytesIsAnotherAppsSave() {
        olderBuildsWriteNote()
        val other = ByteArray(4_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { engine.recover(now) })
        assertOriginalSavedAsACopyAndPhotoLeft(other)
    }

    @Test
    fun aWriteNoteAnOlderBuildLeftIsSettledOnAFullDiskWithNoCopyOfThePhotoInTheApp() {
        // The likeliest way such a note is still there: that build's comparison copy failed on a full disk, and it waited.
        olderBuildsWriteNote()
        phone.original.writeBytes(new.copyOf(100))
        phone.appFolderFull = true
        phone.copiedIntoTheApp = 0
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(0, phone.copiedIntoTheApp)
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(new.copyOf(100), phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aWriteNoteAnOlderBuildLeftWithoutMediaManagementSavesOnlyTheOriginalAndLeavesThePhoto() {
        // The write-back would need the system dialog, which a recovery never shows: the photo stays, so a copy of it would be a duplicate.
        olderBuildsWriteNote()
        phone.original.writeBytes(new.copyOf(100))
        phone.canManage = false
        // A grant from an earlier dialog is still there: the photo, not saved anywhere, is not written over on it either.
        phone.granted = true
        phone.refuseCopyNamed = "_original"
        repeat(2) { assertEquals(0, runBlocking { restart().recover(now) }) }
        assertTrue("nothing while the original cannot be saved", phone.copies.isEmpty())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        phone.refuseCopyNamed = null
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(old, phone.copies.single().second)
        assertArrayEquals(new.copyOf(100), phone.original.readBytes())
        assertTrue(phone.writes.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aWriteNoteAnOlderBuildLeftWithMediaManagementAndNoGrantSavesTheOriginalOnceAndWritesNothing() {
        // A power cut stopped the older build's write at a start of the original (ours, the one case it still writes back). The restart
        // dropped every grant and media management is no write access by itself: the write-back throws SecurityException, the photo stays,
        // and the original is saved once however often the settle has to wait for that copy.
        olderBuildsWriteNote()
        val cut = old.copyOf(1_000)
        phone.original.writeBytes(cut)
        phone.granted = false
        phone.refuseCopyNamed = "_original"
        repeat(3) { runBlocking { restart().recover(now) } }
        assertEquals("the write-back was tried and refused each time", 3, phone.refusedWrites)
        assertTrue(phone.copies.isEmpty())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        phone.refuseCopyNamed = null
        repeat(2) { runBlocking { restart().recover(now) } }
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(old, phone.copies.single().second)
        assertArrayEquals("not written over", cut, phone.original.readBytes())
        assertTrue(phone.writes.isEmpty())
        assertEquals(0, phone.asked)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aNewWriteStartsWithNothingOfAnEarlierOneBesideIt() {
        backups.dir.mkdirs()
        for (name in listOf("${item.id}.new", "${item.id}.keptcopied", "${item.id}.copied")) File(backups.dir, name).writeText("left over")
        assertNotNull(backups.prepare(item.id))
        assertEquals(emptyList<String>(), backups.dir.list()!!.filter { it.startsWith("${item.id}.") })
    }

    @Test
    fun aChainedWriteNoteAnOlderBuildLeftLeavesThePhotoAndTheCameraOriginalAsItWas() {
        val second = firstReplaceThenSecondBytes()
        olderBuildsWriteNote(photo = new, edit = second, older = backups.kept(item.id)!!)
        val photo = second.readBytes().copyOf(100)
        phone.original.writeBytes(photo)
        assertEquals(0, runBlocking { engine.recover(now) })
        assertArrayEquals("not written over on a guess", photo, phone.original.readBytes())
        assertEquals(listOf("IMG_7_earlier.jpg"), phone.copies.map { it.first })
        assertArrayEquals(new, phone.copies.single().second)
        // The camera original's note still names the first edit, not a photo nobody can vouch for: Undo saves it as a copy, never over it.
        assertEquals(Fingerprint.of(new.inputStream()), backups.note(item.id)!!.target)
        assertNoWriteLeftOver()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.copies.last().second)
        assertArrayEquals(photo, phone.original.readBytes())
    }

    /** A first replace that landed, whose pending copy became the kept file, and whose note could not be saved (a kill there leaves the same disk). */
    private fun firstReplaceLeftWithoutItsNote(diskStaysFull: Boolean = false) {
        // The note's temp name is taken by a folder that cannot be removed (a failed write removes an empty one): the disk stays "full" until
        // the test frees it.
        phone.onWrite = { File(backups.dir, "${item.id}.json.tmp").apply { mkdir() }.let { File(it, "x").writeText("x") } }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), replace())
        phone.onWrite = null
        if (!diskStaysFull) File(backups.dir, "${item.id}.json.tmp").deleteRecursively()
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertFalse(backups.pendingFile(item.id).exists())
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
    }

    @Test
    fun aFirstReplaceKilledBetweenTheRenameAndTheNoteKeepsTheOriginalAtTheNextStart() {
        firstReplaceLeftWithoutItsNote()
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(Fingerprint.of(newFile), backups.note(item.id)!!.target)
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aFirstReplaceKilledAtTheNoteAndThenChangedByAnotherAppStillKeepsTheOriginalAndUndoSavesItAsACopy() {
        firstReplaceLeftWithoutItsNote()
        // Before the next start another app saves over the photo: it is neither what the write made nor what it replaced.
        val other = ByteArray(4_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals("the original is not deleted for a photo nobody can put it over", old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.copies.single().second)
        assertArrayEquals(other, phone.original.readBytes())
    }

    @Test
    fun anUndoSettlesThatFirstReplaceEvenWhenAnotherAppChangedThePhoto() {
        firstReplaceLeftWithoutItsNote()
        val other = ByteArray(4_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.copies.single().second)
    }

    @Test
    fun aKeepThatCannotBeFinishedBecauseTheDiskIsStillFullNeverDeletesTheOriginal() {
        firstReplaceLeftWithoutItsNote(diskStaysFull = true)
        // Resume, sweep, the next write and Undo all try to settle it, and none of them can write the note: none may take that for "nothing there".
        assertEquals(0, runBlocking { restart().recover(now) })
        runBlocking { engine.sweepExpired() }
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED), runBlocking { engine.undo(item) })
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED), runBlocking { engine.replace(item, File(dir, "again.jpg").apply { writeBytes(ByteArray(2_500) { (it * 17 + 5).toByte() }) }) })
        assertArrayEquals("the camera original survives", old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        // Room again: it settles.
        File(backups.dir, "${item.id}.json.tmp").deleteRecursively()
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aKeepThatCannotBeFinishedAndAPhotoAnotherAppChangedStillKeepTheOriginal() {
        firstReplaceLeftWithoutItsNote(diskStaysFull = true)
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        File(backups.dir, "${item.id}.json.tmp").deleteRecursively()
        runBlocking { restart().recover(now) }
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
    }

    @Test
    fun aKeepThatWasInterruptedIsOnTheTimerAndItsOriginalGoesWhenItsHourIsOver() {
        firstReplaceLeftWithoutItsNote(diskStaysFull = true)
        val began = backups.note(item.id)!!.atMs
        assertEquals("a write note that holds the original is on the timer", began + OriginalBackups.KEEP_MS, backups.nextExpiryMs())
        runBlocking { ExpirySweeper.sweepOnce(backups) }
        assertTrue("not before the hour", backups.keptFile(item.id).isFile)
        now += OriginalBackups.KEEP_MS
        runBlocking { ExpirySweeper.sweepOnce(backups) }
        assertFalse("the original and its location are gone with the hour, with a full disk too", backups.keptFile(item.id).exists())
        assertNull(backups.note(item.id))
        assertNull(backups.nextExpiryMs())
    }

    @Test
    fun theCameraOriginalUnderAnUnfinishedChainedWriteGoesWhenItsHourIsOverAndTheEditStaysForTheNextStart() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 1_000
        phone.putBackCut = 2_500
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.replace(item, second) })
        phone.dieAfter = null
        phone.putBackCut = null
        phone.saveWorks = true
        assertEquals("the camera original's hour, not the write's", 1_000_000L + OriginalBackups.KEEP_MS, backups.nextExpiryMs())
        now = 1_000_000L + OriginalBackups.KEEP_MS
        runBlocking { ExpirySweeper.sweepOnce(backups) }
        assertFalse(backups.keptFile(item.id).exists())
        assertTrue("the first edit may be the only whole photo: no timer deletes it", backups.pendingFile(item.id).isFile)
        assertNull(backups.nextExpiryMs())
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(new, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aRecoveryThatCouldNotWriteItsNoteKeepsTheWritesOwnBackupForItsOwnHour() {
        val second = firstReplaceThenSecondBytes()
        // The second change begins 50 minutes after the first edit and dies after its last byte.
        now = 1_000_000L + 50 * 60_000L
        phone.dieAfterLastByte = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieAfterLastByte = false
        val began = backups.note(item.id)!!.atMs
        // Fifteen minutes later the camera original's hour is over and the write's is not. Recovery makes the first edit the kept file, and the
        // disk is too full to write the note.
        now = 1_000_000L + OriginalBackups.KEEP_MS + 5 * 60_000L
        File(backups.dir, "${item.id}.json.tmp").apply { mkdir() }.let { File(it, "x").writeText("x") }
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertFalse(backups.pendingFile(item.id).exists())
        assertArrayEquals("the kept file is the first edit, this write's own backup", new, backups.keptFile(item.id).readBytes())
        assertEquals("it is on the write's hour", began + OriginalBackups.KEEP_MS, backups.nextExpiryMs())
        runBlocking { ExpirySweeper.sweepOnce(backups) }
        assertArrayEquals("the earlier original's hour does not take it", new, backups.keptFile(item.id).readBytes())
        now = began + OriginalBackups.KEEP_MS
        runBlocking { ExpirySweeper.sweepOnce(backups) }
        assertFalse("its own hour does", backups.keptFile(item.id).exists())
    }

    @Test
    fun aChainedWriteRecoveredAfterBothHoursAreOverLeavesNothingBehind() {
        val second = firstReplaceThenSecondBytes()
        phone.dieAfterLastByte = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieAfterLastByte = false
        now += 3 * 24 * 60 * 60_000L
        assertEquals(0, runBlocking { restart().recover(now) })
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aWriteKilledAfterTheLastByteAndRecoveredDaysLaterDoesNotKeepTheOriginalForANewHour() {
        phone.dieAfterLastByte = true
        died { replace() }
        phone.dieAfterLastByte = false
        now += 3 * 24 * 60 * 60_000L
        assertEquals(0, runBlocking { restart().recover(now) })
        assertTrue("an original three days old is not offered for Undo", backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aWriteKilledAfterTheLastByteAndRecoveredWithinTheHourKeepsTheHourItBeganIn() {
        phone.dieAfterLastByte = true
        died { replace() }
        phone.dieAfterLastByte = false
        val began = backups.note(item.id)!!.atMs
        now += 20 * 60_000L
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(began, backups.note(item.id)!!.atMs)
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aChainedWriteKilledAfterTheLastByteKeepsTheHourItBeganIn() {
        val second = firstReplaceThenSecondBytes()
        phone.dieAfterLastByte = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieAfterLastByte = false
        val began = backups.note(item.id)!!.atMs
        now += 10 * 60_000L
        runBlocking { restart().recover(now) }
        assertEquals("the chained backup keeps the hour of the write, not the hour of the recovery", began, backups.note(item.id)!!.atMs)
    }

    /** The write left the photo cut short; then another app saved [other] over it. */
    private fun anotherAppSavesAfterACutShortWrite(other: ByteArray) {
        phone.dieMidWrite = true
        died { replace() }
        phone.dieMidWrite = false
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals("the other app's photo is not overwritten", other, phone.original.readBytes())
        assertEquals("what was there before our write is saved as a copy next to it, named for what it is", listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(old, phone.copies.single().second)
        assertTrue("nothing is kept in the app: a hidden file would be deleted without a word", backups.dir.listFiles()!!.isEmpty())
        assertFalse(engine.canUndo(item.id))
    }

    /** The photo is whatever an app or a power cut left, the original is a copy next to it, and nothing hidden is left: at any hour. */
    private fun assertOriginalSavedAsACopyAndPhotoLeft(photo: ByteArray) {
        assertArrayEquals("the photo is not written over", photo, phone.original.readBytes())
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    /** A replace ends KEPT_IN_APP (the put-back and the copy both failed), then the user saves the photo whole in another editor. */
    private fun anEditorSavesAfterAFailedReplace(minutes: Long) {
        editWhosePutBackWasCutShort()
        val other = ByteArray(6_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        now += minutes * 60_000L
        runBlocking { engine.sweepExpired() }
        assertOriginalSavedAsACopyAndPhotoLeft(other)
    }

    @Test
    fun aFailedReplaceThenSavedWholeByAnotherEditorSavesTheOriginalAsACopyWithinTheHour() = anEditorSavesAfterAFailedReplace(59)

    @Test
    fun aFailedReplaceThenSavedWholeByAnotherEditorSavesTheOriginalAsACopyAfterTheHour() = anEditorSavesAfterAFailedReplace(61)

    /**
     * The write dies and the power goes: the forward write reached the edit's full length (3,000 bytes) but only part of its data, the last
     * 2,000 are zeros. However short the tail, a start of the new bytes and then zeros is our own write: the original goes back, no copy.
     */
    private fun aPowerCutLeavesAShortZeroTailAtTheEditsFullLength(minutes: Long) {
        phone.dieMidWrite = true
        died { replace() }
        phone.dieMidWrite = false
        phone.original.writeBytes(ByteArray(new.size).also { System.arraycopy(new, 0, it, 0, 1_000) })
        now += minutes * 60_000L
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aShortZeroTailAtTheEditsFullLengthIsPutBackWithinTheHour() = aPowerCutLeavesAShortZeroTailAtTheEditsFullLength(59)

    @Test
    fun aShortZeroTailAtTheEditsFullLengthIsPutBackAfterTheHour() = aPowerCutLeavesAShortZeroTailAtTheEditsFullLength(61)

    @Test
    fun aLostLastPartialPageAtTheEditsFullLengthIsOursAndPutBackWithNoCopy() {
        // The edit is one full 4 KiB page and 904 bytes; the power cut lost only that last partial page (the size is right, its bytes are zeros).
        val edit = ByteArray(5_000) { (it * 13 + 1).toByte() }
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, File(dir, "edit.jpg").apply { writeBytes(edit) }) } }
        phone.dieMidWrite = false
        phone.original.writeBytes(edit.copyOf().also { it.fill(0, 4_096, edit.size) })
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue("a broken photo with the edit's location is not published as a copy", phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    /** A camera photo of 16 pages, as the phone holds it. */
    private val camera = ByteArray(16 * 4_096) { (it * 7 + it / 300).toByte() }

    /** A date written into it in place (one 20-byte tag near the start), as Write to the file makes it. */
    private fun datedInPlace() = camera.copyOf().also { "2026:12:24 18:42:05\u0000".toByteArray(Charsets.ISO_8859_1).copyInto(it, 300) }

    /** Its location blanked in place (40 bytes), as Remove location makes it. */
    private fun locationBlanked() = camera.copyOf().also { it.fill(0, 600, 640) }

    /** [edit] written over [camera] by a write that is killed; the photo is then [left] of it (a kill or a power cut), and the next start settles it. */
    private fun cutShort(edit: ByteArray, keep: Boolean, left: (ByteArray) -> ByteArray): Int {
        phone.original.writeBytes(camera)
        phone.copies.clear()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, File(dir, "edit.jpg").apply { writeBytes(edit) }, keep = keep) } }
        phone.dieMidWrite = false
        phone.original.writeBytes(left(edit))
        return runBlocking { restart().recover(now) }
    }

    @Test
    fun aDateOrALocationWrittenInPlaceAndCutShortAnywhereIsPutBackWithNoCopy() {
        // The new bytes share the camera's start and differ from it in a few bytes near it: whatever a kill or a power cut leaves is ours.
        for ((edit, keep) in listOf(datedInPlace() to false, locationBlanked() to true)) {
            val lefts = listOf<(ByteArray) -> ByteArray>(
                { it.copyOf(200) },
                { it.copyOf(1_000) },
                { it.copyOf(40_000) },
                { it.copyOf().also { b -> b.fill(0, 8_192, 12_288) } },
                { it.copyOf(30_000).copyOf(it.size) },
                { it.copyOf().also { b -> b.fill(0, 12_288, b.size) } },
            )
            for ((i, left) in lefts.withIndex()) {
                assertEquals("keep=$keep, cut $i", 1, cutShort(edit, keep, left))
                assertArrayEquals("keep=$keep, cut $i: the camera's photo is back", camera, phone.original.readBytes())
                assertTrue("keep=$keep, cut $i: nothing is published", phone.copies.isEmpty())
                assertTrue("keep=$keep, cut $i", backups.dir.listFiles()!!.isEmpty())
            }
        }
    }

    @Test
    fun anotherAppsDateOverADateOrALocationWrittenInPlaceIsLeftAndTheOriginalIsSavedNextToIt() {
        for ((edit, keep) in listOf(datedInPlace() to false, locationBlanked() to true)) {
            // After the cut, another app wrote a date of its own in the same place: a start of neither file.
            val other = edit.copyOf().also { "2027:01:01 00:00:00\u0000".toByteArray(Charsets.ISO_8859_1).copyInto(it, 300) }
            assertEquals(0, cutShort(edit, keep) { other })
            assertArrayEquals(other, phone.original.readBytes())
            assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
            assertArrayEquals(camera, phone.copies.single().second)
            assertTrue(backups.dir.listFiles()!!.isEmpty())
        }
    }

    @Test
    fun aDateWrittenInPlaceByAnOlderBuildAndCutShortIsLeftWithTheOriginalSavedUnlessItIsAStartOfTheOriginal() {
        val edit = File(dir, "edit.jpg").apply { writeBytes(datedInPlace()) }
        olderBuildsWriteNote(photo = camera, edit = edit)
        phone.original.writeBytes(datedInPlace().copyOf(200))
        assertEquals(1, runBlocking { engine.recover(now) })
        assertArrayEquals(camera, phone.original.readBytes())
        assertTrue("a start of the original is ours whichever build wrote the note", phone.copies.isEmpty())
        olderBuildsWriteNote(photo = camera, edit = edit)
        phone.original.writeBytes(datedInPlace().copyOf(1_000))
        assertEquals(0, runBlocking { engine.recover(now) })
        assertArrayEquals("no start of the original: left as it is", datedInPlace().copyOf(1_000), phone.original.readBytes())
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(camera, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aPhotoAnotherAppSavedWholeAfterACutShortWriteIsNotWrittenOverAndTheOriginalIsSavedAsACopy() {
        // Longer than the original and the edit: nothing of ours can have left that.
        anotherAppSavesAfterACutShortWrite(ByteArray(6_000) { (it * 3 + 9).toByte() })
    }

    @Test
    fun aPhotoAnotherAppSavedBetweenTheEditAndTheOriginalInSizeIsNotWrittenOverEither() {
        // Longer than the edit (3,000) and shorter than the original (5,000): it could be a cut-short put-back, so its bytes are compared with the original's.
        anotherAppSavesAfterACutShortWrite(ByteArray(4_000) { (it * 3 + 9).toByte() })
    }

    @Test
    fun aPhotoAnotherAppSavedAfterACutShortChainedWriteIsNotWrittenOverAndTheCameraOriginalIsSavedAsACopyByUndo() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        val other = ByteArray(6_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(other, phone.original.readBytes())
        assertArrayEquals("the camera original is still kept", old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertEquals("it still names the first edit, so it is not put over the other app's photo", Fingerprint.of(new.inputStream()), backups.note(item.id)!!.target)
        assertArrayEquals("the first edit, the pending copy that goes, is saved as a copy first", new, phone.copies.single().second)
        assertEquals("and it is named for what it is: the first edit, not the original", "IMG_7_earlier.jpg", phone.copies.single().first)
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.copies.last().second)
        assertEquals(2, phone.copies.size)
        assertArrayEquals(other, phone.original.readBytes())
    }

    @Test
    fun aPhotoAnotherAppSavedAfterACutShortDateWriteIsNotWrittenOverAndNothingIsKept() {
        phone.dieMidWrite = true
        died { replace(keep = false) }
        phone.dieMidWrite = false
        val other = ByteArray(6_000) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(other, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
        assertArrayEquals("what was there before the write is saved as a copy before it goes", old, phone.copies.single().second)
    }

    /** The edit (5,000 -> 3,000 bytes) dies at 1,000 and putting the original back is cut at 4,000, and no copy can be saved: the photo is a start of the ORIGINAL, longer than the edit. */
    private fun editWhosePutBackWasCutShort(keep: Boolean = true) {
        phone.dieAfter = 1_000
        phone.putBackCut = 4_000
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), replace(keep))
        phone.dieAfter = null
        phone.putBackCut = null
        phone.saveWorks = true
        assertArrayEquals("the put-back left a start of the original", old.copyOf(4_000), phone.original.readBytes())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
    }

    @Test
    fun aPutBackCutShortAfterAShrinkingEditIsWrittenBackAtTheNextStartNotKeptAsTheOnlyPhoto() {
        editWhosePutBackWasCutShort()
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the original is whole again", old, phone.original.readBytes())
        assertTrue("nothing is kept and no copy is made", backups.dir.listFiles()!!.isEmpty() && phone.copies.isEmpty())
    }

    @Test
    fun aPutBackOfADateWriteCutShortIsWrittenBackToo() {
        editWhosePutBackWasCutShort(keep = false)
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aPutBackCutShortUnderAChainedEditWritesTheFirstEditBackAndKeepsTheCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        // The second edit (3,000 -> 2,000 bytes) dies at 1,000; putting the first edit back is cut at 2,500: longer than the second edit.
        phone.dieAfter = 1_000
        phone.putBackCut = 2_500
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.replace(item, second) })
        phone.dieAfter = null
        phone.putBackCut = null
        phone.saveWorks = true
        assertArrayEquals(new.copyOf(2_500), phone.original.readBytes())
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the first edit is whole again", new, phone.original.readBytes())
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun anUndoCutShortOnAnEditThatGrewTheFileIsFinishedAtTheNextStart() {
        val grown = File(dir, "grown.jpg").apply { writeBytes(ByteArray(8_000) { (it * 11 + 2).toByte() }) }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, grown) })
        phone.writes.clear()
        // Undo writes the camera original (5,000) over the edit (8,000) and dies at 1,000; putting the edit back is cut at 6,000: longer than the camera original.
        phone.dieAfter = 1_000
        phone.putBackCut = 6_000
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.undo(item) })
        phone.dieAfter = null
        phone.putBackCut = null
        phone.saveWorks = true
        assertEquals(6_000L, phone.original.length())
        // A start of the edit, longer than the camera original: still ours, and the Undo the owner asked for is finished.
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the camera original is back", old, phone.original.readBytes())
        assertTrue(phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aPhotoThatCannotBeComparedIsLeftAloneUntilItCan() {
        editWhosePutBackWasCutShort()
        phone.readFails = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals("nothing is written or deleted on a guess", old.copyOf(4_000), phone.original.readBytes())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(backups.pendingFile(item.id).isFile)
        phone.readFails = false
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.original.readBytes())
    }

    @Test
    fun aComparisonReadThatCameOutShortLeavesThePhotoAloneToo() {
        editWhosePutBackWasCutShort()
        phone.readShort = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(old.copyOf(4_000), phone.original.readBytes())
        assertTrue(backups.pendingFile(item.id).isFile)
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(phone.copies.isEmpty())
    }

    @Test
    fun aComparisonCopiesNothingOutSoAFullDiskStillSettlesTheWrite() {
        // A put-back cut short by a full disk; the disk is still full at the next start: the app's own folder takes nothing.
        editWhosePutBackWasCutShort()
        phone.appFolderFull = true
        phone.copiedIntoTheApp = 0
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the original is whole again", old, phone.original.readBytes())
        assertEquals("the photo was read where it is, never copied into the app", 0, phone.copiedIntoTheApp)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aStartThatWaitsWritesNoCopyOfThePhotoWithItsLocationIntoTheApp() {
        // The photo is another app's and its original cannot be saved yet: every start looks again, and none of them copies the photo out.
        editWhosePutBackWasCutShort()
        anotherAppSavedItSomewhereBetween()
        phone.saveWorks = false
        phone.copiedIntoTheApp = 0
        repeat(3) { assertEquals(0, runBlocking { restart().recover(now) }) }
        assertEquals(0, phone.copiedIntoTheApp)
        assertEquals("the folder holds the note, the original and the new bytes only", setOf("7.json", "7.pending", "7.new"), backups.dir.list()!!.toSet())
    }

    /** A put-back that power loss cut short: the size is ahead of the data, a start of the original and then 1,000 zeros. Only our own write leaves that. */
    private fun putBackWithATailOfZeros() {
        phone.original.writeBytes(old.copyOf(4_000).also { it.fill(0, 3_000, 4_000) })
    }

    /** Another app's save, between the edit's length and the original's, that is no start of the original. */
    private fun anotherAppSavedItSomewhereBetween() {
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
    }

    /** A zero-tailed put-back is provably ours: it is written back, nothing is saved as a copy (a copy would publish the location again), at any hour. */
    private fun aZeroTailedPutBackIsWrittenBack(keep: Boolean, minutes: Long) {
        editWhosePutBackWasCutShort(keep)
        putBackWithATailOfZeros()
        now += minutes * 60_000L
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals("the original is whole again", old, phone.original.readBytes())
        assertTrue("no copy is published for a photo that only needed its original back", phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aZeroTailedPutBackOfADateWriteIsWrittenBackWithNoCopy() = aZeroTailedPutBackIsWrittenBack(keep = false, minutes = 0)

    @Test
    fun aZeroTailedPutBackOfAReplaceIsWrittenBackWithinTheHour() = aZeroTailedPutBackIsWrittenBack(keep = true, minutes = 59)

    @Test
    fun aZeroTailedPutBackOfAReplaceIsWrittenBackAfterTheHour() = aZeroTailedPutBackIsWrittenBack(keep = true, minutes = 61)

    @Test
    fun aPhotoThatIsAStartOfTheOriginalAndThenAnythingButZerosIsAnotherAppsSave() {
        editWhosePutBackWasCutShort()
        phone.original.writeBytes(old.copyOf(4_000).also { it[3_999] = 1 })
        val photo = phone.original.readBytes()
        assertEquals(0, runBlocking { restart().recover(now) })
        assertOriginalSavedAsACopyAndPhotoLeft(photo)
    }

    @Test
    fun aDateWritesPendingCopyIsSavedAsACopyBeforeItGoesWhenThePhotoIsAnotherAppsSave() {
        editWhosePutBackWasCutShort(keep = false)
        anotherAppSavedItSomewhereBetween()
        val photo = phone.original.readBytes()
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals("the photo is not written over", photo, phone.original.readBytes())
        assertArrayEquals("the only complete original is a copy before the pending file goes", old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aReplacesPendingCopyWhoseHourIsOverIsSavedAsACopyBeforeItGoes() {
        editWhosePutBackWasCutShort()
        anotherAppSavedItSomewhereBetween()
        now += OriginalBackups.KEEP_MS + 1
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aReplacesPendingCopyWithinItsHourIsSavedAsACopyToo() {
        editWhosePutBackWasCutShort()
        anotherAppSavedItSomewhereBetween()
        val photo = phone.original.readBytes()
        assertEquals(0, runBlocking { restart().recover(now) })
        assertOriginalSavedAsACopyAndPhotoLeft(photo)
    }

    @Test
    fun aPendingCopyThatCannotBeSavedAsACopyWaitsForALaterStartInsteadOfGoing() {
        editWhosePutBackWasCutShort(keep = false)
        anotherAppSavedItSomewhereBetween()
        phone.saveWorks = false
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals("the only complete original is still there", old, backups.pendingFile(item.id).readBytes())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(phone.copies.isEmpty())
        phone.saveWorks = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    /** The edit is 12,000 bytes over a 20,000-byte original; the power goes with the forward write at the edit's full length: [data] bytes of it, then zeros. */
    private fun aPowerCutLeavesAFullLengthZeroTail(data: Int, minutes: Long): Pair<ByteArray, ByteArray> {
        val bigOld = ByteArray(20_000) { (it * 7 + 3).toByte() }
        val bigNew = ByteArray(12_000) { (it * 13 + 1).toByte() }
        phone.original.writeBytes(bigOld)
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, File(dir, "big.jpg").apply { writeBytes(bigNew) }) } }
        phone.dieMidWrite = false
        val tail = ByteArray(bigNew.size).also { System.arraycopy(bigNew, 0, it, 0, data) }
        phone.original.writeBytes(tail)
        now += minutes * 60_000L
        assertEquals(1, runBlocking { restart().recover(now) })
        return bigOld to tail
    }

    private fun aLongZeroTailAtTheEditsLengthIsOursAndPutBackWithNoCopy(minutes: Long) {
        val (bigOld, _) = aPowerCutLeavesAFullLengthZeroTail(data = 2_000, minutes = minutes)
        assertArrayEquals("the original is back over the photo the power cut left", bigOld, phone.original.readBytes())
        assertTrue("a start of the new bytes is proved ours by the copy kept of them: nothing is saved", phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aLongZeroTailAtTheEditsFullLengthIsPutRightWithinTheHour() = aLongZeroTailAtTheEditsLengthIsOursAndPutBackWithNoCopy(59)

    @Test
    fun aLongZeroTailAtTheEditsFullLengthIsPutRightAfterTheHour() = aLongZeroTailAtTheEditsLengthIsOursAndPutBackWithNoCopy(61)

    @Test
    fun aLongZeroTailLongerThanTheEditIsAnotherAppsSave() {
        val bigOld = ByteArray(20_000) { (it * 7 + 3).toByte() }
        val bigNew = ByteArray(12_000) { (it * 13 + 1).toByte() }
        phone.original.writeBytes(bigOld)
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, File(dir, "big.jpg").apply { writeBytes(bigNew) }) } }
        phone.dieMidWrite = false
        // Longer than the edit and no start of the original: nothing of ours leaves that, whatever its tail.
        val other = ByteArray(15_000).also { System.arraycopy(bigNew, 0, it, 0, 2_000) }
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(other, phone.original.readBytes())
        assertEquals(listOf("IMG_7_original.jpg"), phone.copies.map { it.first })
        assertArrayEquals(bigOld, phone.copies.single().second)
    }

    @Test
    fun aPhotoUnreadableForThirtyDaysWhoseWriteHasNoPendingCopyIsGivenUpWithNothingToSave() {
        firstReplaceLeftWithoutItsNote(diskStaysFull = true)
        phone.original.delete()
        now += 31 * 24 * 60 * 60_000L
        assertEquals(0, runBlocking { restart().recover(now) })
        assertNull(backups.note(item.id))
        assertTrue(phone.copies.isEmpty())
    }

    @Test
    fun aPhotoShorterThanTheEditThatIsNoStartOfEitherIsAnotherAppsSaveAndIsNotWrittenOver() {
        // Another app's smaller save (a crop, a re-encode) after a note that waited: the copy of the new bytes tells it from a start of the edit.
        editWhosePutBackWasCutShort()
        val other = ByteArray(2_000) { (it * 5 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { restart().recover(now) })
        assertOriginalSavedAsACopyAndPhotoLeft(other)
    }

    @Test
    fun aPhotoShorterThanTheEditThatCannotBeSavedAsACopyIsNotWrittenOver() {
        editWhosePutBackWasCutShort()
        val other = ByteArray(2_000) { (it * 5 + 9).toByte() }
        phone.original.writeBytes(other)
        phone.saveWorks = false
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(other, phone.original.readBytes())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(backups.pendingFile(item.id).isFile)
        phone.saveWorks = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertOriginalSavedAsACopyAndPhotoLeft(other)
    }

    @Test
    fun aPhotoOfExactlyTheEditsLengthThatIsNotTheEditIsAnotherAppsSaveNotACutShortWrite() {
        // Remove location writes the same number of bytes: the edit is as long as the original, so no cut-short write is that long.
        val same = File(dir, "same.jpg").apply { writeBytes(ByteArray(old.size) { (it * 13 + 1).toByte() }) }
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, same) } }
        phone.dieMidWrite = false
        val other = ByteArray(old.size) { (it * 3 + 9).toByte() }
        phone.original.writeBytes(other)
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals("another app's save of the same length is not written over, with the location back in it", other, phone.original.readBytes())
        assertArrayEquals("the original is saved as a copy next to it", old, phone.copies.single().second)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aCopyThatThrowsLeavesTheNoteWaitingInsteadOfEndingTheRecovery() {
        editWhosePutBackWasCutShort(keep = false)
        anotherAppSavedItSomewhereBetween()
        phone.saveThrows = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(backups.pendingFile(item.id).isFile)
        phone.saveThrows = false
        assertEquals(0, runBlocking { restart().recover(now) })
        assertArrayEquals(old, phone.copies.single().second)
    }

    @Test
    fun aCopyThatThrowsAfterItsRowWasPublishedLeavesTheNoteWaitingToo() {
        // The library query after the insert is guarded on the phone; if it still threw, the row is there and the original is still in the app.
        editWhosePutBackWasCutShort(keep = false)
        anotherAppSavedItSomewhereBetween()
        phone.saveThrowsAfterInsert = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertArrayEquals("the original is not deleted for a copy that was not confirmed", old, backups.pendingFile(item.id).readBytes())
    }

    @Test
    fun aReplaceWhoseCopyThrowsEndsKeptInTheAppInsteadOfThrowingIntoTheScreen() {
        phone.dieAfter = 1_000
        phone.everyWriteDies = true
        phone.saveThrows = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), replace())
        assertTrue(backups.pendingFile(item.id).isFile)
    }

    /** A second photo whose write was cut short, with its pending copy of the original. */
    private fun anotherInterruptedWrite(id: Long) {
        backups.prepare(id)!!.writeBytes(old)
        backups.begin(BackupNote(id, false, item.mime, item.name, item.relativePath, Fingerprint.of(old.inputStream()), Fingerprint.of(newFile), BackupState.WRITING, 0))
    }

    @Test
    fun aPhotoThatCannotBePutRightDoesNotStopTheRecoveryOfTheOthers() {
        editWhosePutBackWasCutShort()
        anotherInterruptedWrite(9)
        // The first photo (7) is put right and then the library cannot be told: that photo throws, the one after it is still looked at.
        phone.changedThrows = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertNull("the photo after the one that threw is settled", backups.note(9))
    }

    @Test
    fun aChainedReplaceThatCannotPutTheFirstEditBackSavesItAsACopyNamedForWhatItIs() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 1_000
        phone.everyWriteDies = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.SAVED_AS_COPY), runBlocking { engine.replace(item, second) })
        assertEquals(listOf("IMG_7_earlier.jpg"), phone.copies.map { it.first })
        assertArrayEquals("the first edit, not the camera original", new, phone.copies.single().second)
    }

    @Test
    fun aChainedWriteRecoveredWithoutWriteAccessSavesTheFirstEditAsACopyNamedForWhatItIs() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        phone.canManage = false
        assertEquals(1, runBlocking { restart().recover(now) })
        assertEquals("only the first edit is saved, under its own name: not the cut-short photo still in place", listOf("IMG_7_earlier.jpg"), phone.copies.map { it.first })
        assertArrayEquals(new, phone.copies.single().second)
    }

    /**
     * A date written into the file, or Remove location, is cut from the bytes the photo holds when it is read. An unfinished write of the photo
     * (here a put-back cut at 4,000 bytes, the photo left half-written) is put right inside the replace, so the bytes are stale by then.
     */
    private fun aChangeCutFromAHalfWrittenPhoto(keep: Boolean) {
        editWhosePutBackWasCutShort()
        val halfWritten = phone.original.readBytes()
        val stale = File(dir, "stale.jpg").apply { writeBytes(halfWritten.copyOf(halfWritten.size - 1) + byteArrayOf(42)) }
        val basedOn = Fingerprint.of(halfWritten.inputStream())
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.STALE), runBlocking { engine.replace(item, stale, keep = keep, basedOn = basedOn) })
        assertArrayEquals("the original is back, whole, and nothing stale went over it", old, phone.original.readBytes())
        assertTrue("only the put-back was written", phone.writes.none { it.contentEquals(stale.readBytes()) })
        assertTrue("nothing is left half done", backups.dir.listFiles()!!.isEmpty())
        // The caller reads the photo again: made from the original, the change goes through.
        val again = File(dir, "again.jpg").apply { writeBytes(old.copyOf(old.size - 1) + byteArrayOf(43)) }
        val r = runBlocking { engine.replace(item, again, keep = keep, basedOn = Fingerprint.of(old.inputStream())) }
        assertEquals(ReplaceOutcome.Replaced(item, undoable = keep), r)
        assertArrayEquals(again.readBytes(), phone.original.readBytes())
    }

    @Test
    fun aDateWrittenFromAHalfWrittenPhotoIsRefusedAndTheOriginalIsNotLost() = aChangeCutFromAHalfWrittenPhoto(keep = false)

    @Test
    fun aLocationRemovedFromAHalfWrittenPhotoIsRefusedAndTheOriginalIsNotLost() = aChangeCutFromAHalfWrittenPhoto(keep = true)

    @Test
    fun aChangeMadeFromTheBytesThePhotoStillHoldsAfterASettleGoesThrough() {
        firstReplaceLeftWithoutItsNote()
        val basedOn = Fingerprint.of(phone.original)
        val dated = File(dir, "dated.jpg").apply { writeBytes(new.copyOf(new.size - 1) + byteArrayOf(44)) }
        // The interrupted keep is finished first and the photo is as it was read: nothing is stale.
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, dated, keep = true, basedOn = basedOn) })
    }

    @Test
    fun aRecoveryThatIsCancelledWhileItWaitsForAPhotoIsCancelledNotSwallowed() {
        editWhosePutBackWasCutShort()
        runBlocking {
            val inside = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(item.id) { inside.complete(Unit); release.await() } }
            withTimeout(10_000) { inside.await() }
            var returned = false
            val recovery = launch(Dispatchers.Default) {
                restart().recover(now)
                returned = true
            }
            delay(300)
            recovery.cancel()
            recovery.join()
            release.complete(Unit)
            holder.join()
            assertFalse("the cancel reaches the caller", returned)
        }
    }

    @Test
    fun anUndoPlanThatThrowsIsUnknownNotAnExceptionIntoTheScreen() {
        replace()
        phone.canReadThrows = true
        assertEquals(UndoPlan.UNKNOWN, undoPlan())
    }

    /** An unfinished write whose put-back lands and then the library cannot be told: settling it throws. */
    private fun anUnfinishedWriteWhoseSettleThrows() {
        editWhosePutBackWasCutShort()
        phone.changedThrows = true
    }

    @Test
    fun anUndoPlanOfAWriteThatCannotBeSettledIsUnknownInsteadOfAnException() {
        anUnfinishedWriteWhoseSettleThrows()
        assertEquals(UndoPlan.UNKNOWN, runBlocking { engine.undoPlan(item) })
    }

    @Test
    fun aBackupPlanOfAWriteThatCannotBeSettledIsUnknownInsteadOfAnException() {
        anUnfinishedWriteWhoseSettleThrows()
        assertEquals(BackupPlan.UNKNOWN, runBlocking { engine.backupFor(item) })
    }

    @Test
    fun aReplaceOverAWriteThatCannotBeSettledIsUnsettledInsteadOfAnException() {
        anUnfinishedWriteWhoseSettleThrows()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED), runBlocking { engine.replace(item, newFile) })
    }

    @Test
    fun anUndoOverAWriteThatCannotBeSettledIsUnsettledInsteadOfAnException() {
        anUnfinishedWriteWhoseSettleThrows()
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED), runBlocking { engine.undo(item) })
    }

    @Test
    fun aSweepOverAWriteThatCannotBeSettledEndsWithoutAnException() {
        anUnfinishedWriteWhoseSettleThrows()
        runBlocking { engine.sweepExpired() }
    }

    @Test
    fun aComparisonCopyLeftByAKillIsRemovedAtTheNextStart() {
        replace()
        backups.probeFile(item.id).writeBytes(old)
        runBlocking { restart().recover(now) }
        assertFalse(backups.probeFile(item.id).exists())
        assertTrue("the kept original stays", backups.keptFile(item.id).isFile)
    }

    @Test
    fun forgettingAPhotoRemovesItsComparisonCopyToo() {
        replace()
        backups.probeFile(item.id).writeBytes(old)
        backups.forget(item.id)
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aPhotoThatCannotBeReadIsGivenUpAfterThirtyDaysOnlyWhenTheLocationCanBeRead() {
        phone.dieMidWrite = true
        died { replace() }
        phone.dieMidWrite = false
        phone.original.delete()
        now += 31 * 24 * 60 * 60_000L
        // Without the right to read the location every photo reads back as nothing: that is not a photo that is gone.
        phone.canReadLocation = false
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(backups.pendingFile(item.id).isFile)
        phone.canReadLocation = true
        // The only complete original is saved as a copy first; when that cannot be done the note keeps waiting.
        phone.saveWorks = false
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(backups.pendingFile(item.id).isFile)
        phone.saveWorks = true
        assertEquals(0, runBlocking { restart().recover(now) })
        assertNull("a photo that stays unreadable with the access on is given up", backups.note(item.id))
        assertArrayEquals("with its original saved next to where it was", old, phone.copies.single().second)
    }

    @Test
    fun withoutTheRightToReadTheLocationAnUnfinishedWriteIsLeftAloneAndWaits() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        val cutShort = phone.original.readBytes()
        phone.canReadLocation = false
        assertEquals(0, runBlocking { restart().recover(now) })
        runBlocking { engine.sweepExpired() }
        assertEquals("backupFor cannot promise anything", BackupPlan.UNKNOWN, runBlocking { engine.backupFor(item) })
        assertArrayEquals("a photo that reads back redacted is not judged or rewritten", cutShort, phone.original.readBytes())
        assertTrue(phone.copies.isEmpty())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue(backups.pendingFile(item.id).exists())
        phone.canReadLocation = true
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(new, phone.original.readBytes())
    }

    @Test
    fun theCopyDecisionKeepsACopyOnlyWhenItReadsBackEqualAndRemovesAnyOtherThatWasInserted() {
        val file = File(dir, "orig.bin").apply { writeBytes(old) }
        val removed = ArrayList<String>()
        assertTrue(VerifiedCopy.save(file, insert = { "a" }, readBack = { Fingerprint.of(file) }, remove = { removed += it }))
        assertFalse(VerifiedCopy.save(file, insert = { "b" }, readBack = { Fingerprint(1, "00".repeat(32)) }, remove = { removed += it }))
        assertFalse(VerifiedCopy.save(file, insert = { "c" }, readBack = { null }, remove = { removed += it }))
        assertFalse(VerifiedCopy.save(file, insert = { "d" }, readBack = { error("unreadable") }, remove = { removed += it }))
        assertFalse(VerifiedCopy.save(file, insert = { null }, readBack = { Fingerprint.of(file) }, remove = { removed += "never" }))
        assertFalse(VerifiedCopy.save(file, insert = { "e" }, readBack = { null }, remove = { error("cannot remove") }))
        assertEquals(listOf("b", "c", "d"), removed)
    }

    @Test
    fun aKeptNoteWhoseFileIsGoneIsDeletedBySweepsAndIsNotWaitedFor() {
        replace()
        backups.keptFile(item.id).delete()
        assertNull("a dead note is not an hour to wait for", backups.nextExpiryMs())
        backups.expire(item.id)
        assertNull(backups.note(item.id))
    }

    @Test
    fun aKeepFinishedPastTheHourGoesInsteadOfKeepingTheOriginalLonger() {
        firstReplaceLeftWithoutItsNote()
        now += OriginalBackups.KEEP_MS
        assertEquals(0, runBlocking { restart().recover(now) })
        assertTrue("the original, with its location, is not kept past the hour the dialog promised", backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aKeepFinishedLateKeepsTheHourOfTheOriginalAndTheTimerKnowsWhenItEnds() {
        firstReplaceLeftWithoutItsNote()
        val began = backups.note(item.id)!!.atMs
        now += 30 * 60_000L
        runBlocking { restart().recover(now) }
        assertEquals(began, backups.note(item.id)!!.atMs)
        assertEquals(began + OriginalBackups.KEEP_MS, backups.nextExpiryMs())
    }

    @Test
    fun aWriteNoteAnOlderBuildLeftOverABackupThatDidNotMatchThePhotoNeverReplacesThatBackup() {
        val second = firstReplaceThenSecondBytes()
        // An older build wrote over a photo another app had changed, and was killed after the last byte: the note carries the camera original.
        val foreign = ByteArray(2_700) { (it * 13 + 1).toByte() }
        phone.original.writeBytes(foreign)
        val older = backups.kept(item.id)!!
        backups.prepare(item.id)!!.writeBytes(foreign)
        backups.begin(
            BackupNote(item.id, false, item.mime, item.name, item.relativePath, Fingerprint.of(phone.original), Fingerprint.of(second), BackupState.WRITING, 0, older = older),
        )
        phone.original.writeBytes(second.readBytes())
        assertEquals(0, runBlocking { restart().recover(now) })
        // As in a write made now: the backup stays as it was (its note still names the first edit, which the photo no longer is), so Undo of it
        // saves the camera original as a copy instead of writing it over bytes it was not made for; the other app's version is not kept.
        assertEquals(older, backups.note(item.id))
        assertArrayEquals("the camera original is still the kept file", old, backups.keptFile(item.id).readBytes())
        assertFalse(backups.pendingFile(item.id).exists())
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.copies.single().second)
        assertArrayEquals(second.readBytes(), phone.original.readBytes())
    }

    @Test
    fun atStartTheCameraOriginalOfAWriteWhoseCopyTheSystemRemovedIsKept() {
        val second = firstReplaceThenSecondBytes()
        // Defensive: something cleared the pending copy of a write that never landed (the photo is the first edit still).
        secondReplaceStartedWriting(second)
        backups.pendingFile(item.id).delete()
        assertEquals(0, runBlocking { restart().recover(now) })
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aHalfWrittenPhotoWhoseCopyTheSystemRemovedKeepsTheCameraOriginalFollowingIt() {
        val second = firstReplaceThenSecondBytes()
        secondReplaceStartedWriting(second)
        backups.pendingFile(item.id).delete()
        phone.original.writeBytes(second.readBytes().copyOf(100))
        assertEquals(0, runBlocking { restart().recover(now) })
        assertEquals(Fingerprint.of(phone.original), backups.note(item.id)!!.target)
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aCopyThatReadsBackWrongIsRemovedAndTheKeptOriginalSurvivesItsUndo() {
        replace()
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        phone.saveLandsWrong = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.CHANGED_SINCE), runBlocking { engine.undo(item) })
        assertTrue(phone.copies.isEmpty())
        assertArrayEquals("the backup is not deleted on the word of a copy that did not verify", old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
    }

    @Test
    fun aCopyThatReadsBackWrongLeavesAnUnfinishedWriteUnsettledAtRecoveryUntilACopyVerifies() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        phone.canManage = false
        phone.saveLandsWrong = true
        runBlocking { restart().recover(now) }
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        assertTrue("the first edit is still where it was kept", backups.pendingFile(item.id).exists())
        phone.saveLandsWrong = false
        assertEquals(1, runBlocking { restart().recover(now) })
        assertArrayEquals(new, phone.copies.single { it.first == "IMG_7_earlier.jpg" }.second)
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun aCopyThatReadsBackWrongIsNeverTakenForTheWriteBackOfAFailedReplace() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.everyWriteDies = true
        phone.saveLandsWrong = true
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.replace(item, second) })
        assertTrue(backups.pendingFile(item.id).exists())
    }

    @Test
    fun theCopyCheckNeedsAReadBackThatIsTheFileItself() {
        val file = File(dir, "check.bin").apply { writeBytes(old) }
        assertTrue(CopyCheck.holds(file, Fingerprint.of(file)))
        assertFalse(CopyCheck.holds(file, null))
        assertFalse(CopyCheck.holds(file, Fingerprint(file.length(), "00".repeat(32))))
        assertFalse(CopyCheck.holds(File(dir, "missing.bin"), Fingerprint.of(file)))
    }

    @Test
    fun anUndoWithoutTheRightToReadTheLocationChangesNothingAndSaysSo() {
        replace()
        phone.canReadLocation = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.LOCATION_HIDDEN), runBlocking { engine.undo(item) })
        assertTrue(phone.copies.isEmpty())
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertArrayEquals(new, phone.original.readBytes())
    }

    @Test
    fun anUndoOfAPhotoThatAlreadyIsTheOriginalMakesNoDuplicate() {
        replace()
        phone.original.writeBytes(old)
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.undo(item) })
        assertTrue(phone.copies.isEmpty())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aFollowThatLosesTheRaceToAWriteThatBeganInBetweenChangesNothing() {
        firstReplaceThenSecondBytes()
        val kept = backups.kept(item.id)!!
        val before = Fingerprint.of(phone.original)
        phone.original.writeBytes(dated)
        // While the follow hashes the photo, a write of the same photo begins from another OriginalBackups over the folder (a second screen's
        // engine). The lock is the process's, so within one process this cannot interleave; the compare-and-set is the second line.
        phone.onFingerprint = {
            OriginalBackups(backups.dir) { now }.begin(
                BackupNote(item.id, false, item.mime, item.name, item.relativePath, Fingerprint.of(phone.original), kept.original, BackupState.WRITING, 0, older = kept),
            )
        }
        assertFalse(engine.followWrite(item, before))
        assertEquals("the write note is not overwritten with a stale kept note", BackupState.WRITING, backups.note(item.id)!!.state)
        assertEquals(kept, backups.note(item.id)!!.older)
    }

    @Test
    fun theNextWriteOfThatPhotoSettlesItFirstAndChainsOntoTheKeptOriginal() {
        firstReplaceLeftWithoutItsNote()
        secondReplaceAfterwards()
        assertCameraOriginalStillUndoable()
    }

    @Test
    fun anUndoOfThatPhotoSettlesItFirstAndPutsTheOriginalBack() {
        firstReplaceLeftWithoutItsNote()
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun anUndoPutsAnUnfinishedWriteRightAndThenGoesOnToTheCameraOriginal() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.undo(item) })
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun anUndoAfterARecoveryWithoutWriteAccessPutsTheCameraOriginalOverTheCutShortPhoto() {
        val second = firstReplaceThenSecondBytes()
        phone.dieMidWrite = true
        died { runBlocking { engine.replace(item, second) } }
        phone.dieMidWrite = false
        // No media management now: the first edit is saved as a copy and the photo stays cut short. Undo asks and writes the original over it.
        phone.canManage = false
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.undo(item) })
        assertArrayEquals("the first edit was saved as a copy", new, phone.copies.single { it.first == "IMG_7_earlier.jpg" }.second)
        assertArrayEquals(old, phone.original.readBytes())
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun anUndoIsRefusedWhileAnUnfinishedWriteCannotBeSettledAndNothingIsDeleted() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.everyWriteDies = true
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.replace(item, second) })
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED), runBlocking { engine.undo(item) })
        assertArrayEquals(old, backups.keptFile(item.id).readBytes())
        assertTrue(backups.pendingFile(item.id).exists())
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
    }

    @Test
    fun aTurnIsRefusedWhileAnUnfinishedWriteCannotBeSettledAndRunsOnceItCan() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.everyWriteDies = true
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.replace(item, second) })
        assertEquals("refused", runBlocking { engine.writeInPlace(item, { "refused" }) { "ran" } })
        phone.dieAfter = null
        phone.everyWriteDies = false
        phone.saveWorks = true
        assertEquals("ran", runBlocking { engine.writeInPlace(item, { "refused" }) { "ran" } })
        assertArrayEquals("the unfinished write was put right first", new, phone.original.readBytes())
    }

    @Test
    fun aKeepWithoutItsPendingCopyNeverDeletesTheKeptFileAndFinishingNeedsTheKeptFileToBeTheOriginal() {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        val note = backups.note(item.id)!!
        backups.begin(note)
        assertFalse(backups.keep(item.id))
        assertArrayEquals("the kept file is not deleted for nothing", old, backups.keptFile(item.id).readBytes())
        // Its bytes are not the original the write note names: nothing is finished.
        backups.keptFile(item.id).writeBytes(byteArrayOf(9, 9))
        assertEquals(OriginalBackups.Finish.NOTHING, backups.finishKeep(item.id))
        assertEquals(BackupState.WRITING, backups.note(item.id)!!.state)
        // With a pending copy beside it, it is keep() that finishes the job, not this.
        backups.keptFile(item.id).writeBytes(old)
        backups.pendingFile(item.id).writeBytes(old)
        assertEquals(OriginalBackups.Finish.NOTHING, backups.finishKeep(item.id))
        backups.pendingFile(item.id).delete()
        val began = backups.note(item.id)!!.atMs
        now += 20 * 60_000L
        assertEquals(OriginalBackups.Finish.DONE, backups.finishKeep(item.id))
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertEquals("a late recovery does not give the original a new hour", began, backups.note(item.id)!!.atMs)
    }

    @Test
    fun aSweepNeverWaitsForAPhotoAnotherWriteHoldsAndTakesItAtTheNextOne() {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        now += OriginalBackups.KEEP_MS
        runBlocking {
            val inside = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(item.id) { inside.complete(Unit); release.await() } }
            withTimeout(10_000) { inside.await() }
            withTimeout(10_000) { engine.sweepExpired() }
            assertTrue("the busy photo is skipped", backups.keptFile(item.id).isFile)
            release.complete(Unit)
            holder.join()
            withTimeout(10_000) { engine.sweepExpired() }
        }
        assertTrue(backups.dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aDialogNobodyAnswersEndsAsCouldNotAskReleasesThePhotoAndALaterAnswerIsLost() {
        val answers = DialogAnswer(timeoutMs = 100)
        phone.dialog = answers
        phone.canManage = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.COULD_NOT_ASK), runBlocking { withTimeout(10_000) { engine.replace(item, newFile) } })
        assertArrayEquals("nothing was touched", old, phone.original.readBytes())
        assertEquals("a late answer is told apart from a lost one", DialogAnswer.Delivered.TOO_LATE, answers.answer(true, DialogAnswer.Kind.WRITE))
        runBlocking { withTimeout(2_000) { PhotoWriteLocks.withLock(item.id) { } } }
        // The retry shows the dialog again, and an answer that comes from anywhere in the process completes it.
        val retry = DialogAnswer(timeoutMs = 10_000)
        phone.dialog = retry
        runBlocking {
            val r = async(Dispatchers.Default) { engine.replace(item, newFile) }
            withTimeout(10_000) { while (!retry.isWaiting) delay(10) }
            assertEquals(DialogAnswer.Delivered.TO_WAITER, retry.answer(true, DialogAnswer.Kind.WRITE))
            assertEquals(ReplaceOutcome.Replaced(item, undoable = true), withTimeout(10_000) { r.await() })
        }
    }

    @Test
    fun theBackupPlanSaysWhatAReplaceWouldDoAboutTheKeptOriginal() {
        assertEquals(BackupPlan.NEW, runBlocking { engine.backupFor(item) })
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        assertEquals(BackupPlan.CHAINED, runBlocking { engine.backupFor(item) })
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        assertTrue("there is still a backup", engine.canUndo(item.id))
        assertEquals(BackupPlan.NONE, runBlocking { engine.backupFor(item) })
    }

    @Test
    fun theBackupPlanOfAPhotoWhoseKeepWasInterruptedIsWhatTheWriteThenDoesNotWhatTheNoteSaysNow() {
        firstReplaceLeftWithoutItsNote()
        assertFalse("the write note hides the backup from canUndo", engine.canUndo(item.id))
        assertEquals("the dialog settles first, as the write does, so it can promise the chain", BackupPlan.CHAINED, runBlocking { engine.backupFor(item) })
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), runBlocking { engine.replace(item, File(dir, "again.jpg").apply { writeBytes(ByteArray(2_500) { (it * 17 + 5).toByte() }) }) })
        assertTrue("and the write did chain", backups.note(item.id)!!.chained)
    }

    @Test
    fun theBackupPlanIsUnknownWhileAnotherWriteHoldsThePhoto() {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        runBlocking {
            val inside = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(item.id) { inside.complete(Unit); release.await() } }
            withTimeout(10_000) { inside.await() }
            assertEquals(BackupPlan.UNKNOWN, withTimeout(10_000) { engine.backupFor(item) })
            release.complete(Unit)
            holder.join()
        }
    }

    @Test
    fun theBackupPlanIsUnknownWhileAnUnfinishedWriteCannotBeSettled() {
        val second = firstReplaceThenSecondBytes()
        phone.writes.clear()
        phone.dieAfter = 100
        phone.everyWriteDies = true
        phone.saveWorks = false
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.KEPT_IN_APP), runBlocking { engine.replace(item, second) })
        assertEquals(BackupPlan.UNKNOWN, runBlocking { engine.backupFor(item) })
    }

    @Test
    fun theBackupPlanIsUnknownWithoutTheRightToReadTheLocation() {
        assertEquals(ReplaceOutcome.Replaced(item, undoable = true), replace())
        phone.canReadLocation = false
        assertEquals("the photo would read back redacted and look changed: nothing can be promised", BackupPlan.UNKNOWN, runBlocking { engine.backupFor(item) })
        phone.canReadLocation = true
        assertEquals(BackupPlan.CHAINED, runBlocking { engine.backupFor(item) })
    }

    private fun undoPlan() = runBlocking { engine.undoPlan(item) }

    @Test
    fun anUndoPlanOfAPhotoStillHoldingTheEditPutsTheOriginalBackAndSavesNoCopy() {
        assertEquals("nothing kept, nothing promised", UndoPlan.UNKNOWN, undoPlan())
        replace()
        assertEquals(UndoPlan.PUTS_BACK, undoPlan())
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.undo(item) })
        assertTrue(phone.copies.isEmpty())
    }

    @Test
    fun anUndoPlanOfAChangedPhotoSavesACopyAndSaysWithItsLocationOnlyWhenTheOriginalHoldsOne() {
        phone.original.writeBytes(MetadataFixtures.jpeg())
        replace()
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        assertEquals(UndoPlan.SAVES_COPY_WITH_LOCATION, undoPlan())
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
        assertTrue("and it does: the copy carries the location", phone.copies.single().second.let { LocationStrip.plan(ArraySource(it)) } is StripPlan.Strip)
    }

    @Test
    fun anUndoPlanOfAChangedPhotoWhoseOriginalHoldsNoLocationSavesACopyWithoutPromisingOne() {
        phone.original.writeBytes(MetadataFixtures.jpeg(exif = MetadataFixtures.tiff(little = false, gps = false), xmp = null))
        replace()
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        assertEquals(UndoPlan.SAVES_COPY, undoPlan())
        assertEquals(ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY), runBlocking { engine.undo(item) })
    }

    @Test
    fun anUndoPlanOfAnOriginalWhoseLocationThisAppCannotReadStillSaysWithItsLocation() {
        // Bytes in no format this app reads (a damaged or unknown file): the copy keeps whatever they hold, and the label does not say otherwise.
        replace()
        phone.original.writeBytes(ByteArray(4_000) { (it * 3 + 9).toByte() })
        assertEquals(UndoPlan.SAVES_COPY_WITH_LOCATION, undoPlan())
    }

    @Test
    fun anUndoPlanOfAPhotoThatAlreadyIsTheOriginalPromisesNothingBecauseUndoOnlyClearsTheBackup() {
        replace()
        phone.original.writeBytes(old)
        assertEquals(UndoPlan.UNKNOWN, undoPlan())
        assertEquals(ReplaceOutcome.Replaced(item, undoable = false), runBlocking { engine.undo(item) })
        assertTrue(phone.copies.isEmpty())
    }

    @Test
    fun anUndoPlanIsUnknownWhereUndoWouldStop() {
        replace()
        phone.canReadLocation = false
        assertEquals("no location access", UndoPlan.UNKNOWN, undoPlan())
        phone.canReadLocation = true
        assertEquals(UndoPlan.PUTS_BACK, undoPlan())
        val photo = phone.original.readBytes()
        phone.original.delete()
        assertEquals("the photo cannot be read", UndoPlan.UNKNOWN, undoPlan())
        phone.original.writeBytes(photo)
        backups.keptFile(item.id).writeBytes(byteArrayOf(1, 2, 3))
        assertEquals("a damaged backup is never written over a photo", UndoPlan.UNKNOWN, undoPlan())
    }

    @Test
    fun anUndoPlanIsUnknownWhileAnotherWriteHoldsThePhoto() {
        replace()
        runBlocking {
            val inside = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val holder = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(item.id) { inside.complete(Unit); release.await() } }
            withTimeout(10_000) { inside.await() }
            assertEquals(UndoPlan.UNKNOWN, withTimeout(10_000) { engine.undoPlan(item) })
            release.complete(Unit)
            holder.join()
        }
    }

    @Test
    fun anUndoPlanSettlesAnInterruptedKeepFirstAsUndoDoes() {
        firstReplaceLeftWithoutItsNote()
        assertEquals(UndoPlan.PUTS_BACK, undoPlan())
        assertEquals(BackupState.KEPT, backups.note(item.id)!!.state)
    }

    private fun startOf(files: List<File>, photo: ByteArray, most: Int = Int.MAX_VALUE) =
        StartMatch(files).use { m -> Fingerprint.of(Trickle(photo.inputStream(), most), m::feed); m.matches }

    @Test
    fun aPageAPowerCutLostIsZerosAndThePagesAfterItAreStillTheFiles() {
        val big = ByteArray(5 * 4_096 + 700) { (it * 31 + 7).toByte() }
        val f = File(dir, "f.bin").apply { writeBytes(big) }
        // Read whole, a little at a time, and in reads that never fall on a page bound: the pages are the file's, not the reads'.
        for (most in listOf(Int.MAX_VALUE, 1_000, 4_097)) {
            fun isStart(change: (ByteArray) -> Unit) = startOf(listOf(f), big.copyOf().also(change), most)
            assertTrue("most=$most: a page lost in the middle", isStart { it.fill(0, 4_096, 8_192) })
            assertTrue("most=$most: two pages and the last partial one", isStart { it.fill(0, 4_096, 8_192); it.fill(0, 12_288, 16_384); it.fill(0, 20_480, it.size) })
            assertTrue("most=$most: zeros to the end of a page, then the next page whole", isStart { it.fill(0, 5_000, 8_192) })
            assertFalse("most=$most: the file's bytes again inside the page the zeros began in", isStart { it.fill(0, 5_000, 8_194) })
            assertFalse("most=$most: a byte of its own in a lost page", isStart { it.fill(0, 4_096, 8_192); it[6_000] = 1 })
        }
        assertFalse("longer than the file, even with its own pages", startOf(listOf(f), big + ByteArray(1), 4_097))
    }

    @Test
    fun aComparisonThatCannotOpenOneOfItsFilesLeavesNoneOpen() {
        val a = File(dir, "a.bin").apply { writeBytes(byteArrayOf(1, 2)) }
        val gone = File(dir, "gone.bin")
        // The process's open files (Linux and macOS list them here).
        fun open() = File("/dev/fd").list()?.size ?: -1
        val before = open()
        assumeTrue(before > 0)
        repeat(200) { assertThrows(IOException::class.java) { StartMatch(listOf(a, gone)) } }
        assertTrue("open files went from $before to ${open()}", open() - before < 50)
    }

    @Test
    fun aStartIsTheFilesOwnBytesThenOnlyZerosAndNeverLongerThanTheFile() {
        val a = File(dir, "a.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val b = File(dir, "b.bin").apply { writeBytes(byteArrayOf(9, 9)) }
        fun isStart(vararg photo: Int) = startOf(listOf(a), ByteArray(photo.size) { photo[it].toByte() })
        assertTrue(isStart())
        assertTrue(isStart(1, 2))
        assertTrue(isStart(1, 2, 0, 0))
        assertTrue(isStart(1, 2, 3, 4))
        assertTrue(isStart(0, 0, 0))
        assertFalse(isStart(1, 2, 0, 5))
        assertFalse(isStart(1, 3))
        assertFalse("longer than the file, even in zeros", isStart(1, 2, 3, 4, 0))
        assertTrue("a start of either file", startOf(listOf(a, b), byteArrayOf(9, 0)))
        assertFalse(startOf(listOf(a, b), byteArrayOf(9, 0, 0)))
        // Over more than one read of the photo: the same rule at every chunk.
        val big = ByteArray(700_000) { (it * 31 + 7).toByte() }
        val c = File(dir, "c.bin").apply { writeBytes(big) }
        val cut = big.copyOf(600_000).also { it.fill(0, 400_000, 600_000) }
        assertTrue(startOf(listOf(c), cut))
        assertFalse(startOf(listOf(c), cut.also { it[550_000] = 1 }))
    }

    @Test
    fun copyNamesKeepTheExtension() {
        assertEquals("IMG_1_original.jpg", CopyNames.original("IMG_1.jpg"))
        assertEquals("clip_copy.mp4", CopyNames.copy("clip.mp4"))
        assertEquals("noext_copy", CopyNames.copy("noext"))
        assertEquals(".hidden_copy", CopyNames.copy(".hidden"))
    }
}
