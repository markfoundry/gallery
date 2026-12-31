package com.markfoundry.gallery.vault

import com.google.crypto.tink.Aead
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.fileDateMs
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * One library item to move into the vault, as the library described it when it was picked. [takenMs] is the date the
 * library showed (the vault grid sorts by it); [fileDateMs] is the date a file made from it may carry (Move out): set in
 * Photos or recorded by the camera, 0 for an estimate (`MediaItem.fileDateMs`).
 */
data class ImportCandidate(
    val sourceId: Long,
    val name: String,
    val mime: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val takenMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val album: String = "",
    val relativePath: String = "",
    val favorite: Boolean = false,
    val modifiedSec: Long = 0,
    val fileDateMs: Long = 0,
) {
    internal fun toJson(): JSONObject = JSONObject()
        .put("id", sourceId).put("name", name).put("mime", mime).put("video", isVideo).put("size", sizeBytes)
        .put("taken", takenMs).put("w", width).put("h", height).put("duration", durationMs)
        .put("album", album).put("path", relativePath).put("favorite", favorite).put("modified", modifiedSec)
        .put("fileDate", fileDateMs)

    companion object {
        fun from(item: MediaItem) = ImportCandidate(
            sourceId = item.id, name = item.name, mime = item.mime, isVideo = item.isVideo, sizeBytes = item.sizeBytes,
            takenMs = item.takenMs, width = item.width, height = item.height, durationMs = item.durationMs,
            album = item.bucket, relativePath = item.relativePath, favorite = item.favorite, modifiedSec = item.modifiedSec,
            fileDateMs = item.fileDateMs,
        )

        internal fun fromJson(o: JSONObject) = ImportCandidate(
            sourceId = o.getLong("id"), name = o.getString("name"), mime = o.getString("mime"), isVideo = o.getBoolean("video"),
            sizeBytes = o.getLong("size"), takenMs = o.optLong("taken"), width = o.optInt("w"), height = o.optInt("h"),
            durationMs = o.optLong("duration"), album = o.optString("album"), relativePath = o.optString("path"),
            favorite = o.optBoolean("favorite"), modifiedSec = o.optLong("modified"), fileDateMs = o.optLong("fileDate"),
        )
    }
}

/** The original as the library reports it. Trashing can change the modified time, so [inTrash] is separate. */
data class SourceFingerprint(val sizeBytes: Long, val modifiedSec: Long, val inTrash: Boolean = false)

/** Reads originals from the library. */
interface ImportSource {
    /** The original's bytes. Throws when it cannot be read. */
    fun open(item: ImportCandidate): InputStream

    /** The original as the library reports it now, or null when it is gone. */
    fun fingerprint(item: ImportCandidate): SourceFingerprint?

    /** A small JPEG made in memory (never written to disk), or null. */
    fun thumbnail(item: ImportCandidate): ByteArray?

    /**
     * False when [open] gives altered bytes (Android strips location without ACCESS_MEDIA_LOCATION). Such an
     * item is still copied into the vault, but its original is never trashed: the copy is not the whole photo.
     */
    fun readsExactBytes(item: ImportCandidate): Boolean = true
}

/** Moves originals to the system Trash, through `MediaActions.trash` in the app. */
fun interface OriginalsTrasher {
    /** One batch (a system dialog per [TRASH_REQUEST_MAX] items at most). Returns the source ids now CONFIRMED in Trash by asking the library again. */
    suspend fun trash(items: List<ImportCandidate>): Set<Long>
}

/** Android 16 refuses a Trash request for more items than this, so the originals are asked for in requests of at most this many. */
const val TRASH_REQUEST_MAX = 2000

/**
 * How a trasher decides: ask ([request], one system dialog at most) only for items not in Trash yet, then believe
 * only what the library says afterwards ([trashedNow]), since a dialog can be cancelled without saying so. More than
 * [maxPerRequest] are asked for in requests of that many, one after the other; the first that does not all land
 * (declined, or it could not be shown) ends it, so a "no" is not followed by more dialogs. Without a way to ask
 * ([request] null), only what is already in Trash counts.
 */
internal suspend fun confirmTrash(
    items: List<ImportCandidate>,
    trashedNow: suspend (List<ImportCandidate>) -> Set<Long>,
    maxPerRequest: Int = TRASH_REQUEST_MAX,
    request: (suspend (List<ImportCandidate>) -> Unit)?,
): Set<Long> {
    val before = trashedNow(items)
    val rest = items.filter { it.sourceId !in before }
    if (rest.isEmpty() || request == null) return before
    for (part in rest.chunked(maxPerRequest)) {
        request(part)
        if (trashedNow(part).size < part.size) break
    }
    return trashedNow(items)
}

fun interface SpaceProbe {
    fun usableBytes(): Long
}

data class SpaceShortfall(val neededBytes: Long, val freeBytes: Long)

/** Fault-injection points, in the order an item passes them. */
enum class ImportStep { OPEN, BEFORE_RENAME, VERIFY, RECHECK, THUMB, COMMIT, TRASH }

data class ImportProgress(
    val total: Int,
    val processed: Int,
    val currentName: String?,
    /** Rows of the progress checklist: copied and encrypted, checked against the original, originals in Trash. */
    val copied: Int,
    val verified: Int,
    val trashed: Int,
    val bytesDone: Long,
    val bytesTotal: Long,
    val phase: Phase,
) {
    enum class Phase { COPYING, TRASHING, DONE }

    val fraction: Float get() = if (bytesTotal <= 0) (if (total == 0) 1f else processed / total.toFloat()) else (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
}

data class ImportResult(
    /** In the vault, original confirmed in Trash. */
    val moved: Int = 0,
    /** In the vault; the original is still in the library because Trash was declined or failed. [ImportJob.resume] retries. */
    val awaitingTrash: Int = 0,
    /** In the vault; the original was kept in the library because it changed after copying or could not be read exactly. */
    val keptBoth: Int = 0,
    /** Left in the library: could not be read or did not verify. */
    val failed: List<String> = emptyList(),
    /** Left in the library because the user stopped. */
    val left: Int = 0,
    /** The vault locked mid-way; nothing was lost, [ImportJob.resume] continues after unlocking. */
    val interrupted: Boolean = false,
    val notEnoughSpace: SpaceShortfall? = null,
)

/** What an interrupted import left, for the "Finish adding {n} items?" banner. */
data class PendingImport(val toCopy: Int, val toTrash: Int)

/**
 * Moves library items into the vault without a moment where the only copy is unverified. Per item:
 * read and encrypt (hashing the bytes read), fsync, rename into place, decrypt the stored copy and compare
 * hashes, read the original again and compare, then commit the item's metadata. Only after every item is
 * done are the verified originals sent to Trash, in one batch, and only if they did not change meanwhile.
 *
 * A journal (encrypted, it holds file names) lists the batch, so a killed process resumes: items with
 * committed metadata are in the vault, everything else is redone from the untouched original.
 */
class ImportJob internal constructor(
    private val store: VaultStore,
    private val journal: ImportJournal,
    private val source: ImportSource,
    private val trasher: OriginalsTrasher,
    private val space: SpaceProbe,
    private val clock: VaultClock,
    private val recheckOriginal: Boolean = true,
) {
    internal var faults: (ImportStep, String) -> Unit = { _, _ -> }

    fun pending(): PendingImport? = journal.pending(store)

    /** Starts a new batch. Throws [IllegalStateException] when an earlier one must be resumed or abandoned first. */
    suspend fun start(
        candidates: List<ImportCandidate>,
        onProgress: (ImportProgress) -> Unit = {},
        shouldStop: () -> Boolean = { false },
    ): ImportResult {
        check(pending() == null) { "an earlier import is unfinished" }
        val unique = candidates.distinctBy { it.sourceId }
        if (unique.isEmpty()) return ImportResult()
        val needed = spaceNeeded(unique)
        val free = space.usableBytes()
        if (free < needed) return ImportResult(notEnoughSpace = SpaceShortfall(needed, free))
        val job = ImportJournal.Job(VaultStore.newUuid(), clock.wallMs(), unique.map { ImportJournal.Entry(VaultStore.newUuid(), it) })
        journal.write(job)
        return run(job, onProgress, shouldStop)
    }

    suspend fun resume(onProgress: (ImportProgress) -> Unit = {}, shouldStop: () -> Boolean = { false }): ImportResult {
        val job = journal.read() ?: return ImportResult()
        return run(job, onProgress, shouldStop)
    }

    /** "Leave them": items not yet in the vault stay in the library; items already in the vault keep their original too. */
    fun abandon(): ImportResult {
        val job = journal.read() ?: return ImportResult()
        var left = 0
        var both = 0
        for (e in job.entries.filter { it.state == ImportJournal.State.PENDING }) {
            if (store.hasMeta(e.uuid)) {
                both++
            } else {
                store.discard(e.uuid)
                left++
            }
        }
        journal.delete()
        return ImportResult(keptBoth = both, left = left)
    }

    private suspend fun run(job: ImportJournal.Job, onProgress: (ImportProgress) -> Unit, shouldStop: () -> Boolean): ImportResult {
        val entries = job.entries.toMutableList()
        val todo = entries.filter { it.state == ImportJournal.State.PENDING }
        val passes = if (recheckOriginal) 3 else 2
        val p = Tracker(todo.size, todo.sumOf { it.candidate.sizeBytes } * passes, onProgress)
        var stopped = false
        var interrupted = false

        for (i in entries.indices) {
            val e = entries[i]
            if (e.state != ImportJournal.State.PENDING) continue
            if (store.hasMeta(e.uuid)) { // committed before a crash or a stop
                p.skip(e.candidate.sizeBytes * passes)
                continue
            }
            if (!store.isOpen) {
                interrupted = true
                break
            }
            if (shouldStop()) {
                stopped = true
                break
            }
            p.current(e.candidate.name)
            try {
                copyOne(e, p, shouldStop)
            } catch (_: StoppedException) {
                store.discard(e.uuid)
                stopped = true
                break
            } catch (_: VaultLockedException) {
                store.discard(e.uuid)
                interrupted = true
                break
            } catch (ex: Exception) {
                store.discard(e.uuid)
                entries[i] = e.copy(state = ImportJournal.State.FAILED, reason = ex.javaClass.simpleName)
                journal.write(job.copy(entries = entries))
                p.failed(e.candidate.sizeBytes * passes)
            }
        }

        if (interrupted) return ImportResult(interrupted = true, failed = entries.failedNames())

        store.flushIndex()
        p.phase(ImportProgress.Phase.TRASHING)
        faults(ImportStep.TRASH, "")
        // Checked right before trashing: an original edited since its copy was made is kept.
        val ready = entries.withIndex().filter { (_, e) -> e.state == ImportJournal.State.PENDING && store.hasMeta(e.uuid) }
        val (same, changed) = ready.partition { (_, e) -> originalUnchanged(e) }
        for ((i, e) in changed) entries[i] = e.copy(state = ImportJournal.State.KEPT_BOTH)
        val confirmed = if (same.isEmpty()) {
            emptySet()
        } else {
            try {
                trasher.trash(same.map { it.value.candidate })
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                emptySet()
            }
        }
        for ((i, e) in same) {
            if (e.candidate.sourceId in confirmed) entries[i] = e.copy(state = ImportJournal.State.TRASHED)
        }
        if (stopped) {
            for (i in entries.indices) {
                val e = entries[i]
                if (e.state == ImportJournal.State.PENDING && !store.hasMeta(e.uuid)) entries[i] = e.copy(state = ImportJournal.State.LEFT)
            }
        }
        val awaiting = entries.count { it.state == ImportJournal.State.PENDING }
        if (awaiting == 0) journal.delete() else journal.write(job.copy(entries = entries))
        p.trashed(entries.count { it.state == ImportJournal.State.TRASHED })
        p.phase(ImportProgress.Phase.DONE)

        return ImportResult(
            moved = entries.count { it.state == ImportJournal.State.TRASHED },
            awaitingTrash = awaiting,
            keptBoth = entries.count { it.state == ImportJournal.State.KEPT_BOTH },
            failed = entries.failedNames(),
            left = entries.count { it.state == ImportJournal.State.LEFT },
        )
    }

    private fun copyOne(e: ImportJournal.Entry, p: Tracker, shouldStop: () -> Boolean) {
        val c = e.candidate
        val uuid = e.uuid
        store.discard(uuid) // leftovers of an attempt that died before committing
        faults(ImportStep.OPEN, uuid)
        val before = source.fingerprint(c) ?: throw IOException("original is gone")
        val (sha, size) = source.open(c).use { input ->
            store.writeMedia(uuid, input, onBytes = p::bytes, shouldStop = shouldStop, beforeRename = { faults(ImportStep.BEFORE_RENAME, uuid) })
        }
        p.copied()
        faults(ImportStep.VERIFY, uuid)
        if (store.hashMedia(uuid, p::bytes) != sha) throw IOException("stored copy does not match")
        if (recheckOriginal) {
            faults(ImportStep.RECHECK, uuid)
            if (source.open(c).use { sha256Hex(it, p::bytes) } != sha) throw IOException("original changed while copying")
        }
        p.verified()
        val thumb = try {
            faults(ImportStep.THUMB, uuid)
            source.thumbnail(c)?.also { store.writeThumb(uuid, it) }
        } catch (_: Exception) {
            null // a thumbnail is optional: the grid can make one later from the item itself
        }
        faults(ImportStep.COMMIT, uuid)
        store.commit(
            VaultItem(
                uuid = uuid, name = c.name, mime = c.mime, isVideo = c.isVideo, sizeBytes = size, sha256 = sha,
                takenMs = c.takenMs, width = c.width, height = c.height, durationMs = c.durationMs, album = c.album,
                relativePath = c.relativePath, favorite = c.favorite, importedMs = clock.wallMs(), hasThumb = thumb != null,
                sourceId = c.sourceId, sourceModifiedSec = before.modifiedSec, fileDateMs = c.fileDateMs,
            ),
            flush = false,
        )
    }

    /**
     * The copy was made from the original's exact bytes, and the original still looks exactly as when it was
     * copied (or is already in Trash, which still reports it).
     */
    private fun originalUnchanged(e: ImportJournal.Entry): Boolean {
        if (!source.readsExactBytes(e.candidate)) return false
        val item = store.item(e.uuid) ?: return false
        val now = runCatching { source.fingerprint(e.candidate) }.getOrNull() ?: return false
        return now.inTrash || (now.modifiedSec == item.sourceModifiedSec && now.sizeBytes == item.sizeBytes)
    }

    private fun List<ImportJournal.Entry>.failedNames() = filter { it.state == ImportJournal.State.FAILED }.map { it.candidate.name }

    private class Tracker(val total: Int, val bytesTotal: Long, val emit: (ImportProgress) -> Unit) {
        var processed = 0
        var copied = 0
        var verified = 0
        var trashed = 0
        var bytes = 0L
        var name: String? = null
        var phase = ImportProgress.Phase.COPYING

        fun send() = emit(ImportProgress(total, processed, name, copied, verified, trashed, bytes, bytesTotal, phase))
        fun current(n: String) { name = n; send() }
        fun bytes(n: Int) { bytes += n; send() }
        fun copied() { copied++; send() }
        fun verified() { verified++; processed++; send() }
        fun skip(b: Long) { processed++; copied++; verified++; bytes += b; send() }
        fun failed(b: Long) { processed++; bytes = (bytes + b).coerceAtMost(bytesTotal); send() }
        fun phase(ph: ImportProgress.Phase) { phase = ph; name = null; send() }
        fun trashed(n: Int) { trashed = n }
    }

    companion object {
        private const val THUMB_BUDGET = 96L * 1024
        private const val MARGIN = 32L * 1024 * 1024

        /** Bytes the batch needs: originals plus encryption overhead (40 B header, 16 B per 1 MiB segment) and thumbnails. */
        fun spaceNeeded(candidates: List<ImportCandidate>): Long =
            candidates.sumOf { it.sizeBytes + (it.sizeBytes shr 20) * 16 + 64 + THUMB_BUDGET } + MARGIN
    }
}

/** The batch being imported, sealed with the vault's metadata key. */
internal class ImportJournal(
    private val file: File,
    private val vaultId: String,
    private val aead: () -> Aead,
    private val durability: Durability,
) {
    enum class State { PENDING, TRASHED, KEPT_BOTH, FAILED, LEFT }

    data class Entry(val uuid: String, val candidate: ImportCandidate, val state: State = State.PENDING, val reason: String? = null)

    data class Job(val id: String, val startedMs: Long, val entries: List<Entry>)

    /** Null when there is no journal. A journal that does not decrypt is dropped: without it nothing gets trashed. */
    fun read(): Job? {
        if (!file.isFile) return null
        return try {
            val o = JSONObject(String(aead().decrypt(file.readBytes(), Labels.journal(vaultId))))
            val arr = o.getJSONArray("entries")
            Job(
                o.getString("id"), o.getLong("started"),
                List(arr.length()) {
                    val e = arr.getJSONObject(it)
                    Entry(e.getString("uuid"), ImportCandidate.fromJson(e.getJSONObject("item")), State.valueOf(e.getString("state")), e.optString("reason").ifEmpty { null })
                },
            )
        } catch (_: VaultLockedException) {
            null
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    fun uuids(): Set<String> = read()?.entries?.mapTo(HashSet()) { it.uuid } ?: emptySet()

    /** Unfinished entries, split by whether they already reached the vault; a finished journal is removed. */
    fun pending(store: VaultStore): PendingImport? {
        val open = read()?.entries?.filter { it.state == State.PENDING } ?: return null
        if (open.isEmpty()) {
            delete()
            return null
        }
        val inVault = open.count { store.hasMeta(it.uuid) }
        return PendingImport(toCopy = open.size - inVault, toTrash = inVault)
    }

    fun write(job: Job) {
        val arr = JSONArray()
        for (e in job.entries) {
            arr.put(JSONObject().put("uuid", e.uuid).put("item", e.candidate.toJson()).put("state", e.state.name).put("reason", e.reason ?: ""))
        }
        val plain = JSONObject().put("id", job.id).put("started", job.startedMs).put("entries", arr).toString().toByteArray()
        durability.writeAtomically(file, aead().encrypt(plain, Labels.journal(vaultId)))
    }

    fun delete() {
        file.delete()
    }
}
