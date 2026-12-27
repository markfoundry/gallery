package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import org.json.JSONObject

/** The size and SHA-256 of some bytes: how a replace tells the original, its backup and the new file apart. */
data class Fingerprint(val size: Long, val sha256: String) {
    companion object {
        fun of(file: File): Fingerprint = file.inputStream().use(::of)

        /** The fingerprint of what [input] holds; [each] sees every chunk on the way (the first n bytes of the buffer), for a second look in the same pass. */
        fun of(input: InputStream, each: ((ByteArray, Int) -> Unit)? = null): Fingerprint {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(256 * 1024)
            var size = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                digest.update(buf, 0, n)
                each?.invoke(buf, n)
                size += n
            }
            return Fingerprint(size, digest.digest().joinToString("") { "%02x".format(it) })
        }
    }
}

/** [WRITING]: the original is being overwritten (a note left in this state means the app died mid-write). [KEPT]: done, kept for Undo. */
enum class BackupState { WRITING, KEPT }

/**
 * What a backup is of: the item (enough of it to find its row again after a restart), the bytes the original had
 * ([original], what the backup holds) and the bytes being written over it ([target]), and since when ([atMs]).
 */
data class BackupNote(
    val id: Long,
    val isVideo: Boolean,
    val mime: String,
    val name: String,
    val relativePath: String,
    val original: Fingerprint,
    val target: Fingerprint,
    val state: BackupState,
    val atMs: Long,
    /**
     * Set while a write ([BackupState.WRITING]) runs over a photo that still has a kept backup from an earlier replace: that backup's
     * note, whatever the photo holds now. The file `{id}.orig` is that backup, and an interrupted write must never delete it
     * ([OriginalBackups.olderOf]); whether the new write chains onto it is decided where the write ends: only when that backup's `target` is what the photo held before ([original]).
     */
    val older: BackupNote? = null,
    /** False for a write that makes no backup of its own (a date written into the file): a landed one leaves the earlier backup as it was. */
    val keep: Boolean = true,
    /** The kept file holds the photo from before an earlier replace too (a second replace chained onto it): Undo goes back past that edit as well. */
    val chained: Boolean = false,
) {
    /** The item as far as a replace needs it (its uri, name and folder). */
    val item: MediaItem
        get() = MediaItem(
            id = id, isVideo = isVideo, mime = mime, name = name, takenMs = 0, dateSource = DateSource.UNKNOWN, sizeBytes = original.size,
            width = 0, height = 0, durationMs = 0, bucket = "", relativePath = relativePath, favorite = false,
        )

    fun toJson(): String = JSONObject()
        .put("version", VERSION).put("id", id).put("video", isVideo).put("mime", mime).put("name", name).put("path", relativePath)
        .put("originalSize", original.size).put("originalSha", original.sha256)
        .put("targetSize", target.size).put("targetSha", target.sha256)
        .put("state", state.name).put("at", atMs).put("chained", chained).put("keep", keep)
        .apply { if (older != null) put("older", JSONObject(older.toJson())) }
        .toString()

    companion object {
        const val VERSION = 1

        /** Null for a damaged note: its files are then swept. */
        fun fromJson(text: String): BackupNote? = try {
            val o = JSONObject(text)
            BackupNote(
                id = o.getLong("id"), isVideo = o.optBoolean("video"), mime = o.getString("mime"), name = o.getString("name"),
                relativePath = o.optString("path"),
                original = Fingerprint(o.getLong("originalSize"), o.getString("originalSha")),
                target = Fingerprint(o.getLong("targetSize"), o.getString("targetSha")),
                state = BackupState.valueOf(o.getString("state")), atMs = o.getLong("at"),
                older = o.optJSONObject("older")?.let { fromJson(it.toString()) }, chained = o.optBoolean("chained"), keep = o.optBoolean("keep", true),
            )
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * The copies of originals that "Replace original" and "Write to the file" make before they overwrite a photo, in
 * `no_backup/originals/` (app-private, never backed up, never cleared by the system like the cache). Per item id:
 * `{id}.pending` while a write runs, with `{id}.new` beside it (the bytes being written), `{id}.orig` once it is done (what Undo puts
 * back), and `{id}.json`, the note that says which is which. A kept backup lasts [KEEP_MS]: [kept] deletes an older one when it is read,
 * [sweepExpired] (when the app comes to the foreground, and an hour after each kept backup) deletes the ones nobody read, and [sweep] (at
 * start) also hands back the notes of writes the app died in the middle of, so they can be checked and put right. A write note
 * ([BackupState.WRITING]) is never hidden by any of that: it is settled, or the next write of that photo refuses ([ReplaceEngine]).
 */
class OriginalBackups(val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    fun pendingFile(id: Long) = File(dir, "$id.pending")

    fun keptFile(id: Long) = File(dir, "$id.orig")

    /**
     * The bytes a write puts over the photo, kept beside the pending copy while its note says [BackupState.WRITING]: a write cut short leaves
     * a start of them, which is how a recovery tells it from another app's save ([ReplaceEngine.recover]). It goes with the write note.
     */
    fun editFile(id: Long) = File(dir, "$id.new")

    /**
     * A copy of the photo for a moment: what it holds under a write note an older build left, on its way to the library as a copy
     * ([ReplaceEngine]). Deleted at once, and wherever one is found (an older build wrote one for each comparison).
     */
    fun probeFile(id: Long) = File(dir, "$id.probe")

    /**
     * Says that what the photo held under [id]'s write note an older build left was saved as a copy already, and names those bytes (their
     * size and SHA-256): a settle that could not finish saves the same photo once, and a photo that changed since is saved again. It goes with
     * the write note.
     */
    private fun heldMark(id: Long) = File(dir, "$id.held")

    private fun heldText(print: Fingerprint) = "${print.size} ${print.sha256}"

    /** What the photo held ([print]) under [id]'s write note was saved as a copy already ([heldMark]). */
    fun heldSaved(id: Long, print: Fingerprint): Boolean = runCatching { heldMark(id).readText() == heldText(print) }.getOrDefault(false)

    /** Records that [print] was saved as a copy under [id]'s write note (whole or not at all: a synced temp file and a rename); false when it could not be. */
    fun markHeldSaved(id: Long, print: Fingerprint): Boolean = DurableJson.write(heldMark(id), heldText(print)).also { if (it) syncDir(dir) }

    /**
     * An empty file that says the pending copy of [id]'s write note is already in the library as a verified copy ([ReplaceEngine]): a settle
     * that saved it and then could not write its note (a full disk) is finished later without saving it again. Making it needs no room for
     * data, unlike a note. It goes with the write note.
     */
    private fun savedMark(id: Long) = File(dir, "$id.copied")

    /** The pending copy of [id]'s unfinished write was saved as a copy already ([savedMark]). */
    fun pendingSaved(id: Long): Boolean = savedMark(id).isFile

    /** Records that the pending copy of [id] was saved as a verified copy, the folder synced so a power cut keeps the mark; false when it could not be made. */
    fun markPendingSaved(id: Long): Boolean = try {
        (savedMark(id).createNewFile() || savedMark(id).isFile).also { if (it) syncDir(dir) }
    } catch (_: Exception) {
        false
    }

    private fun noteFile(id: Long) = File(dir, "$id.json")

    @Synchronized
    fun note(id: Long): BackupNote? = noteFile(id).takeIf { it.isFile }?.let { runCatching { BackupNote.fromJson(it.readText()) }.getOrNull() }

    /**
     * Where [pendingFile] is about to be filled, with nothing of an earlier write beside it ([editFile], [heldMark]); null when the folder
     * cannot be made, or when a mark that a pending copy was saved, left by a settled write, cannot be removed (it would let this write's
     * original go without a copy).
     */
    @Synchronized
    fun prepare(id: Long): File? {
        if (!dir.isDirectory && !dir.mkdirs()) return null
        if (!savedMark(id).delete() && savedMark(id).exists()) return null
        editFile(id).delete()
        heldMark(id).delete()
        return pendingFile(id).also { it.delete() }
    }

    /**
     * [file], the bytes a write is about to put over the photo ([print]), copied to [editFile] and forced to disk. False when the copy could
     * not be made or does not read back as [print]: the write then does not start.
     */
    fun keepEdit(id: Long, file: File, print: Fingerprint): Boolean = try {
        val edit = editFile(id)
        file.copyTo(edit, overwrite = true)
        sync(edit)
        Fingerprint.of(edit) == print
    } catch (_: Exception) {
        false
    }

    /** The pending copy goes, and what goes with it ([editFile], [savedMark], [heldMark]): only once the note no longer says the write is unfinished. */
    private fun endWrite(id: Long) {
        pendingFile(id).delete()
        editFile(id).delete()
        savedMark(id).delete()
        heldMark(id).delete()
    }

    /** Records that [note]'s original (already copied into [pendingFile] and checked) is about to be overwritten. */
    @Synchronized
    fun begin(note: BackupNote): Boolean = DurableJson.write(noteFile(note.id), note.copy(state = BackupState.WRITING, atMs = now()).toJson())

    /** The clock the notes are stamped with (a test's fake one, in tests). */
    fun currentMs(): Long = now()

    /** An hour that began at [atMs] is over (or began in the future: the clock moved). */
    fun hourOver(atMs: Long): Boolean = now() - atMs >= KEEP_MS || now() < atMs

    /**
     * The write is done and checked: the pending copy becomes the kept one (an older kept copy goes). [atMs] is when its hour began: now, or
     * for a recovery the hour of the write (a late recovery never gives an old original a new hour).
     */
    @Synchronized
    fun keep(id: Long, atMs: Long = now()): Boolean {
        val note = note(id) ?: return false
        // Without the pending copy nothing replaces the kept file: it is never deleted for nothing.
        if (!pendingFile(id).isFile) return false
        val kept = keptFile(id)
        kept.delete()
        if (!pendingFile(id).renameTo(kept)) return false
        if (!DurableJson.write(noteFile(id), note.copy(state = BackupState.KEPT, atMs = atMs).toJson())) return false
        endWrite(id)
        return true
    }

    /** What [finishKeep] found. */
    enum class Finish {
        /** The note now says KEPT (or the original was past its hour and went). */
        DONE,

        /** There was nothing to finish: the files are not what an interrupted keep leaves. */
        NOTHING,

        /** It is an interrupted keep, and the note could not be written (the disk is full): nothing was changed, and nothing may be deleted. */
        COULD_NOT_WRITE,
    }

    /**
     * [keep] was interrupted after the pending copy became the kept file and before the note said so (a kill, or a note that could not be
     * written): when the kept file is exactly the original the write note names, the note becomes the kept one, with the hour the original
     * was taken at (the write note's), so a late recovery never extends how long a photo's location is kept; one already past the hour goes.
     * [Finish.COULD_NOT_WRITE] when the note cannot be written: the caller leaves everything as it is (this file may be the only copy of the
     * original), never takes that for "nothing to finish".
     */
    @Synchronized
    fun finishKeep(id: Long): Finish {
        val note = note(id)?.takeIf { it.state == BackupState.WRITING && !pendingFile(id).isFile } ?: return Finish.NOTHING
        if (!keptFile(id).isFile || Fingerprint.of(keptFile(id)) != note.original) return Finish.NOTHING
        if (hourOver(note.atMs)) {
            forget(id)
            return Finish.DONE
        }
        if (!DurableJson.write(noteFile(id), note.copy(state = BackupState.KEPT).toJson())) return Finish.COULD_NOT_WRITE
        endWrite(id)
        return Finish.DONE
    }

    /**
     * When [id]'s original, kept in `{id}.orig`, is to go: the hour of a kept backup; of a keep that was interrupted (a write note with no
     * pending copy, whose kept file is what the write backed up); of the earlier original under an unfinished write ([BackupNote.older]).
     * Null when there is no such file. A write note's own pending copy is never on a timer: it may be the only complete photo. Nor is the
     * kept file an unfinished Undo was writing ([undoTarget]).
     */
    private fun expiryOf(id: Long): Long? {
        val note = note(id) ?: return null
        if (!keptFile(id).isFile) return null
        return when {
            note.state == BackupState.KEPT -> note.atMs + KEEP_MS
            !pendingFile(id).isFile && note.keep -> note.atMs + KEEP_MS
            note.older != null && pendingFile(id).isFile && !undoTarget(note) -> note.older.atMs + KEEP_MS
            else -> null
        }
    }

    /** When the first original in the folder is to go, for the timer and the job that delete it; null with none. */
    @Synchronized
    fun nextExpiryMs(): Long? = ids().mapNotNull(::expiryOf).minOrNull()

    /**
     * The write is done and checked, and an earlier replace of the same photo still has its backup ([previous]): that backup holds the
     * camera original and the pending copy only the first edit. The older file stays, its note now names the new bytes, and the hour
     * starts again, so Undo still brings back the original. The pending copy goes last, after the new note is on disk: a note that
     * cannot be written, or a death in between, leaves both files and the write note for the next start ([ReplaceEngine.recover]).
     * False when the older file is gone or the note could not be written.
     */
    @Synchronized
    fun keepOlder(id: Long, previous: BackupNote, target: Fingerprint, atMs: Long = now()): Boolean {
        if (!keptFile(id).isFile) return false
        if (!DurableJson.write(noteFile(id), previous.copy(target = target, state = BackupState.KEPT, atMs = atMs, older = null, chained = true).toJson())) return false
        endWrite(id)
        return true
    }

    /**
     * The photo was rewritten in place by this app after [previous] was made (a date written into the file, a turn): the kept note
     * follows to the new bytes, with its hour and its original as they were, so a later replace still chains onto it and keeps the
     * camera original. False when the kept file is gone or the note could not be written.
     */
    @Synchronized
    fun retarget(id: Long, previous: BackupNote, target: Fingerprint): Boolean {
        // Compare and set: the note is read again here, and changed only while it is still the kept note [previous] was read from. A write that
        // began in between (its write note is on disk now) or a newer kept note is never overwritten with a stale copy.
        val current = note(id) ?: return false
        if (current.state != BackupState.KEPT || current.target != previous.target || current.original != previous.original) return false
        return keptFile(id).isFile && DurableJson.write(noteFile(id), current.copy(target = target).toJson())
    }

    /**
     * The earlier backup a write of [note] must not lose: the note it carries, while that kept file is still there, is exactly what the
     * note says and is not an hour old yet. Null when there is none (the write then replaces the kept file, as before).
     */
    @Synchronized
    fun olderOf(note: BackupNote): BackupNote? {
        val older = note.older ?: return null
        if (now() - older.atMs >= KEEP_MS || now() < older.atMs) return null
        val kept = keptFile(note.id)
        if (!kept.isFile || runCatching { Fingerprint.of(kept) }.getOrNull() != older.original) return null
        return older
    }

    /**
     * The write did not happen, or the original is back as it was: the pending copy goes. [previous] is the note of
     * a kept backup from an earlier replace, written back so its Undo still works.
     */
    @Synchronized
    fun drop(id: Long, previous: BackupNote?) {
        if (previous != null && previous.state == BackupState.KEPT && keptFile(id).isFile) {
            // The note first, then the pending copy goes: a death in between leaves the write note with its copy, which the next start puts
            // right. The other order left a write note with no copy, and nothing to say what the photo should hold.
            if (DurableJson.write(noteFile(id), previous.toJson())) endWrite(id)
        } else {
            forget(id)
        }
    }

    /** Everything about [id] goes. */
    @Synchronized
    fun forget(id: Long) {
        probeFile(id).delete()
        pendingFile(id).delete()
        editFile(id).delete()
        savedMark(id).delete()
        heldMark(id).delete()
        keptFile(id).delete()
        noteFile(id).delete()
        File(dir, "$id.json.tmp").delete()
        File(dir, "$id.held.tmp").delete()
    }

    /** [kept] that deletes nothing: for readers that do not hold the photo's lock ([sweepExpired] and the writes delete the old ones). */
    @Synchronized
    fun peekKept(id: Long): BackupNote? {
        val note = note(id)?.takeIf { it.state == BackupState.KEPT && keptFile(id).isFile } ?: return null
        return note.takeIf { now() - it.atMs < KEEP_MS && now() >= it.atMs }
    }

    /** The kept backup of [id] while it is younger than [KEEP_MS] (an older one is deleted here). */
    @Synchronized
    fun kept(id: Long): BackupNote? {
        val note = note(id)?.takeIf { it.state == BackupState.KEPT && keptFile(id).isFile } ?: return null
        if (now() - note.atMs >= KEEP_MS || now() < note.atMs) {
            forget(id)
            return null
        }
        return note
    }

    /** The item ids that have any file in the folder. */
    @Synchronized
    fun ids(): List<Long> = dir.listFiles()?.mapNotNull { it.name.substringBefore('.').toLongOrNull() }?.toSortedSet()?.toList().orEmpty()

    /**
     * Puts the files of [id] in order: a damaged note, an expired or file-less kept backup and a stray pending copy (with the new bytes
     * beside it) go. Returns the note when it is still in [BackupState.WRITING]: a write that was not finished (its pending copy may be gone;
     * [ReplaceEngine.recover] looks at the photo and settles it, the earlier backup following whatever the photo holds).
     */
    @Synchronized
    fun sweepOne(id: Long): BackupNote? {
        // A comparison copy an older build made outlives nothing but a kill in the middle of it.
        probeFile(id).delete()
        val note = note(id)
        when {
            note == null -> forget(id)
            note.state == BackupState.WRITING -> return note
            kept(id) == null -> forget(id)
            else -> endWrite(id)
        }
        return null
    }

    /**
     * The photos whose original this folder still needs, at [nowMs]: a kept backup under an hour old, and any write note (an unfinished write
     * is never treated as "nothing here"). Read only, for the screens that must not write over such a photo (Compress, Convert, the editor).
     */
    fun protectedIds(nowMs: Long): Set<Long> = ids().filterTo(HashSet()) { holdsOriginal(it, nowMs) }

    /** [protectedIds] for one photo. */
    fun holdsOriginal(id: Long, nowMs: Long): Boolean =
        note(id)?.let { it.state == BackupState.WRITING || nowMs - it.atMs in 0 until KEEP_MS } == true

    /** Names that are no item's (a temp file left by a crash). */
    @Synchronized
    fun sweepStrays() {
        dir.listFiles()?.filter { it.name.substringBefore('.').toLongOrNull() == null }?.forEach { it.delete() }
    }

    /**
     * Deletes kept backups older than [KEEP_MS], damaged notes and files no note explains. Returns the notes still in
     * [BackupState.WRITING] whose pending copy is there: writes the app did not finish.
     */
    @Synchronized
    fun sweep(): List<BackupNote> {
        val interrupted = ids().mapNotNull(::sweepOne)
        sweepStrays()
        return interrupted
    }

    /**
     * Deletes the original of [id] once its hour is over: a kept backup ([kept] does it), a kept note whose file is gone, a keep that was
     * interrupted ([finishKeep] deletes it once the hour is over), the earlier original under an unfinished write. The pending copy of a
     * write note is never deleted here (it may be the only complete photo): the engine settles that at the next start. Needs no photo.
     */
    @Synchronized
    fun expire(id: Long) {
        val note = note(id) ?: return
        when {
            note.state == BackupState.KEPT -> if (!keptFile(id).isFile) forget(id) else kept(id)
            !pendingFile(id).isFile && note.keep && hourOver(note.atMs) -> finishKeep(id)
            // With the pending copy there, the kept file is the earlier original; without it the kept file is this write's own backup
            // (a recovery made it the kept file and could not write the note), and that one has its own hour.
            note.older != null && pendingFile(id).isFile && keptFile(id).isFile && hourOver(note.older.atMs) && !undoTarget(note) -> keptFile(id).delete()
        }
    }

    /**
     * The kept file is what [note]'s write was putting over the photo (an Undo writes the kept file itself): it is the proof that what an Undo
     * cut short left is ours ([ReplaceEngine.recover]), so it stays past its hour until the write is settled, like the write's own pending copy.
     */
    private fun undoTarget(note: BackupNote): Boolean = note.older?.original == note.target

    /** Bytes the folder holds now. */
    fun sizeBytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        /** The folder under `noBackupFilesDir`. */
        const val DIR = "originals"

        /** How long Undo can put an original back. */
        const val KEEP_MS = 60 * 60 * 1000L

        /** Forces [file]'s bytes to disk. */
        fun sync(file: File) {
            FileOutputStream(file, true).use { it.fd.sync() }
        }

        /** Forces [dir]'s entries to disk (a file just made in it). Linux and Android allow it; a system that will not open a folder is skipped. */
        fun syncDir(dir: File) {
            try {
                FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
            } catch (_: Exception) {
            }
        }
    }
}
