package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.BlurScore
import com.markfoundry.gallery.domain.BlurryItem
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.domain.CleanupLists
import com.markfoundry.gallery.domain.DuplicateCandidate
import com.markfoundry.gallery.domain.DuplicateSet
import com.markfoundry.gallery.domain.Duplicates
import com.markfoundry.gallery.domain.Similar
import com.markfoundry.gallery.domain.SimilarCandidate
import com.markfoundry.gallery.domain.SimilarSet
import com.markfoundry.gallery.edit.Raster
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanYielded
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What the index keeps per item. A record is valid for the item's current [generation]
 * (MediaStore GENERATION_MODIFIED) and [size]; see [ScanDiff.isFresh]. Fields stay null until computed.
 */
data class HashRecord(
    val id: Long,
    val generation: Long,
    val size: Long,
    val modifiedSec: Long,
    val sha256: String? = null,
    val dHash: Long? = null,
    val pHash: Long? = null,
    val blur: Float? = null,
    val detail: Float? = null,
    val hasLocation: Boolean? = null,
)

/** The hash index (SQLite on the phone, [MemoryHashStore] in tests). Writes are per batch. */
interface HashStore {
    fun loadAll(): Map<Long, HashRecord>
    fun upsert(records: Collection<HashRecord>)
    fun delete(ids: Collection<Long>)

    /** Keys of the sets the user chose to ignore ("Ignore this set", 5.35); see [DuplicateSet.key], [SimilarSet.key]. */
    fun ignoredSets(): Set<String> = emptySet()

    fun setIgnored(key: String, ignored: Boolean) {}
}

class MemoryHashStore : HashStore {
    val records = LinkedHashMap<Long, HashRecord>()
    val ignored = LinkedHashSet<String>()
    override fun loadAll(): Map<Long, HashRecord> = synchronized(records) { HashMap(records) }
    override fun upsert(records: Collection<HashRecord>) = synchronized(this.records) { records.forEach { this.records[it.id] = it } }
    override fun delete(ids: Collection<Long>) = synchronized(records) { ids.forEach { records.remove(it) } }
    override fun ignoredSets(): Set<String> = synchronized(ignored) { HashSet(ignored) }
    override fun setIgnored(key: String, ignored: Boolean) {
        synchronized(this.ignored) { if (ignored) this.ignored += key else this.ignored -= key }
    }
}

/** Where the scanner reads from: MediaStore on the phone, fakes in tests. */
interface ScanSource {
    /** id -> GENERATION_MODIFIED for every item the scanner may see. */
    fun generations(): Map<Long, Long>
    fun open(item: MediaItem): InputStream?
    /** A small upright thumbnail (about 256 px), or null when the system has none. */
    fun thumbnail(item: MediaItem): Raster?
    fun hasLocation(item: MediaItem): Boolean
}

object ScanDiff {
    /**
     * A stored record still describes the file when the size is the same and either the generation
     * or the file's modified time is unchanged. Generation alone would rehash after every favourite
     * toggle (any row update bumps it); size + modified time alone would miss an in-place rewrite
     * that keeps the time. Requiring the size and one of the two avoids both.
     */
    fun isFresh(record: HashRecord?, item: MediaItem, generation: Long): Boolean =
        record != null && record.size == item.sizeBytes && (record.generation == generation || record.modifiedSec == item.modifiedSec)

    /** Stored ids no longer in the library. */
    fun gone(stored: Map<Long, HashRecord>, items: List<MediaItem>): List<Long> {
        val live = items.mapTo(HashSet()) { it.id }
        return stored.keys.filter { it !in live }
    }
}

enum class ScanPhase { EXACT, SIMILAR, DONE }

/** [done] of [total] in [phase]; for the progress line and the "Checking..." rows. */
data class ScanProgress(val phase: ScanPhase, val done: Int, val total: Int)

/**
 * One analysis. Every list is already in display order. While a first analysis runs, partial reports name the
 * categories already finished in [ready] (screenshots and large files at once, duplicates next, similar and blurry
 * last); a finished report has all of them.
 */
data class CleanupReport(
    val duplicates: List<DuplicateSet> = emptyList(),
    val similar: List<SimilarSet> = emptyList(),
    val screenshots: List<MediaItem> = emptyList(),
    val large: List<MediaItem> = emptyList(),
    val blurry: List<BlurryItem> = emptyList(),
    val ready: Set<CleanupKind> = CleanupKind.entries.toSet(),
) {
    /** Every category is finished. */
    val complete: Boolean get() = ready.size == CleanupKind.entries.size

    companion object {
        /**
         * Screenshots and large files, which need only what MediaStore already says (no file is read): ready the moment the
         * screen opens, without waiting for the one-heavy-scan-at-a-time gate that the hashing needs.
         */
        fun metadataOnly(items: List<MediaItem>) = CleanupReport(
            screenshots = CleanupLists.screenshots(items),
            large = CleanupLists.large(items),
            ready = setOf(CleanupKind.SCREENSHOTS, CleanupKind.LARGE),
        )
    }

    /**
     * This report as the library is now ([library] by id): items that left it (trashed, deleted, hidden) are dropped,
     * every item is the library's current copy, a set left with one item disappears, and sets whose key is in
     * [ignored] are left out. Duplicates, similar shots and blurry photos were judged on the bytes that were hashed,
     * so a member whose size or modified time changed since (edited by another app) is dropped too: it is no longer
     * known to be a copy. A duplicate set that lost its keeper keeps the next copy in keeper order (the others are
     * stored in that order); a similar set that lost its best shot falls back to a favourite, then the newest, until
     * the next analysis judges sharpness again. Cheap enough to run on every library change at 50,000 items.
     */
    fun live(library: Map<Long, MediaItem>, ignored: Set<String> = emptySet()): CleanupReport {
        fun List<MediaItem>.current(): List<MediaItem> = mapNotNull { library[it.id] }
        fun MediaItem.unchanged(): MediaItem? = library[id]?.takeIf { it.sizeBytes == sizeBytes && it.modifiedSec == modifiedSec }
        fun List<MediaItem>.unchanged(): List<MediaItem> = mapNotNull { it.unchanged() }
        return copy(
            duplicates = duplicates.mapNotNull { set ->
                if (set.key in ignored) return@mapNotNull null
                val left = set.items.unchanged()
                if (left.size < 2) null else DuplicateSet(set.sha256, left.first(), left.drop(1))
            },
            similar = similar.mapNotNull { set ->
                if (set.key in ignored) return@mapNotNull null
                val left = set.items.unchanged()
                if (left.size < 2) return@mapNotNull null
                val best = left.firstOrNull { it.id == set.best.id }
                    ?: left.maxWith(compareBy<MediaItem> { it.favorite }.thenBy { it.takenMs }.thenBy { it.id })
                SimilarSet(best, left)
            },
            screenshots = screenshots.current(),
            large = large.current(),
            blurry = blurry.mapNotNull { b -> b.item.unchanged()?.let { b.copy(item = it) } },
        )
    }

    /**
     * Every item that could go, each counted once even when it is in two lists. Keepers of duplicate sets and best
     * shots of similar sets are never counted. Only shown when nothing is pre-selected ([total]).
     */
    val upToBytes: Long
        get() {
            val seen = HashMap<Long, Long>()
            duplicates.forEach { s -> s.others.forEach { seen[it.id] = it.sizeBytes } }
            similar.forEach { s -> s.others.forEach { seen[it.id] = it.sizeBytes } }
            (screenshots + large + blurry.map { it.item }).forEach { seen[it.id] = it.sizeBytes }
            val keep = duplicates.mapTo(HashSet()) { it.keeper.id } + similar.map { it.best.id }
            return seen.filterKeys { it !in keep }.values.sum()
        }

    /** What the default selections remove: only duplicate copies are pre-selected. */
    val defaultBytes: Long get() = duplicates.sumOf { it.reclaimBytes }

    /**
     * The overview headline and the Utilities card (5.34, 5.16): "You could free up to" the default selection. When
     * nothing is pre-selected (no duplicates) it is what there is to review instead, so it never reads "0 B" while
     * screenshots or large files wait.
     */
    val total: CleanupTotal
        get() = defaultBytes.let { if (it > 0) CleanupTotal(it, preselected = true) else CleanupTotal(upToBytes, preselected = false) }
}

/** [bytes] the default selection frees ([preselected]), or, when nothing is pre-selected, all there is to review. */
data class CleanupTotal(val bytes: Long, val preselected: Boolean)

/**
 * Hashes what is new or changed, reuses everything else from the [store], and builds a [CleanupReport].
 * Exact duplicates come first (only items sharing a size are read), then perceptual hashes and blur
 * for photos from their thumbnails. Results are written every [batchSize] items, so a cancelled scan
 * (screen left, app killed) resumes where it stopped. Cancellation is cooperative between items.
 */
class CleanupScanner(
    private val source: ScanSource,
    private val store: HashStore,
    private val batchSize: Int = 50,
    /** Asked after every file or thumbnail: sleeps as the phone allows, and says stop with [ScanYielded] (docs/EFFICIENCY.md). */
    private val pacing: Pacing = Pacing.NONE,
) {
    /** How many files were read or thumbnails decoded in the last [scan] (tests check rescans are cheap). */
    var lastReads = 0
        private set

    /**
     * [onPartial] gets the categories as they finish: screenshots and large files before anything is read (they
     * need no hashing), then duplicates. The returned report is the finished one. [onProgress] stays last, so a
     * trailing lambda is still the progress callback.
     */
    suspend fun scan(
        items: List<MediaItem>,
        onPartial: (CleanupReport) -> Unit = {},
        onProgress: (ScanProgress) -> Unit = {},
    ): CleanupReport {
        lastReads = 0
        var partial = CleanupReport.metadataOnly(items)
        onPartial(partial)
        val gens = source.generations()
        val records = HashMap(store.loadAll())
        ScanDiff.gone(records, items).takeIf { it.isNotEmpty() }?.let { gone ->
            store.delete(gone)
            gone.forEach(records::remove)
        }
        /** The stored record if it still describes the file, else null (never read a stale hash). */
        fun fresh(item: MediaItem): HashRecord? = records[item.id]?.takeIf { ScanDiff.isFresh(it, item, gens[item.id] ?: 0L) }
        fun base(item: MediaItem): HashRecord =
            fresh(item)?.copy(generation = gens[item.id] ?: 0L) ?: HashRecord(item.id, gens[item.id] ?: 0L, item.sizeBytes, item.modifiedSec)

        // 1. Exact duplicates: hash only items that share a size with another.
        val sameSize = Duplicates.sizeCollisions(items)
        val needSha = sameSize.filter { base(it).sha256 == null }
        runBatches(needSha, ScanPhase.EXACT, sameSize.size - needSha.size, sameSize.size, onProgress, records) { item ->
            val sha = source.open(item)?.use { Hashing.hex(Hashing.sha256(it)) }
            lastReads++
            base(item).copy(sha256 = sha)
        }
        val roughSets = Duplicates.find(sameSize.map { DuplicateCandidate(it, fresh(it)?.sha256) })
        // Location only matters for choosing a keeper, so it is read for duplicate members only.
        val members = roughSets.flatMap { it.items }.filter { base(it).hasLocation == null }
        if (members.isNotEmpty()) {
            val updated = ArrayList<HashRecord>(members.size)
            try {
                for (item in members) {
                    coroutineContext.ensureActive()
                    updated += base(item).copy(hasLocation = source.hasLocation(item))
                    if (!pacing.between()) throw ScanYielded()
                }
            } finally {
                // Also when stopped: what was read is kept, and the next scan reads only the rest.
                if (updated.isNotEmpty()) {
                    store.upsert(updated)
                    updated.forEach { records[it.id] = it }
                }
            }
        }
        val duplicates = Duplicates.find(sameSize.map { DuplicateCandidate(it, fresh(it)?.sha256, fresh(it)?.hasLocation == true) })
        partial = partial.copy(duplicates = duplicates, ready = partial.ready + CleanupKind.DUPLICATES)
        onPartial(partial)

        // 2. Perceptual hashes and blur for photos.
        val photos = items.filter { !it.isVideo && !it.mime.equals("image/gif", ignoreCase = true) }
        val needPerceptual = photos.filter { base(it).pHash == null }
        runBatches(needPerceptual, ScanPhase.SIMILAR, photos.size - needPerceptual.size, photos.size, onProgress, records) { item ->
            val p = source.thumbnail(item)?.let(Hashing::perceptual)
            lastReads++
            // A photo with no thumbnail gets 0s so it is not retried on every scan; detail 0 = not judged.
            base(item).copy(dHash = p?.dHash ?: 0L, pHash = p?.pHash ?: 0L, blur = p?.blur ?: 0f, detail = p?.detail ?: 0f)
        }
        val repeats = duplicates.flatMapTo(HashSet()) { s -> s.others.map { it.id } }
        val similar = Similar.cluster(
            photos.filter { it.id !in repeats }.mapNotNull { item ->
                val r = fresh(item) ?: return@mapNotNull null
                if ((r.detail ?: 0f) <= 0f) null else SimilarCandidate(item, r.pHash ?: return@mapNotNull null, r.blur ?: 0f)
            },
        )
        val blurry = CleanupLists.blurry(
            photos.mapNotNull { item ->
                val r = fresh(item) ?: return@mapNotNull null
                val score = r.blur ?: return@mapNotNull null
                BlurryItem(item, score, BlurScore.level(score, r.detail ?: 0f))
            },
        )
        onProgress(ScanProgress(ScanPhase.DONE, items.size, items.size))
        return partial.copy(similar = similar, blurry = blurry, ready = CleanupKind.entries.toSet())
    }

    private suspend fun runBatches(
        todo: List<MediaItem>,
        phase: ScanPhase,
        already: Int,
        total: Int,
        onProgress: (ScanProgress) -> Unit,
        records: MutableMap<Long, HashRecord>,
        compute: (MediaItem) -> HashRecord,
    ) {
        onProgress(ScanProgress(phase, already, total))
        var done = already
        for (chunk in todo.chunked(batchSize)) {
            val out = ArrayList<HashRecord>(chunk.size)
            try {
                for (item in chunk) {
                    coroutineContext.ensureActive()
                    out += try {
                        compute(item)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Unreadable file (deleted while scanning, corrupt): skip it this time.
                        if (!pacing.between()) throw ScanYielded()
                        continue
                    }
                    if (!pacing.between()) throw ScanYielded()
                }
            } finally {
                // Also on cancellation: whatever was hashed is kept, so the next scan resumes here.
                if (out.isNotEmpty()) {
                    store.upsert(out)
                    out.forEach { records[it.id] = it }
                }
            }
            done += chunk.size
            onProgress(ScanProgress(phase, done, total))
        }
    }
}

/**
 * How the cleanup analysis takes its turn at the one-heavy-scan-at-a-time gate, apart from Android so the lease and status
 * handling are unit tests: an attempt that yields (a "Scan now" took the gate, a screen scan was told to stop) gives the gate
 * back, waits for it again and goes on from the records the attempt saved.
 */
internal object CleanupPass {
    /** The finished report. [attempt] returns null, or throws [ScanYielded], when it made way for another scan. */
    suspend fun untilDone(runner: ScanRunner, job: ScanJob, attempt: suspend (ScanRunner.Run) -> CleanupReport?): CleanupReport {
        while (true) {
            val done = runner.gated(job, busy = { null }) { run ->
                try {
                    attempt(run)
                } catch (_: ScanYielded) {
                    null
                }
            }
            if (done != null) return done
        }
    }
}
