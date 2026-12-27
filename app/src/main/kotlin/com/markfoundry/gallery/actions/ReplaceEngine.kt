package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.log.Log
import java.io.Closeable
import java.io.File
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What overwriting an original needs from the phone (MediaStore with ExifInterface and the decoders), or a fake in tests. */
interface OriginalPort {
    /** Media management access: writes go straight through. Without it the first write to a photo asks the system. */
    val canManage: Boolean

    /** ACCESS_MEDIA_LOCATION: what [copyOriginal] reads is the original itself, not the copy with the GPS blanked. */
    val canReadLocation: Boolean

    /** Copies the original's bytes into [to]. False when it cannot be read. */
    fun copyOriginal(item: MediaItem, to: File): Boolean

    /** The original's bytes as they are now; null when its row or its file is gone. */
    fun fingerprint(item: MediaItem): Fingerprint?

    /**
     * The original's bytes as a stream, read where they are (the same bytes [copyOriginal] reads; the caller closes it); null when it
     * cannot be opened. Nothing is written for it: a comparison needs no room and leaves no copy of the photo behind.
     */
    fun read(item: MediaItem): InputStream?

    /**
     * Writes [from] over the original (truncated first). Throws SecurityException, before anything is written, when the
     * app may not write it yet (no media management and no grant from the system dialog).
     */
    fun overwrite(item: MediaItem, from: File)

    /** One system dialog for all of [items]: true allowed, false refused, null when it could not be shown. */
    suspend fun ask(items: List<MediaItem>): Boolean?

    /** [file] opens as a picture (or a video) of [mime]: the header reads and has a size. */
    fun decodes(file: File, mime: String): Boolean

    /** The original, read back from the library, opens as a picture of its type. */
    fun originalDecodes(item: MediaItem): Boolean

    /** Free bytes where the backups are kept. */
    fun freeBytes(): Long

    /**
     * The last resort when an original cannot be put back: [file] saved as a new item named [name] next to [item]. True only when the copy
     * is in the library, written through to storage and read back equal to [file] ([CopyCheck]): the backup it replaces is deleted on that
     * answer. A copy that does not match is removed again and the answer is false.
     */
    fun saveAsCopy(item: MediaItem, file: File, name: String): Boolean

    /** After any change to the original: the library and the thumbnails must read it again. */
    fun changed(item: MediaItem)
}

/** Why nothing was replaced, or what a failure left behind. */
enum class ReplaceProblem {
    /** The new file is empty or does not open: nothing was touched. */
    BAD_OUTPUT,

    /** The original is gone or cannot be read. */
    GONE,

    /** Not enough room for the backup: nothing was touched. */
    NO_SPACE,

    /** The backup could not be made or did not match the original: nothing was touched. */
    BACKUP,

    /** The app may not read the original's location, so a rewrite would lose it: nothing was touched. */
    LOCATION_HIDDEN,

    /** The system's dialog could not be shown: nothing was touched. */
    COULD_NOT_ASK,

    /** The write failed or did not read back: the original was put back as it was. */
    RESTORED,

    /** The new file was made from bytes the photo no longer holds (an unfinished write of it was put right first, or another app saved it): nothing was written. */
    STALE,

    /** The write failed and the original could not be put back: its bytes were saved as a new item. */
    SAVED_AS_COPY,

    /** The write failed, the original could not be put back nor saved as a copy: the backup stays in the app. */
    KEPT_IN_APP,

    /**
     * An Undo was refused: the photo no longer holds what the kept backup was made for (another app changed it, or a turn of this app whose
     * follow-up did not land), so the old bytes are not put over it, and they could not be saved as a copy either. Nothing changed.
     */
    CHANGED_SINCE,

    /** An earlier write of this photo was not finished and could not be put right (no way to write it back and no room for a copy): nothing was touched. */
    UNSETTLED,

    /** An Undo was refused for [CHANGED_SINCE] and the kept original was saved as a new item next to the photo instead (the backup is then gone). */
    ORIGINAL_SAVED_AS_COPY,
}

sealed interface ReplaceOutcome {
    /**
     * The original now holds the new bytes. [undoable]: its old bytes are kept for Undo ([OriginalBackups.KEEP_MS]).
     * [pastEarlierReplace]: set on the result of an Undo whose kept backup covered more than one write of the photo (a replace, then
     * another change chained onto it: the kept file is the photo from before the first), so the Undo took all of them back and says so.
     */
    data class Replaced(val item: MediaItem, val undoable: Boolean, val pastEarlierReplace: Boolean = false) : ReplaceOutcome

    /** The user said no in the system's dialog: nothing changed. */
    data object Declined : ReplaceOutcome

    /** The app has no write access to this photo and was told not to ask ([ReplaceEngine.replace] `ask = false`): nothing changed. */
    data object NeedsAccess : ReplaceOutcome

    data class Failed(val problem: ReplaceProblem) : ReplaceOutcome {
        /** The original is as it was before (true for every problem but the last two). */
        val untouched: Boolean get() = problem != ReplaceProblem.SAVED_AS_COPY && problem != ReplaceProblem.KEPT_IN_APP
    }
}

/**
 * Overwrites an original file with new bytes and keeps its MediaStore row (id, name, folder): "Replace original" in
 * the editor, "Write to the file" for dates and location. Every path keeps these rules:
 * 1. Nothing is touched until the new file opens, there is room, and an exact copy of the original is on disk in
 *    the app ([OriginalBackups]), synced and checked against the original's size and SHA-256, with a checked copy of the new
 *    file beside it ([OriginalBackups.editFile]: what a recovery tells a cut-short write by; an Undo's new file is the kept one, there already).
 * 2. The write goes straight through when the app may write (media management, or a grant from an earlier system
 *    dialog), else after the system dialog ([OriginalPort.ask]); a SecurityException is thrown before any byte moves.
 * 3. Afterwards the original is read back: its bytes must be exactly the new file's and it must open. Anything else
 *    (an exception mid-write, a short write, a different read-back) puts the backup back and checks that too, so a
 *    truncated original is never left in the library. Should even that fail, the original's bytes are saved as a new
 *    item ("..._original"), and failing that they stay in the app; the outcome says which.
 * 4. With [keep] the backup is kept for Undo ([undo]) for [OriginalBackups.KEEP_MS]; else it is deleted once the
 *    write checks out (a date write's Undo writes the old values instead).
 * A write the app died in the middle of is put right at the next start ([recover]).
 */
class ReplaceEngine(private val port: OriginalPort, private val backups: OriginalBackups) {
    /**
     * Writes [newFile] over [item]'s file. [ask]: false makes a write the app may not do return [ReplaceOutcome.NeedsAccess]
     * instead of opening the system dialog (a batch asks once for all its items first). [basedOn]: when [newFile] was made from the photo's
     * own bytes (a date written into it, its location removed), the fingerprint of the bytes it was made from: the write is refused
     * ([ReplaceProblem.STALE]) when the photo holds anything else by the time it is locked and settled (an unfinished write of it was put
     * right first, or another app saved it), so bytes cut from a half-written photo never go over the original.
     */
    suspend fun replace(item: MediaItem, newFile: File, keep: Boolean = true, ask: Boolean = true, basedOn: Fingerprint? = null): ReplaceOutcome {
        // Without ACCESS_MEDIA_LOCATION the bytes read are a copy with the location blanked: writing them back would lose it.
        if (!port.canReadLocation) return ReplaceOutcome.Failed(ReplaceProblem.LOCATION_HIDDEN)
        if (!newFile.isFile || newFile.length() <= 0L || !port.decodes(newFile, item.mime)) return ReplaceOutcome.Failed(ReplaceProblem.BAD_OUTPUT)
        val target = Fingerprint.of(newFile)
        return swap(item, newFile, target, keep, ask, basedOn)
    }

    /**
     * Puts back the bytes kept by the last replace of [item] (only while they are kept), with the same protocol, then
     * deletes the backup. [ReplaceProblem.GONE] when there is nothing to put back, [ReplaceProblem.CHANGED_SINCE] when the photo no
     * longer holds what the replace wrote (another app changed it): putting the old bytes back would throw that change away.
     */
    suspend fun undo(item: MediaItem): ReplaceOutcome = PhotoWriteLocks.withLock(item.id) {
        // Without the right to read the location the photo reads back as a copy with it blanked: it would never match, and the "changed since"
        // answer below would save a copy that carries the location and delete the backup.
        if (!port.canReadLocation) return@withLock ReplaceOutcome.Failed(ReplaceProblem.LOCATION_HIDDEN)
        // A write that was not finished is put right first (it may be what hides the kept backup); the Undo then goes on from what that left.
        if (!settleUnfinished(item.id)) return@withLock ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED)
        val note = backups.kept(item.id) ?: return@withLock ReplaceOutcome.Failed(ReplaceProblem.GONE)
        val kept = backups.keptFile(item.id)
        // The kept copy must still be exactly what was saved: a damaged backup is never written over a photo.
        if (Fingerprint.of(kept) != note.original) {
            backups.forget(item.id)
            return@withLock ReplaceOutcome.Failed(ReplaceProblem.GONE)
        }
        val now = runCatching { port.fingerprint(item) }.getOrNull() ?: return@withLock ReplaceOutcome.Failed(ReplaceProblem.GONE)
        if (now == note.original) {
            // The photo already is the original (put back by an Undo that did not finish, or by hand): no second copy of it.
            backups.forget(item.id)
            return@withLock ReplaceOutcome.Replaced(item, undoable = false, pastEarlierReplace = note.chained)
        }
        if (now != note.target) {
            // The old bytes are not put over a photo that changed since, but they are not lost either: they become a new item next to it.
            val saved = runCatching { port.saveAsCopy(item, kept, CopyNames.original(item.name)) }.getOrDefault(false)
            if (!saved) return@withLock ReplaceOutcome.Failed(ReplaceProblem.CHANGED_SINCE)
            backups.forget(item.id)
            port.changed(item)
            return@withLock ReplaceOutcome.Failed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY)
        }
        // The current (edited) bytes become the pending backup; a failed Undo leaves the kept copy for another try.
        val outcome = swap(item, kept, note.original, keep = false, ask = true)
        if (outcome !is ReplaceOutcome.Replaced) return@withLock outcome
        backups.forget(item.id)
        outcome.copy(pastEarlierReplace = note.chained)
    }

    /**
     * Runs [write], an in-place rewrite of [item] by this app that makes no backup of its own (a turn), with the photo locked
     * ([PhotoWriteLocks]) and the kept backup following the new bytes ([followWrite]) before anything else can write the photo.
     * [refused] is the answer when an unfinished write of the photo cannot be put right first: [write] does not run then.
     */
    suspend fun <T> writeInPlace(item: MediaItem, refused: () -> T, write: suspend () -> T): T = PhotoWriteLocks.withLock(item.id) {
        // Same rule as a replace: a write note that cannot be settled means nothing is written (the turn would be put back over later).
        if (!settleUnfinished(item.id)) return@withLock refused()
        val before = withContext(Dispatchers.IO) { if (backups.kept(item.id) != null) runCatching { port.fingerprint(item) }.getOrNull() else null }
        try {
            write()
        } finally {
            if (before != null) withContext(NonCancellable + Dispatchers.IO) { runCatching { followWrite(item, before) } }
        }
    }

    /**
     * The kept backup of [item] follows a rewrite this app just made in place ([writeInPlace], or a date written by [replace] with
     * `keep = false`): [before] is what the photo held just before. Only a backup made for exactly those bytes follows, so a later replace
     * still chains onto it and keeps the camera original; a change from another app is not followed (the kept file is then no longer this
     * photo's history). The caller holds the photo's lock. True when the note moved.
     */
    fun followWrite(item: MediaItem, before: Fingerprint): Boolean {
        val note = backups.kept(item.id)?.takeIf { it.target == before } ?: return false
        val now = runCatching { port.fingerprint(item) }.getOrNull() ?: return false
        if (now == before) return false
        return backups.retarget(item.id, note, now)
    }

    /** Whether [id]'s last replace can still be undone. */
    fun canUndo(id: Long): Boolean = backups.peekKept(id) != null

    /**
     * What a replace of [item] made now would do about its backup, for the words the screen says before it asks (Remove location). An
     * unfinished write is put right first, as the replace itself would, so what is promised is what happens. Reads the photo, so not on the
     * main thread.
     */
    suspend fun backupFor(item: MediaItem): BackupPlan {
        val plan = PhotoWriteLocks.tryWithLock(item.id) {
            // Without the right to read the location the photo reads back redacted: it would look changed whatever it is.
            if (!port.canReadLocation) return@tryWithLock BackupPlan.UNKNOWN
            if (!settleUnfinished(item.id)) return@tryWithLock BackupPlan.UNKNOWN
            val note = backups.peekKept(item.id) ?: return@tryWithLock BackupPlan.NEW
            if (runCatching { port.fingerprint(item) }.getOrNull() == note.target) BackupPlan.CHAINED else BackupPlan.NONE
        }
        return plan ?: BackupPlan.UNKNOWN
    }

    /**
     * What [undo] of [item] would do now, for the words the screen says before it asks (the editor's Restore original). It follows
     * [undo]'s own branches and answers [UndoPlan.UNKNOWN] wherever Undo would stop or only clear the backup. Reads the photo and the
     * kept file, so not on the main thread.
     */
    suspend fun undoPlan(item: MediaItem): UndoPlan = try {
        undoPlanLocked(item)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A label is never worth an exception into the screen that asked.
        UndoPlan.UNKNOWN
    }

    private suspend fun undoPlanLocked(item: MediaItem): UndoPlan = PhotoWriteLocks.tryWithLock(item.id) {
        if (!port.canReadLocation) return@tryWithLock UndoPlan.UNKNOWN
        if (!settleUnfinished(item.id)) return@tryWithLock UndoPlan.UNKNOWN
        val note = backups.peekKept(item.id) ?: return@tryWithLock UndoPlan.UNKNOWN
        val kept = backups.keptFile(item.id)
        if (Fingerprint.of(kept) != note.original) return@tryWithLock UndoPlan.UNKNOWN
        val now = runCatching { port.fingerprint(item) }.getOrNull() ?: return@tryWithLock UndoPlan.UNKNOWN
        when {
            now == note.original -> UndoPlan.UNKNOWN
            now == note.target -> UndoPlan.PUTS_BACK
            // Only a file read whole and found clean has no location to keep: one this app cannot read the location of (an unknown
            // format, a note it cannot parse, a read that failed) keeps whatever it holds in the copy.
            runCatching { FileSource(kept).use { LocationStrip.plan(it) } }.getOrNull() == StripPlan.Clean -> UndoPlan.SAVES_COPY
            else -> UndoPlan.SAVES_COPY_WITH_LOCATION
        }
    } ?: UndoPlan.UNKNOWN

    /**
     * Kept backups an hour old go (the original of a photo, with its location, is not kept past what the dialog promised). A write that was
     * not finished is put right first, and a photo another write holds is skipped: the next sweep takes it, and this one never waits.
     */
    suspend fun sweepExpired() {
        for (id in backups.ids()) PhotoWriteLocks.tryWithLock(id) { if (settleUnfinished(id)) backups.expire(id) }
    }

    /** The photo's lock is held. A write note still here is a write that was not finished: it is put right. False when it could not be. */
    private fun settleUnfinished(id: Long): Boolean {
        if (backups.note(id)?.state != BackupState.WRITING) return true
        // A write that cannot be put right (a file that cannot be read, a copy that cannot be made) is "not settled", never an exception into
        // the screen that asked.
        try {
            backups.sweepOne(id)?.let { recoverNote(it, backups.currentMs()) }
        } catch (e: Exception) {
            Log.w(TAG, "settleUnfinished: could not settle photo $id, ${e.javaClass.simpleName}")
            return false
        }
        return backups.note(id)?.state != BackupState.WRITING
    }

    /**
     * At start: old backups go, and each write the app died in the middle of is put right. The original already holding
     * the new bytes keeps them (with its backup for Undo); one still holding its old bytes is left alone; anything else
     * gets its old bytes back, written straight through when the app may, else saved as a new item (and then a half-written photo stays
     * in the library: the earlier backup is made to follow it, so Undo still puts the camera original over it and the next write chains
     * onto it). Never asks. A kept backup from an earlier replace of the same photo (the camera original, noted in the write note) is
     * never lost to any of these: it stays, as [OriginalBackups.keepOlder] or [OriginalBackups.drop] would have left it, naming
     * the bytes the photo holds.
     */
    suspend fun recover(nowMs: Long = System.currentTimeMillis()): Int {
        var fixed = 0
        for (id in backups.ids()) {
            // One photo that cannot be put right does not stop the others (they would wait for the next start, and a copy already made
            // of it would be made again).
            try {
                PhotoWriteLocks.withLock(id) {
                    val note = backups.sweepOne(id)
                    if (note != null && recoverNote(note, nowMs)) fixed++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "recover: could not put photo $id right, ${e.javaClass.simpleName}")
            }
        }
        backups.sweepStrays()
        return fixed
    }

    /** Puts one interrupted write right (the photo's lock is held). True when the photo had to be written back. */
    private fun recoverNote(note: BackupNote, nowMs: Long): Boolean {
        val item = note.item
        // Without the right to read the location a photo reads back with it blanked: what it holds cannot be told from another app's save, so
        // nothing is judged or rewritten from it (the same wait as for a photo that cannot be read).
        val readable = port.canReadLocation
        val now = if (readable) runCatching { port.fingerprint(item) }.getOrNull() else null
        val pending = backups.pendingFile(note.id)
        // An earlier replace's backup (the camera original) outlives this write whichever way it ended: it is put back as it was.
        val older = backups.olderOf(note)
        // It chains with a landed write only when the photo held, before it, what that backup was made for.
        val chain = older?.takeIf { it.target == note.original }
        fun settle() = if (older != null) backups.drop(note.id, older) else backups.forget(note.id)
        // A file in the folder is trusted as the new bytes only while it is exactly what the note says they are.
        fun holdsTarget(file: File) = file.isFile && runCatching { Fingerprint.of(file) }.getOrNull() == note.target
        // An Undo writes the kept file itself (it keeps no second copy), and that file stays until the Undo is settled ([OriginalBackups.expire]).
        val undoing = note.older?.original == note.target && holdsTarget(backups.keptFile(note.id))
        // A keep the app died in, after the pending copy became the kept file and before the note said so: that file is the original this write
        // backed up, whatever the photo holds now (another app may have changed it since: Undo then saves it as a copy).
        // When the note cannot be written (the disk is full) it stays a write note and nothing is deleted: this file may be the only original.
        if (now != null && now != note.original && note.keep && !pending.isFile && backups.finishKeep(note.id) != OriginalBackups.Finish.NOTHING) return false
        when {
            now == note.target -> when {
                // An Undo that landed (the bytes are the kept file's own): nothing is left to undo.
                older != null && older.original == note.target -> backups.forget(note.id)
                // A date written into the file makes no backup: the earlier one follows it (or nothing is left).
                !note.keep -> backups.drop(note.id, chain?.copy(target = note.target) ?: older)
                chain != null -> backups.keepOlder(note.id, chain, note.target, atMs = note.atMs)
                // No copy of the old bytes left to keep: the photo holds what this write made, and the earlier backup (if any) follows it.
                !pending.isFile -> settleBroken(note.id, older, now)
                // A write note an older build left over a backup that did not match the photo: that backup is never replaced by this copy, and
                // stays as it is (as in a write made now), so Undo of it saves a copy instead of writing over what is there.
                older != null -> backups.drop(note.id, older)
                else -> keepFromRecovery(note)
            }
            now == note.original -> settle()
            // Unreadable now (a card that is out, the provider restarting): the backup waits for a later start.
            // A photo that cannot be read back because the location access is off is not a photo that is gone: it is waited for however long.
            // After 30 days the original is not kept for a photo that may never come back, but it is saved as a copy first (it may be the
            // only complete one: the card can return with the photo half written). For an Undo that is the kept file, what was asked for.
            now == null -> if (readable && nowMs - note.atMs > ABANDON_MS && (if (undoing) saveKept(item) else (!pending.isFile || savePending(item, earlier = note.older != null)))) settle()
            // An Undo the app died in the middle of, its photo changed: it is finished forward, as the owner asked, at any hour.
            undoing -> return finishUndo(item, note, now)
            // The photo is what our write left and there is no good copy to put back: the earlier backup follows it, so Undo can still
            // put the camera original over it and a later write chains instead of replacing that backup.
            !pending.isFile || Fingerprint.of(pending) != note.original -> settleBroken(note.id, older, now)
            else -> {
                // What the photo holds is judged against the pending copy (the original, or the first edit of a chained write) and the copy of
                // the new bytes the write was putting over it, kept beside the pending one.
                val edit = backups.editFile(note.id).takeIf(::holdsTarget)
                // A write note an older build left has no copy of the new bytes at all (one that is there but does not match proves nothing,
                // and is no older build's): a start of them cannot be proved ours, and is not taken for another app's save either.
                val legacy = edit == null && !backups.editFile(note.id).exists()
                val judgment = judge(item, note, listOfNotNull(pending, edit), now).let {
                    if (it == Judgment.FOREIGN && legacy && now.size <= note.target.size) Judgment.UNPROVEN else it
                }
                when (judgment) {
                    Judgment.UNKNOWN -> return false
                    Judgment.FOREIGN -> {
                        // The pending copy is the only complete copy of what was there before our write, and the photo is another app's
                        // now. It is saved as a copy next to the photo before it goes, at any hour (a hidden kept file would be deleted
                        // without a word, and the failed write promised a put-back or a copy); when that cannot be done the note waits.
                        if (!savePending(item, earlier = note.older != null)) return false
                        settle()
                        return false
                    }
                    // Our own write cut short: nothing in it is worth a copy, the original goes back over it.
                    Judgment.OURS -> Unit
                    // Probably ours, not proved: what the photo holds is saved as a copy before the original goes over it, so nothing that
                    // was there is lost either way. When that cannot be done the note waits. Without media management it cannot be written
                    // back (a recovery never asks): it stays as it is, a copy of it would only duplicate it, and only the original is saved.
                    Judgment.UNPROVEN -> if (!port.canManage) {
                        if (savePending(item, earlier = note.older != null)) settleBroken(note.id, older, now)
                        return false
                    } else if (!saveHeld(item, now)) {
                        return false
                    }
                }
                // A settle that saved the pending copy (it could not write the photo back) and then could not write its note (a full disk) is
                // finished here like any other: the photo is written back when it can be now, so that copy becomes a duplicate of it (a known
                // duplicate copy is better than a broken photo in place), and it is never saved a second time ([savePending]).
                val back = runCatching { port.overwrite(item, pending) }.isSuccess && port.fingerprint(item) == note.original
                if (back) {
                    settle()
                } else if (savePending(item, earlier = note.older != null)) {
                    // Without write access the half-written photo stays; the first edit is saved as a copy, and the earlier backup follows the photo.
                    settleBroken(note.id, older, runCatching { port.fingerprint(item) }.getOrNull())
                }
                port.changed(item)
                return true
            }
        }
        return false
    }

    /**
     * Finishes an Undo the app died in the middle of ([note]'s kept file is what it was writing, and still holds exactly that). When the photo
     * is what our write left ([judge]: a start of the kept file, or of the edit when putting it back was cut short), the kept file goes over it,
     * as the owner asked, at any hour. When that cannot be done (no media management and no grant: a recovery never asks), or the photo is
     * another app's save, the kept file is saved next to it as "_original" first. Only then do the note and the kept file go; when that copy
     * cannot be saved the note waits. True when the photo was written.
     */
    private fun finishUndo(item: MediaItem, note: BackupNote, now: Fingerprint): Boolean {
        val kept = backups.keptFile(note.id)
        val edit = backups.pendingFile(note.id).takeIf { it.isFile && runCatching { Fingerprint.of(it) }.getOrNull() == note.original }
        val judgment = judge(item, note, listOfNotNull(edit, kept), now)
        if (judgment == Judgment.UNKNOWN) return false
        if (judgment != Judgment.OURS) {
            if (saveKept(item)) backups.forget(note.id)
            return false
        }
        val done = runCatching { port.overwrite(item, kept) }.isSuccess && runCatching { port.fingerprint(item) }.getOrNull() == note.target
        if (done || saveKept(item)) backups.forget(note.id)
        port.changed(item)
        return true
    }

    /** [item]'s kept file as a new item "_original" next to it (verified by the port); false when that failed or threw. */
    private fun saveKept(item: MediaItem): Boolean =
        runCatching { port.saveAsCopy(item, backups.keptFile(item.id), CopyNames.original(item.name)) }.getOrDefault(false)

    /**
     * The pending copy of [item]'s unfinished write as a new item next to it (verified by the port), false when that failed or threw. Once per
     * write note: a copy saved by an earlier settle of it ([OriginalBackups.pendingSaved]) is not saved again, so a settle whose note keeps
     * failing to be written never piles up copies. [earlier]: the file is not the camera original but what the photo held just before an
     * unfinished change of it (an earlier edit, or another app's version), and the name says so.
     */
    private fun savePending(item: MediaItem, earlier: Boolean): Boolean {
        if (backups.pendingSaved(item.id)) return true
        val name = if (earlier) CopyNames.earlier(item.name) else CopyNames.original(item.name)
        if (!runCatching { port.saveAsCopy(item, backups.pendingFile(item.id), name) }.getOrDefault(false)) return false
        if (!backups.markPendingSaved(item.id)) Log.w(TAG, "savePending: photo ${item.id} saved, its mark could not be made")
        return true
    }

    /**
     * What [item]'s photo holds now ([now]) as a new item "_unfinished" next to it, for a write note an older build left ([Judgment.UNPROVEN]):
     * the port saves a file, so the photo is copied into the app first, checked, and deleted again at once. Once per photo state: a settle that
     * saved it and then could not finish ([OriginalBackups.heldSaved]) does not save it again. False when any step failed.
     */
    private fun saveHeld(item: MediaItem, now: Fingerprint): Boolean {
        if (backups.heldSaved(item.id, now)) return true
        val probe = backups.probeFile(item.id)
        try {
            val saved = runCatching {
                port.copyOriginal(item, probe) && Fingerprint.of(probe) == now && port.saveAsCopy(item, probe, CopyNames.unfinished(item.name))
            }.getOrDefault(false)
            if (!saved) return false
        } finally {
            probe.delete()
        }
        if (!backups.markHeldSaved(item.id, now)) Log.w(TAG, "saveHeld: photo ${item.id} saved, its mark could not be made")
        return true
    }

    /** What the photo holds after an unfinished write ([judge]). */
    private enum class Judgment {
        /** A start of the pending copy or of the new bytes, with zeros where a power cut lost pages ([StartMatch]): our own write, cut short. The original is written back. */
        OURS,

        /**
         * A write note an older build left (it kept no copy of the new bytes): no start of the pending copy, and no longer than the new bytes.
         * Probably a start of them, cut short, but it could be a smaller save of another app: saved as a copy, then the original is written back.
         */
        UNPROVEN,

        /** Anything else: another app's save. Not written over; the pending copy is saved as a copy. */
        FOREIGN,

        /** The photo could not be read whole to compare: nothing is written or deleted. */
        UNKNOWN,
    }

    /**
     * Our own writes truncate and then write from the start, so what a cut-short one leaves is a start of what it was writing: of the new
     * bytes ([candidates] holds the copy kept of them) or, when putting the original back was cut short, of the pending copy. A power cut can
     * leave the size ahead of the data: zeros where pages were lost, never longer than the file being written ([StartMatch]). Anything else
     * is another app's save.
     * A write note an older build left has no copy of the new bytes: only a start of the pending copy is ours then. The photo is read once,
     * as a stream through the port: nothing of it is copied out, so a full disk does not stop the comparison and no copy of the photo with
     * its location is written at each start. A read that fails, or bytes that are not the ones [now] names (the photo changed meanwhile, or
     * the read came out short), judge nothing.
     */
    private fun judge(item: MediaItem, note: BackupNote, candidates: List<File>, now: Fingerprint): Judgment {
        if (now.size > maxOf(note.original.size, note.target.size)) return Judgment.FOREIGN
        val read = runCatching {
            port.read(item)?.use { photo -> StartMatch(candidates).use { m -> Fingerprint.of(photo, m::feed) to m.matches } }
        }.getOrNull() ?: return Judgment.UNKNOWN
        if (read.first != now) return Judgment.UNKNOWN
        return if (read.second) Judgment.OURS else Judgment.FOREIGN
    }

    /** The write's pending copy becomes the kept original with the hour its write began in, and goes at once when that hour is over. */
    private fun keepFromRecovery(note: BackupNote) {
        if (backups.hourOver(note.atMs)) backups.forget(note.id) else backups.keep(note.id, atMs = note.atMs)
    }

    /** The photo holds [now], not what the earlier backup [older] was made for: that backup follows it ([OriginalBackups.drop]); with none, all of [id] goes. */
    private fun settleBroken(id: Long, older: BackupNote?, now: Fingerprint?) {
        if (older != null) backups.drop(id, older.copy(target = now ?: older.target)) else backups.forget(id)
    }

    private suspend fun swap(item: MediaItem, newFile: File, target: Fingerprint, keep: Boolean, ask: Boolean, basedOn: Fingerprint? = null): ReplaceOutcome =
        PhotoWriteLocks.withLock(item.id) { swapLocked(item, newFile, target, keep, ask, basedOn) }

    private suspend fun swapLocked(item: MediaItem, newFile: File, target: Fingerprint, keep: Boolean, ask: Boolean, basedOn: Fingerprint?): ReplaceOutcome {
        // A write note still here is a write this process (or the last) did not finish, and it carries the only record of the earlier backup:
        // settle it first. If it cannot be settled the state is uncertain and nothing is written (safe over clever).
        if (!settleUnfinished(item.id)) return ReplaceOutcome.Failed(ReplaceProblem.UNSETTLED)
        val before = runCatching { port.fingerprint(item) }.getOrNull() ?: return ReplaceOutcome.Failed(ReplaceProblem.GONE)
        // The settle above may have put the original back over a half-written photo the new file was cut from.
        if (basedOn != null && before != basedOn) return ReplaceOutcome.Failed(ReplaceProblem.STALE)
        if (before == target) return ReplaceOutcome.Replaced(item, undoable = false)
        // An Undo writes the kept file itself: those bytes are in the folder already, so no second copy of them is made or made room for.
        val fromKept = newFile == backups.keptFile(item.id)
        // Room for the backup and for the copy of the new bytes kept beside it ([OriginalBackups.editFile]), and some to spare.
        if (port.freeBytes() < before.size + (if (fromKept) 0L else target.size) + SPARE_BYTES) return ReplaceOutcome.Failed(ReplaceProblem.NO_SPACE)
        val previous = backups.kept(item.id)
        // An Undo writes the kept file, which must still be exactly what it was asked for: its hour can end between the Undo's own read of the
        // note and this one, and the file then goes. Nothing is written from a file that is not those bytes.
        if (fromKept && runCatching { Fingerprint.of(newFile) }.getOrNull() != target) return ReplaceOutcome.Failed(ReplaceProblem.GONE)
        // The kept file is the camera original when the photo still holds what that replace wrote. If anything else changed it since
        // (another app), the kept file is not the photo's history any more and a landed write takes its place.
        val chain = previous?.takeIf { it.target == before }
        // A new backup would take the place of one that is still valid (the photo changed since, so this write cannot chain onto it): this
        // write makes none. The earlier backup stays as it is, and the result says there is no Undo for this step.
        val keepNew = keep && (previous == null || chain != null)
        val pending = backups.prepare(item.id) ?: return ReplaceOutcome.Failed(ReplaceProblem.BACKUP)
        val copied = runCatching { port.copyOriginal(item, pending) }.getOrDefault(false)
        if (copied) runCatching { OriginalBackups.sync(pending) }
        // The new bytes are kept beside it until the write is settled: what a write cut short by a kill or a power cut leaves is a start of
        // them, and a recovery tells that from another app's save by comparing with this copy.
        if (!copied || !pending.isFile || Fingerprint.of(pending) != before || (!fromKept && !backups.keepEdit(item.id, newFile, target))) {
            backups.drop(item.id, previous)
            return ReplaceOutcome.Failed(ReplaceProblem.BACKUP)
        }
        // The earlier backup goes in the note whatever the photo holds, so a kill and a decline leave it the same way.
        val note = BackupNote(item.id, item.isVideo, item.mime, item.name, item.relativePath, before, target, BackupState.WRITING, 0, older = previous, keep = keepNew)
        if (!backups.begin(note)) {
            backups.drop(item.id, previous)
            return ReplaceOutcome.Failed(ReplaceProblem.BACKUP)
        }
        try {
            return overwriteChecked(item, newFile, target, keepNew, ask, before, pending, previous, chain)
        } catch (e: CancellationException) {
            // The screen that asked went away (the system dialog was up). When the cancel landed in the first dialog nothing was written. When
            // it landed in the one that asks to put the backup back, the photo is half-written: it is written back without asking when the app
            // may. Whatever is not put right here stays as a write note, which the next write of the photo and the next start settle.
            withContext(NonCancellable) {
                var now = runCatching { port.fingerprint(item) }.getOrNull()
                if (now != null && now != before && pending.isFile) {
                    runCatching { port.overwrite(item, pending) }
                    now = runCatching { port.fingerprint(item) }.getOrNull()
                    port.changed(item)
                }
                if (now == before) backups.drop(item.id, previous)
            }
            throw e
        }
    }

    private suspend fun overwriteChecked(
        item: MediaItem, newFile: File, target: Fingerprint, keep: Boolean, ask: Boolean,
        before: Fingerprint, pending: File, previous: BackupNote?, chain: BackupNote?,
    ): ReplaceOutcome {
        when (val access = write(item, newFile, ask)) {
            Access.DECLINED, Access.NEEDS_ACCESS, Access.COULD_NOT_ASK -> {
                // A refused write throws before it starts: the original is untouched (checked, never assumed).
                if (runCatching { port.fingerprint(item) }.getOrNull() == before) {
                    backups.drop(item.id, previous)
                    return when (access) {
                        Access.DECLINED -> ReplaceOutcome.Declined
                        Access.NEEDS_ACCESS -> ReplaceOutcome.NeedsAccess
                        else -> ReplaceOutcome.Failed(ReplaceProblem.COULD_NOT_ASK)
                    }
                }
                return putBack(item, pending, before, previous)
            }
            Access.WROTE, Access.FAILED -> {
                val after = runCatching { port.fingerprint(item) }.getOrNull()
                // Exactly the new bytes and it opens: done, even when closing the file threw after the last byte.
                if (after == target && port.originalDecodes(item)) {
                    val kept = when {
                        !keep -> {
                            // A date written into a photo that has an earlier backup: that backup follows the new bytes (Undo of it also
                            // drops the date, as it always did), so a later replace still chains onto it.
                            backups.drop(item.id, chain?.copy(target = target) ?: previous)
                            false
                        }
                        // A second replace inside the hour: the kept file is the camera original, the pending copy only the first edit.
                        // When the note cannot be saved the write still counts and both files, with the write note, wait: the next write of
                        // this photo settles it first and the next start does too.
                        chain != null -> backups.keepOlder(item.id, chain, target)
                        else -> backups.keep(item.id)
                    }
                    port.changed(item)
                    return ReplaceOutcome.Replaced(item, undoable = kept)
                }
                if (after == before) {
                    backups.drop(item.id, previous)
                    return ReplaceOutcome.Failed(ReplaceProblem.RESTORED)
                }
                return putBack(item, pending, before, previous)
            }
        }
    }

    /** The original changed but not as planned: write the backup over it and check that, twice at most. */
    private suspend fun putBack(item: MediaItem, pending: File, before: Fingerprint, previous: BackupNote?): ReplaceOutcome {
        repeat(RESTORE_TRIES) {
            write(item, pending, ask = true)
            if (runCatching { port.fingerprint(item) }.getOrNull() == before) {
                backups.drop(item.id, previous)
                port.changed(item)
                return ReplaceOutcome.Failed(ReplaceProblem.RESTORED)
            }
        }
        val saved = savePending(item, earlier = previous != null)
        // The photo is not what the earlier backup was made for any more (it holds what the failed write left): the backup follows it.
        if (saved) settleBroken(item.id, previous, runCatching { port.fingerprint(item) }.getOrNull())
        port.changed(item)
        return ReplaceOutcome.Failed(if (saved) ReplaceProblem.SAVED_AS_COPY else ReplaceProblem.KEPT_IN_APP)
    }

    private enum class Access { WROTE, FAILED, DECLINED, NEEDS_ACCESS, COULD_NOT_ASK }

    /** Straight through when allowed; a SecurityException (thrown before any byte is written) asks once, then tries again. */
    private suspend fun write(item: MediaItem, from: File, ask: Boolean): Access {
        try {
            port.overwrite(item, from)
            return Access.WROTE
        } catch (_: SecurityException) {
            if (!ask) return Access.NEEDS_ACCESS
        } catch (_: Exception) {
            return Access.FAILED
        }
        return when (port.ask(listOf(item))) {
            null -> Access.COULD_NOT_ASK
            false -> Access.DECLINED
            true -> try {
                port.overwrite(item, from)
                Access.WROTE
            } catch (_: Exception) {
                Access.FAILED
            }
        }
    }

    companion object {
        /** Room left over after the backup: a full disk would fail the write half way. */
        const val SPARE_BYTES = 16L * 1024 * 1024
        const val RESTORE_TRIES = 2
        private const val TAG = "ReplaceEngine"

        /** An interrupted write whose original stays unreadable this long is given up (a card never put back). */
        const val ABANDON_MS = 30L * 24 * 60 * 60 * 1000
    }
}

/**
 * Whether a photo, fed through [feed] in one pass from its first byte, is what a write of one of [files] cut short leaves
 * ([ReplaceEngine.recover]): never longer than that file, and page by page ([PAGE], the unit a power cut loses: the size can be ahead of the
 * data) a start of that page of the file, then nothing but zeros. So the file's own bytes, a start of them, a page of zeros where one was
 * lost, and a tail of zeros are all a match; any other byte is not.
 */
internal class StartMatch(files: List<File>) : Closeable {
    private val streams = ArrayList<InputStream>(files.size)

    init {
        try {
            for (f in files) streams += f.inputStream()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private val lengths = files.map { it.length() }

    /** Per file: [SAME] while every byte of this page so far is its own, [ZEROS] once only zeros may follow in this page, [NO]. */
    private val state = IntArray(files.size)
    private var size = 0L
    private var theirs = ByteArray(0)

    fun feed(buf: ByteArray, n: Int) {
        if (theirs.size < n) theirs = ByteArray(n)
        for (k in streams.indices) {
            if (state[k] == NO) continue
            // Read in step with the photo whatever this page holds: a later page can be the file's own again.
            val got = readUpTo(streams[k], theirs, n)
            var s = state[k]
            var at = size
            for (i in 0 until n) {
                if (s == ZEROS && at % PAGE == 0L) s = SAME
                at++
                if (s == SAME && i < got && buf[i] == theirs[i]) continue
                if (buf[i] != 0.toByte()) {
                    s = NO
                    break
                }
                s = ZEROS
            }
            state[k] = s
        }
        size += n
    }

    val matches: Boolean get() = streams.indices.any { state[it] != NO && size <= lengths[it] }

    override fun close() {
        for (s in streams) runCatching { s.close() }
    }

    private companion object {
        const val SAME = 0
        const val ZEROS = 1
        const val NO = 2

        /** The page a power cut keeps or loses whole (4 KiB, Android's; a larger page is whole 4 KiB pages too). */
        const val PAGE = 4096L

        /** Reads [limit] bytes into [buf], fewer only at the end of the stream. */
        fun readUpTo(stream: InputStream, buf: ByteArray, limit: Int): Int {
            var got = 0
            while (got < limit) {
                val r = stream.read(buf, got, limit - got)
                if (r < 0) break
                got += r
            }
            return got
        }
    }
}

/** Whether a copy read back from the library is the file it was made from: the one test that lets a backup be deleted after being saved as a copy. */
object CopyCheck {
    fun holds(file: File, readBack: Fingerprint?): Boolean = readBack != null && file.isFile && readBack == Fingerprint.of(file)
}

/**
 * [OriginalPort.saveAsCopy] as one decision, shared by the phone and the tests: [insert] writes [file] as a new item (written through to
 * storage) and gives its handle, [readBack] reads that item's bytes back from the library, [remove] deletes it. True only when the read-back is
 * [file] itself; anything else (nothing inserted, a read that fails, bytes that differ) removes what was inserted and answers false.
 */
internal object VerifiedCopy {
    fun <H : Any> save(file: File, insert: () -> H?, readBack: (H) -> Fingerprint?, remove: (H) -> Unit): Boolean {
        val handle = insert() ?: return false
        val back = runCatching { readBack(handle) }.getOrNull()
        if (CopyCheck.holds(file, back)) return true
        runCatching { remove(handle) }
        return false
    }
}

/** What Undo of a photo does now ([ReplaceEngine.undoPlan]). */
enum class UndoPlan {
    /** The photo still holds what the replace wrote: the original is written over it. */
    PUTS_BACK,

    /** The photo changed since: the original is saved as a new item instead, and the copy keeps its location (it holds one, or this app cannot tell that it holds none). */
    SAVES_COPY_WITH_LOCATION,

    /** The same, and the original was read and holds no location this app looks for (maker notes, trailers and extra images are not looked into). */
    SAVES_COPY,

    /** Anything else (nothing kept, no location access, the photo cannot be read, another write is busy, the photo already is the original). */
    UNKNOWN,
}

/** What a replace made now does about the photo's backup ([ReplaceEngine.backupFor]). */
enum class BackupPlan {
    /** No backup is kept: the replace makes its own, and Undo puts the photo back. */
    NEW,

    /** The photo still holds what the kept backup was made for: the replace goes on from it, and Undo takes back the earlier edit too. */
    CHAINED,

    /** A backup is kept, but the photo changed since (another app, a turn): it is left untouched, and this replace has no Undo of its own. */
    NONE,

    /** An unfinished write holds the photo, or another write does: nothing is promised. */
    UNKNOWN,
}

/** Names for new items made from an original. */
object CopyNames {
    /** "IMG_1.jpg" -> "IMG_1_original.jpg": the original's bytes, saved when it could not be put back. */
    fun original(name: String): String = suffixed(name, "_original")

    /** "IMG_1.jpg" -> "IMG_1_earlier.jpg": the photo as it was just before an unfinished change (an earlier edit, or another app's version), not the camera original. */
    fun earlier(name: String): String = suffixed(name, "_earlier")

    /** "IMG_1.jpg" -> "IMG_1_unfinished.jpg": what a photo held when a change an older build left unfinished was put right, and it could not be told whose bytes they were. */
    fun unfinished(name: String): String = suffixed(name, "_unfinished")

    /** "IMG_1.jpg" -> "IMG_1_copy.jpg" (MediaStore numbers it when the name is taken). */
    fun copy(name: String): String = suffixed(name, "_copy")

    private fun suffixed(name: String, suffix: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) + suffix + name.substring(dot) else (name.ifEmpty { "photo" }) + suffix
    }
}
