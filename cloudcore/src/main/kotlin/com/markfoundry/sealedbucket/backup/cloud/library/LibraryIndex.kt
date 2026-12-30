package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.ContentIds
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.S3Error
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The list of the bucket for the Cloud library screen (design section 3.1, steps 2 to 7): the index segments listed (one request per 1,000 names), the ones this
 * phone does not hold yet fetched in [LANES] at a time and kept sealed in the [SegmentCache], then every segment opened and merged by the rules of version 1
 * ([IndexMerge]) into compact [PackedRows] and a [LibraryHealth]. **A second visit is the listing pages plus the segments that are new**; offline, the saved list is
 * merged from the saved copies alone. Names and folders are not in the rows: [entry] reads them from the saved segment when asked.
 *
 * **It never writes to the bucket** (it holds only the read-only half of the session) and never writes a decrypted byte to the disk. One index per library screen,
 * with that screen's [reader]: leaving the screen closes the reader, which ends a request in flight at once.
 */
@SealedBucketInternal
class LibraryIndex(
    private val reader: CloudReader,
    private val cache: SegmentCache,
    /** Whether a folder is a private folder now (a tile of it is blurred). Asked when a row is drawn ([PackedRows.isPrivate]), so a mark made during a visit counts at once. */
    private val privateFolder: (String) -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
    /** The marked folders as they are now (a new set at every change), when the caller has them: each folder is then looked up once per change ([FolderMarks]). */
    private val privateMarks: (() -> Set<String>)? = null,
    /** What segments that could not be saved (a full phone) may weigh in memory in one visit. */
    private val inMemoryMax: Long = IN_MEMORY_MAX,
    private val log: CoreLog = CoreLog.None,
) {
    /** The list as saved on this phone, with the time it was last checked against the bucket. */
    class Saved(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long)

    /** How a visit ended. */
    sealed interface Visit {
        /** The list of the bucket, checked now. */
        class Done(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long, val stats: IndexStats) : Visit

        /** No network: the saved list, when there is one. Nothing was asked of the bucket. */
        class Offline(val saved: Saved?) : Visit

        /** On mobile data and not allowed: nothing was asked. [estimateBytes] is about what the list weighs (what is saved of it; 0 when nothing is). */
        class NeedsMetered(val estimateBytes: Long, val saved: Saved?) : Visit

        /** The bucket cannot be used for [why] (a different backup, a newer format, the key, no such bucket, connections off ...): no list. */
        class Refused(val why: CloudWhy) : Visit

        /** The bucket did not answer after the client's tries: what is saved, when there is any. */
        class Unreachable(val saved: Saved?) : Visit

        /** The screen was left, or Stop was pressed. */
        data object Closed : Visit
    }

    /**
     * The rows last handed out and the segments that could not be kept on the disk (read from memory): what [entry] reads from. [parsed] holds the
     * entries of the last few segments opened for a name, so the restore sheet's check of a selection (one look-up per id, the ids in the list's
     * order) opens each segment once, not once per id. In memory only, and gone with the snapshot.
     */
    private class Snapshot(val rows: PackedRows, val memory: Map<String, ByteArray>) {
        val parsed = object : LinkedHashMap<Int, Map<String, List<CloudEntry>>>(PARSED_SEGMENTS, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Map<String, List<CloudEntry>>>?): Boolean = size > PARSED_SEGMENTS
        }
    }

    /** Segments opened and parsed for a name since this index was made (tests). */
    @Volatile internal var segmentsParsed = 0
        private set

    /** Why the lanes stopped. */
    private sealed interface Halt {
        class Gate(val why: OpenWhy) : Halt
        class Failed(val error: IOException) : Halt
    }

    @Volatile private var current: Snapshot? = null

    /**
     * The saved list, merged from the saved copies without any request; null when no visit ever completed for this destination on this phone. Blocking work:
     * run on IO.
     */
    suspend fun saved(): Saved? = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        try {
            savedList { job.ensureActive() }
        } catch (_: InterruptedIOException) {
            null
        }
    }

    /**
     * Reads the list of the bucket now: checks the network and the repository, lists `x/`, fetches the segments not saved yet and merges. [progress] gets (parts
     * saved, parts listed) as segments arrive, never going down (called on a background thread); [partial] gets the rows of what has arrived so far, at growing intervals (so the
     * tiles show while a first read goes on), and is called on a background thread. Cancelling the caller stops it before the next request; the segments
     * already fetched stay saved, so the next visit fetches only the rest.
     */
    suspend fun visit(
        allowMetered: Boolean,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
        partial: ((PackedRows) -> Unit)? = null,
    ): Visit = withContext(Dispatchers.IO) {
        try {
            read(allowMetered, progress, partial)
        } catch (_: InterruptedIOException) {
            Visit.Closed
        }
    }

    private suspend fun read(allowMetered: Boolean, progress: (Int, Int) -> Unit, partial: ((PackedRows) -> Unit)?): Visit {
        val job = currentCoroutineContext().job
        reader.gate(allowMetered)?.let { return stopped(it) }
        val keyObjectMissing = when (val check = reader.check()) {
            is CloudReader.RepoCheck.Ok -> check.keyObjectMissing
            is CloudReader.RepoCheck.Refused -> return Visit.Refused(check.why)
            CloudReader.RepoCheck.Unreachable -> return Visit.Unreachable(savedList { job.ensureActive() })
            CloudReader.RepoCheck.Closed -> return Visit.Closed
        }

        // The listing, a page of up to 1,000 names a request. Nothing is dropped from the saved copies until all of it has come and every new
        // segment is saved. What is kept of it is bounded whatever the bucket sends: the segments' names up to MAX_SEGMENTS, strays (an object
        // under x/ whose name is not a segment's) only counted, a page's entries past the 1,000 asked for not read, and the listing cut at a token
        // it gave before, at a token too long to be one, at MAX_LISTED objects or at MAX_LIST_PAGES pages: the list is then not whole.
        val names = ArrayList<Pair<String, Long>>()
        var strays = 0
        var cut = false
        try {
            var token: String? = null
            val tokens = HashSet<String>()
            var pages = 0
            var listed = 0
            listing@ do {
                job.ensureActive()
                val page = reader.reads.list(X, LIST_PAGE, token)
                if (page.objects.size > LIST_PAGE) cut = true
                for (k in 0 until minOf(page.objects.size, LIST_PAGE)) {
                    val o = page.objects[k]
                    val name = o.key.removePrefix(X)
                    when {
                        CloudIndex.segmentId(name) == null -> strays++
                        names.size < MAX_SEGMENTS -> names += name to o.size
                        else -> {
                            cut = true
                            break@listing
                        }
                    }
                }
                listed += minOf(page.objects.size, LIST_PAGE)
                token = page.next
                if (token != null && (token.length > MAX_TOKEN || ++pages >= MAX_LIST_PAGES || listed >= MAX_LISTED || !tokens.add(token))) {
                    cut = true
                    token = null
                }
            } while (token != null)
        } catch (e: IOException) {
            return failed(e) { savedList { job.ensureActive() } }
        }
        val sizes = names.toMap()
        // A body that came bigger than a segment can be (though listed small) is not asked for again while the bucket lists it with that size.
        val tooBigBefore = cache.manifest()?.tooBig.orEmpty().filter { (n, size) -> sizes[n] == size }
        val tooBig = ConcurrentHashMap<String, Long>()
        val distinct = names.distinctBy { it.first }
        // A segment over the cap, or of a size no sealed segment has (0, a few bytes), is not ours and is not fetched: it is unreadable, as one that is not there.
        val todo = distinct.filter { (name, size) ->
            size <= SegmentCache.MAX_SEGMENT && CloudFormat.plainLength(CloudFormat.KIND_INDEX, size) >= 0 && tooBigBefore[name] != size && !cache.has(name, size)
        }
        val total = distinct.size
        val done = AtomicInteger(total - todo.size)
        progress(done.get(), total)
        // Lanes finish in any order: what is reported only goes up.
        val climbing = Climbing(done.get()) { progress(it, total) }

        val queue = ConcurrentLinkedQueue(todo)
        val memory = ConcurrentHashMap<String, ByteArray>()
        val inMemory = AtomicLong()
        val halt = AtomicReference<Halt?>(null)
        val building = AtomicBoolean(false)
        val nextPartial = AtomicInteger(maxOf(PARTIAL_FROM, done.get() * 3 / 2 + 1))
        coroutineScope {
            repeat(LANES) {
                launch {
                    while (halt.get() == null) {
                        val (name, _) = queue.poll() ?: break
                        job.ensureActive()
                        reader.gate(allowMetered)?.let {
                            halt.compareAndSet(null, Halt.Gate(it))
                            return@launch
                        }
                        try {
                            fetch(name, sizes.getValue(name), memory, inMemory, tooBig)
                        } catch (e: IOException) {
                            halt.compareAndSet(null, Halt.Failed(e))
                            return@launch
                        }
                        val d = done.incrementAndGet()
                        climbing.to(d)
                        // The rows of what has arrived, when it has grown by half since the last time: the whole merge costs as much as all of these together.
                        if (partial != null && d < total && d >= nextPartial.get() && building.compareAndSet(false, true)) {
                            try {
                                val have = names.filter { (n, _) -> memory.containsKey(n) || cache.has(n, sizes.getValue(n)) }.map { it.first }
                                val built = IndexMerge.build(have, { plainOf(it, memory, sizes[it]) }, 0, reader.lostIds, privateFolder, privateMarks) { job.ensureActive() }
                                current = Snapshot(built.rows, memory)
                                partial(built.rows)
                                nextPartial.set(maxOf(d + 1, d * 3 / 2))
                            } catch (_: InterruptedIOException) {
                                halt.compareAndSet(null, Halt.Failed(InterruptedIOException("the reader is closed")))
                                return@launch
                            } finally {
                                building.set(false)
                            }
                        }
                    }
                }
            }
        }
        when (val h = halt.get()) {
            is Halt.Gate -> return stopped(h.why)
            is Halt.Failed -> return failed(h.error) { savedList { job.ensureActive() } }
            null -> Unit
        }

        val built = IndexMerge.build(names.map { it.first }, { plainOf(it, memory, sizes[it]) }, strays, reader.lostIds, privateFolder, privateMarks) { job.ensureActive() }
        val savedAt = now()
        // Only now, with every new segment saved: the listing is remembered (a visit cut short leaves the last whole one, so an offline visit
        // never counts a segment it never fetched as damage), then the copies of names a whole listing no longer has go.
        cache.remember(SegmentCache.Manifest(names, strays, savedAt, cut, tooBigBefore + tooBig))
        if (!cut) cache.retain(sizes)
        current = Snapshot(built.rows, memory)
        log.i(TAG, "visit: ${names.size} segments, ${todo.size} fetched, ${built.stats.unreadable} unreadable, ${built.rows.size} rows, cut $cut")
        return Visit.Done(built.rows, health(built, keyObjectMissing, cut), savedAt, built.stats)
    }

    /** One segment fetched and saved sealed, exactly as it came (damaged or not: the bucket's answer is what is kept, and it is opened at the merge). */
    private fun fetch(name: String, size: Long, memory: MutableMap<String, ByteArray>, inMemory: AtomicLong, tooBig: MutableMap<String, Long>) {
        val bytes = try {
            reader.reads.get(X + name, limit = SegmentCache.MAX_SEGMENT)
        } catch (e: IOException) {
            // The listing said a small object and it sent more than a segment can be: not ours, unreadable, and remembered so it is not fetched on
            // every visit. Any other failure ends the visit.
            if (e is S3Error && e.code == TOO_LARGE && !reader.closed) {
                tooBig[name] = size
                null
            } else {
                throw e
            }
        }
        // A copy that cannot be kept (a full phone) is read from memory this visit, up to [inMemoryMax] in all: past it the segment is not kept at
        // all and counts as one that cannot be read (the list is not whole), never as a list of fewer files.
        if (bytes == null || cache.save(name, bytes)) return
        if (inMemory.addAndGet(bytes.size.toLong()) <= inMemoryMax) {
            memory[name] = bytes
        } else {
            inMemory.addAndGet(-bytes.size.toLong())
            log.w(TAG, "fetch: no room on the phone and the memory for this visit is full, a segment is not kept")
        }
    }

    /**
     * The plaintext of a segment: from memory or from the saved copy (one of [size] bytes when the size is known: a copy of another size is another
     * object), opened with this phone's key; null when it is not there or does not open. A closed reader ends the read.
     */
    private fun plainOf(name: String, memory: Map<String, ByteArray>, size: Long? = null): ByteArray? {
        val sealed = memory[name] ?: cache.read(name)?.takeIf { size == null || it.size.toLong() == size } ?: return null
        val id = CloudIndex.segmentId(name) ?: return null
        return try {
            reader.openSmall(CloudFormat.KIND_INDEX, id, sealed)
        } catch (_: CloudCryptoException) {
            null
        }
    }

    private fun savedList(check: () -> Unit): Saved? {
        val m = cache.manifest() ?: return null
        if (m.savedAtMs == 0L) return null
        val sizes = m.names.toMap()
        val built = IndexMerge.build(m.names.map { it.first }, { plainOf(it, emptyMap(), sizes[it]) }, m.strays, reader.lostIds, privateFolder, privateMarks, check)
        current = Snapshot(built.rows, emptyMap())
        return Saved(built.rows, health(built, false, m.cut), m.savedAtMs)
    }

    /** [cut]: the listing was not read to its end, so the list is not whole (counted as one part that cannot be read). */
    private fun health(built: IndexMerge.Built, keyObjectMissing: Boolean, cut: Boolean) = LibraryHealth(
        unreadable = built.stats.unreadable + (if (cut) 1 else 0), gaps = built.stats.gaps, badLines = built.stats.badLines, lost = built.lost, keyObjectMissing = keyObjectMissing,
    )

    /** A visit that could not go on because of the network rule or the reader. */
    private fun stopped(why: OpenWhy): Visit = when (why) {
        OpenWhy.OFFLINE -> Visit.Offline(savedOrNull())
        OpenWhy.NEEDS_METERED -> Visit.NeedsMetered(cache.bytes(), savedOrNull())
        else -> Visit.Closed
    }

    private fun savedOrNull(): Saved? = try {
        savedList {}
    } catch (_: InterruptedIOException) {
        null
    }

    /** What a failed request means to the screen: the end of the screen, a refusal of the bucket or the consent, or a bucket that did not answer ([unreachable] makes its saved list). */
    private fun failed(e: IOException, unreachable: () -> Saved?): Visit {
        val (why, refused) = CloudReader.reasonOf(e, reader.closed)
        return when (why) {
            OpenWhy.CLOSED -> Visit.Closed
            OpenWhy.REFUSED -> Visit.Refused(checkNotNull(refused))
            else -> Visit.Unreachable(unreachable())
        }
    }

    // ------------------------------------------------------------------------------------------------------------ names, on demand

    /**
     * The entry of [id] with its name and folder, as the merge of the bucket's index has it (its newest write, and the plaintext hash of the latest
     * write that has one), for a screen: null when the list does not name it, and null too when a part that holds it cannot be read now (asked again
     * later, it is read again).
     */
    suspend fun entry(id: String): CloudEntry? = try {
        entryOrThrow(id)
    } catch (_: IOException) {
        null
    }

    /**
     * The entry of [id] for the restore, which deletes a hidden row on "missing": null **only** when the list read last does not name it. When the
     * rows name it but a part that holds its newest write or its hash cannot be read now (its saved copy went with "Clear saved copies", or no longer
     * opens) this throws [IOException], so nothing is decided; a closed reader throws [InterruptedIOException] (the run's stop); no list read yet
     * throws too.
     */
    suspend fun entryOrThrow(id: String): CloudEntry? = withContext(Dispatchers.IO) {
        val snap = current ?: throw IOException("no list of the bucket was read")
        snap.rows.where(id)?.let { readEntry(snap, it) }
    }

    /** The older copies of the file [id] is the newest of, newest first (an edit, a turn, a date or location change gives a file a new id and the old object stays). A copy that cannot be read now is left out. */
    suspend fun olderCopies(id: String): List<CloudEntry> = withContext(Dispatchers.IO) {
        val snap = current ?: return@withContext emptyList()
        val row = snap.rows.indexOf(id)
        if (row < 0) {
            emptyList()
        } else {
            snap.rows.olderWhere(row).mapNotNull {
                try {
                    readEntry(snap, it)
                } catch (_: IOException) {
                    null
                }
            }
        }
    }

    /**
     * The same merge as the whole list, over the segments that hold the winner and the hash, so the same entry comes out. Every one of them must
     * open now and name the id: with one missing, the merge of the rest could hand back an older write, or one without its hash.
     */
    private fun readEntry(snap: Snapshot, at: PackedRows.Where): CloudEntry {
        val entries = listOf(at.seg, at.hashSeg).filter { it >= 0 }.distinct().sorted().flatMap { si ->
            entriesOf(snap, si)[at.id] ?: throw IOException("a part of the list no longer names a file it named")
        }
        return CloudEntry.merge(entries).firstOrNull() ?: throw IOException("a part of the list no longer names a file it named")
    }

    /**
     * The entries of segment [si] of [snap] by id, in the segment's order: from the last few parsed, else opened now. Every segment a row points at
     * opened at the merge, so one that does not open now (its saved copy is gone, or changed) throws, and nothing is kept for it: the next ask reads it again.
     */
    private fun entriesOf(snap: Snapshot, si: Int): Map<String, List<CloudEntry>> {
        synchronized(snap.parsed) { snap.parsed[si] }?.let { return it }
        segmentsParsed++
        val plain = plainOf(snap.rows.segNames[si], snap.memory) ?: throw IOException("a saved part of the list cannot be read now")
        val byId = CloudEntry.parseSegment(plain)?.entries?.groupBy { it.id } ?: throw IOException("a saved part of the list cannot be read now")
        synchronized(snap.parsed) { snap.parsed[si] = byId }
        return byId
    }

    /**
     * What the list read last says each object holds (docs/DEDUP.md section 3): every id with a plaintext hash, the hash of its latest write that has
     * one (the merge [entry] makes), with its size. Each segment a hash came from is opened once; one that cannot be read now leaves its files out (they
     * are then not found as copies, and are uploaded as before). Null before a list was read. Blocking work: run on IO.
     */
    suspend fun contents(): ContentIds? = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        val snap = current ?: return@withContext null
        val bySeg = snap.rows.everyWhere().filter { it.hashSeg >= 0 }.groupBy({ it.hashSeg }, { it.id })
        val out = ContentIds.Builder()
        for ((si, ids) in bySeg.toSortedMap()) {
            job.ensureActive()
            val plain = plainOf(snap.rows.segNames[si], snap.memory) ?: continue
            val byId = CloudEntry.parseSegment(plain)?.entries?.groupBy { it.id } ?: continue
            for (id in ids) {
                val e = byId[id]?.let(CloudEntry::merge)?.firstOrNull() ?: continue
                e.sha256?.let { out.add(it, id, e.size) }
            }
        }
        out.build()
    }

    /** "Clear saved copies": the saved list goes (the bucket is not touched); the next visit reads it again. */
    fun clear() {
        cache.clear()
        current = null
    }

    companion object {
        /** Segments fetched at the same time. */
        const val LANES = 4

        /** Parsed segments kept for name look-ups (see [Snapshot.parsed]). */
        internal const val PARSED_SEGMENTS = 4
        private const val X = "x/"
        private const val LIST_PAGE = 1000

        /**
         * The most segments a list is read with. A backup writes about one per run and 256 entries each (100,000 items: about 400; a run a day for
         * ten years: about 3,700): more is not a list of ours, and the rest is not read (the list is not whole).
         */
        internal const val MAX_SEGMENTS = 10_000

        /**
         * Objects listed at most (segments and strays): twice the most segments, so a provider that serves small pages still lists a bucket of
         * ours whole. More is not a list of ours.
         */
        internal const val MAX_LISTED = 2 * MAX_SEGMENTS

        /** Listing pages read at most: only a listing that never ends (empty pages with new tokens) gets here. */
        internal const val MAX_LIST_PAGES = 1_000

        /** A continuation token longer than this is not one (it is sent back in the next request's address). */
        internal const val MAX_TOKEN = 1024

        /** Segments a full phone could not save, kept in memory for one visit at most: 16 segments of the largest size. */
        const val IN_MEMORY_MAX = 64L * 1024 * 1024
        private const val PARTIAL_FROM = 4
        private const val TOO_LARGE = "TooLarge"
        private const val TAG = "LibraryIndex"
    }
}

/** Reports a count only when it is higher than the last one reported: lanes finish in any order, and a count shown to the user never goes down. */
internal class Climbing(private var last: Int, private val report: (Int) -> Unit) {
    @Synchronized
    fun to(n: Int) {
        if (n > last) {
            last = n
            report(n)
        }
    }
}
