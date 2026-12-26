package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import java.io.File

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

    /** The last resort when an original cannot be put back: [file] saved as a new item named [name] next to [item]. */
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

    /** The write failed and the original could not be put back: its bytes were saved as a new item. */
    SAVED_AS_COPY,

    /** The write failed, the original could not be put back nor saved as a copy: the backup stays in the app. */
    KEPT_IN_APP,
}

sealed interface ReplaceOutcome {
    /** The original now holds the new bytes. [undoable]: its old bytes are kept for Undo ([OriginalBackups.KEEP_MS]). */
    data class Replaced(val item: MediaItem, val undoable: Boolean) : ReplaceOutcome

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
 *    the app ([OriginalBackups]), synced and checked against the original's size and SHA-256.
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
     * instead of opening the system dialog (a batch asks once for all its items first).
     */
    suspend fun replace(item: MediaItem, newFile: File, keep: Boolean = true, ask: Boolean = true): ReplaceOutcome {
        // Without ACCESS_MEDIA_LOCATION the bytes read are a copy with the location blanked: writing them back would lose it.
        if (!port.canReadLocation) return ReplaceOutcome.Failed(ReplaceProblem.LOCATION_HIDDEN)
        if (!newFile.isFile || newFile.length() <= 0L || !port.decodes(newFile, item.mime)) return ReplaceOutcome.Failed(ReplaceProblem.BAD_OUTPUT)
        val target = Fingerprint.of(newFile)
        return swap(item, newFile, target, keep, ask)
    }

    /**
     * Puts back the bytes kept by the last replace of [item] (only while they are kept), with the same protocol, then
     * deletes the backup. [ReplaceProblem.GONE] when there is nothing to put back.
     */
    suspend fun undo(item: MediaItem): ReplaceOutcome {
        val note = backups.kept(item.id) ?: return ReplaceOutcome.Failed(ReplaceProblem.GONE)
        val kept = backups.keptFile(item.id)
        // The kept copy must still be exactly what was saved: a damaged backup is never written over a photo.
        if (Fingerprint.of(kept) != note.original) {
            backups.forget(item.id)
            return ReplaceOutcome.Failed(ReplaceProblem.GONE)
        }
        // The current (edited) bytes become the pending backup; a failed Undo leaves the kept copy for another try.
        val outcome = swap(item, kept, note.original, keep = false, ask = true)
        if (outcome is ReplaceOutcome.Replaced) backups.forget(item.id)
        return outcome
    }

    /** Whether [id]'s last replace can still be undone. */
    fun canUndo(id: Long): Boolean = backups.kept(id) != null

    /**
     * At start: old backups go, and each write the app died in the middle of is put right. The original already holding
     * the new bytes keeps them (with its backup for Undo); one still holding its old bytes is left alone; anything else
     * gets its old bytes back, written straight through when the app may, else saved as a new item. Never asks.
     */
    suspend fun recover(nowMs: Long = System.currentTimeMillis()): Int {
        var fixed = 0
        for (note in backups.sweep()) {
            val item = note.item
            val now = runCatching { port.fingerprint(item) }.getOrNull()
            val pending = backups.pendingFile(note.id)
            when {
                now == note.target -> backups.keep(note.id)
                now == note.original -> backups.forget(note.id)
                // Unreadable now (a card that is out, the provider restarting): the backup waits for a later start.
                now == null -> if (nowMs - note.atMs > ABANDON_MS) backups.forget(note.id)
                Fingerprint.of(pending) != note.original -> backups.forget(note.id)
                else -> {
                    val back = runCatching { port.overwrite(item, pending) }.isSuccess && port.fingerprint(item) == note.original
                    if (back || port.saveAsCopy(item, pending, CopyNames.original(item.name))) backups.forget(note.id)
                    port.changed(item)
                    fixed++
                }
            }
        }
        return fixed
    }

    private suspend fun swap(item: MediaItem, newFile: File, target: Fingerprint, keep: Boolean, ask: Boolean): ReplaceOutcome {
        val before = runCatching { port.fingerprint(item) }.getOrNull() ?: return ReplaceOutcome.Failed(ReplaceProblem.GONE)
        if (before == target) return ReplaceOutcome.Replaced(item, undoable = false)
        if (port.freeBytes() < before.size + SPARE_BYTES) return ReplaceOutcome.Failed(ReplaceProblem.NO_SPACE)
        val previous = backups.kept(item.id)
        val pending = backups.prepare(item.id) ?: return ReplaceOutcome.Failed(ReplaceProblem.BACKUP)
        val copied = runCatching { port.copyOriginal(item, pending) }.getOrDefault(false)
        if (copied) runCatching { OriginalBackups.sync(pending) }
        if (!copied || !pending.isFile || Fingerprint.of(pending) != before) {
            backups.drop(item.id, previous)
            return ReplaceOutcome.Failed(ReplaceProblem.BACKUP)
        }
        val note = BackupNote(item.id, item.isVideo, item.mime, item.name, item.relativePath, before, target, BackupState.WRITING, 0)
        if (!backups.begin(note)) {
            backups.drop(item.id, previous)
            return ReplaceOutcome.Failed(ReplaceProblem.BACKUP)
        }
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
                    when {
                        !keep -> backups.drop(item.id, previous)
                        // A second replace inside the hour: the kept file is the camera original, the pending copy only the first edit.
                        previous != null && backups.keepOlder(item.id, previous, target) -> Unit
                        else -> backups.keep(item.id)
                    }
                    port.changed(item)
                    return ReplaceOutcome.Replaced(item, undoable = keep)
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
        val saved = runCatching { port.saveAsCopy(item, pending, CopyNames.original(item.name)) }.getOrDefault(false)
        if (saved) backups.drop(item.id, previous)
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

        /** An interrupted write whose original stays unreadable this long is given up (a card never put back). */
        const val ABANDON_MS = 30L * 24 * 60 * 60 * 1000
    }
}

/** Names for new items made from an original. */
object CopyNames {
    /** "IMG_1.jpg" -> "IMG_1_original.jpg": the original's bytes, saved when it could not be put back. */
    fun original(name: String): String = suffixed(name, "_original")

    /** "IMG_1.jpg" -> "IMG_1_copy.jpg" (MediaStore numbers it when the name is taken). */
    fun copy(name: String): String = suffixed(name, "_copy")

    private fun suffixed(name: String, suffix: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) + suffix + name.substring(dot) else (name.ifEmpty { "photo" }) + suffix
    }
}
