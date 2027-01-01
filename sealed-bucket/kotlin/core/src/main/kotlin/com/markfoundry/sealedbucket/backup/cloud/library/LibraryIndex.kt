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
import com.markfoundry.sealedbucket.backup.cloud.Tombstone
import com.markfoundry.sealedbucket.backup.cloud.Utf8
import com.markfoundry.sealedbucket.backup.cloud.contentRangeIs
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
 * **The list is then set beside the bucket's own objects** ([checkObjects], after a visit, never before its rows are out): a file whose object is
 * in the bucket and whose entry is in no segment (a run that was killed before it stored one, a segment that is gone) is shown from the object's
 * own record, and the list is called complete only once every object has been compared.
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
    /** Records of unnamed objects read from the bucket in one [checkObjects] at most; the rest are counted as not shown, and the next one goes on. */
    private val headsAtMost: Int = MAX_HEADS,
) {
    /** The list as saved on this phone, with the time it was last checked against the bucket. */
    class Saved(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long)

    /** How a visit ended. */
    sealed interface Visit {
        /** The list of the bucket, checked now. */
        class Done(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long, val stats: IndexStats) : Visit

        /** No network: the saved list, when there is one. Nothing was asked of the bucket. */
        class Offline(val saved: Saved?) : Visit

        /** On mobile data and not allowed: nothing was asked. [estimateBytes] is about what the visit weighs: what is saved of the list, and the listing of the bucket's objects for a list of that many files (0 when nothing is saved). */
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
    private class Snapshot(val rows: PackedRows, val memory: Map<String, ByteArray>, /** The entries no segment holds ([IndexMerge.UNLISTED]), by id. */ val extra: Map<String, List<CloudEntry>> = emptyMap()) {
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

    /** What the last whole read of the list was made of: what [checkObjects] sets beside the bucket's objects, and merges again with what it finds. */
    private class Listed(val names: List<String>, val sizes: Map<String, Long>, val memory: Map<String, ByteArray>, val strays: Int, val cut: Boolean, val keyObjectMissing: Boolean, val built: IndexMerge.Built, val savedAtMs: Long)

    @Volatile private var listed: Listed? = null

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
                // More names than asked for, or more said to follow with no token to ask for them: the listing was not read to its end.
                if (page.objects.size > LIST_PAGE || page.unfinished) cut = true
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
        fetched = todo.sumOf { it.second }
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
        cache.remember(SegmentCache.Manifest(names, strays, savedAt, cut, tooBigBefore + tooBig, cache.manifest()?.unlistedAtMs ?: 0))
        if (!cut) cache.retain(sizes)
        current = Snapshot(built.rows, memory)
        listed = Listed(names.map { it.first }, sizes, memory, strays, cut, keyObjectMissing, built, savedAt)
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
        val built = IndexMerge.build(m.names.map { it.first }, { plainOf(it, emptyMap(), sizes[it]) }, m.strays, reader.lostIds, privateFolder, privateMarks, check = check)
        current = Snapshot(built.rows, emptyMap())
        return Saved(built.rows, health(built, false, m.cut), m.savedAtMs)
    }

    // ------------------------------------------------------------------------------------------------------------ the bucket's own objects

    /** How [checkObjects] ended: the rows (with the files it found, when it found any) and what the list can say now. */
    class Checked(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long)

    /**
     * Sets the list read by the last [visit] beside the bucket's own objects: `o/` is listed (a page of 1,000 names a request), and each object that no
     * entry names gets its entry from **its own record**, the first 2,088 bytes of the object (the saved copy when this phone has one, else one ranged
     * read, [LANES] at a time), opened with this phone's key and marked rebuilt, so a full entry of the same id always beats it. The rows are merged
     * again with them, by the same rules. **Nothing is written to the bucket**: the next backup run writes those entries into the list
     * ([SegmentCache.Manifest.unlistedAtMs] makes its check due).
     *
     * The answer's [LibraryHealth.objects] is [ObjectsCheck.CHECKED] only when the listing was read to its end; a listing or a read that failed part
     * way, or a network rule, gives [ObjectsCheck.PARTIAL] with what was found so far, **never a complete list**. An object that does not open
     * under this phone's key, or that is not the length its record says, is left alone (not ours, or damaged), as the backup's own check leaves it.
     * At most [headsAtMost] records are read from the bucket in one call; more are counted in [LibraryHealth.hidden], and the next call goes on from the saved ones.
     * [progress] gets (records read, records to read), on a background thread. Null: no visit completed yet, or the reader was closed.
     */
    suspend fun checkObjects(allowMetered: Boolean, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): Checked? = withContext(Dispatchers.IO) {
        try {
            compare(allowMetered, progress)
        } catch (_: InterruptedIOException) {
            null
        }
    }

    private suspend fun compare(allowMetered: Boolean, progress: (Int, Int) -> Unit): Checked? {
        val job = currentCoroutineContext().job
        val last = listed ?: return null
        if (reader.closed) return null
        if (reader.gate(allowMetered) != null) return checked(last, emptyList(), ObjectsCheck.PARTIAL, 0)

        // The listing of o/, bounded as the listing of x/ is. Only the names no entry has are kept, up to MAX_UNLISTED; more are counted.
        val unnamed = ArrayList<Pair<String, Long>>()
        var uncounted = 0
        // Objects of ids a tombstone names, while a part of the list could not be read: that part may hold the entry that put the file back.
        var undecided = 0
        val listWhole = wholeRead(last)
        var whole = true
        val raw = ByteArray(CloudFormat.ID_BYTES)
        try {
            var token: String? = null
            val tokens = HashSet<String>()
            var pages = 0
            do {
                job.ensureActive()
                val page = reader.reads.list(O, LIST_PAGE, token)
                if (page.objects.size > LIST_PAGE || page.unfinished) whole = false
                for (k in 0 until minOf(page.objects.size, LIST_PAGE)) {
                    val o = page.objects[k]
                    val name = o.key.removePrefix(O)
                    // A stray (no id for a name) and an object too short to be an original are not files of ours: left alone, as the backup's check leaves them.
                    // Nor is an object of an id deleted from the backup "unnamed": a tombstone names it, and it is never shown again from its own record.
                    // With a list that was not read whole the tombstone may not be the last word on it: the object is counted as not shown, never as deleted.
                    if (PackedRows.parseId(name, raw) == null || o.size < CloudChunks.HEAD || last.built.rows.holds(raw)) continue
                    if (name in last.built.deleted) {
                        if (!listWhole) undecided++
                        continue
                    }
                    if (unnamed.size < MAX_UNLISTED) unnamed += name to o.size else uncounted++
                }
                token = page.next
                if (token != null && (token.length > MAX_TOKEN || ++pages >= MAX_OBJECT_PAGES || !tokens.add(token))) {
                    whole = false
                    token = null
                }
            } while (token != null)
        } catch (e: IOException) {
            if (CloudReader.reasonOf(e, reader.closed).first == OpenWhy.CLOSED) return null
            log.w(TAG, "checkObjects: the listing of the objects stopped part way, ${unnamed.size + uncounted} unnamed so far")
            // What was seen unnamed before it stopped is enough for the backup's own check to be due.
            if (unnamed.size + uncounted > 0) cache.noteUnlisted(now())
            return checked(last, emptyList(), ObjectsCheck.PARTIAL, unnamed.size + uncounted + undecided, more = true)
        }

        // Their records: the saved ones first (no request), then the bucket's, a bounded number a visit.
        val found = ConcurrentLinkedQueue<CloudEntry>()
        val notOurs = AtomicInteger()
        val toFetch = ArrayList<Pair<String, Long>>()
        for ((name, length) in unnamed) {
            val kept = cache.head(name)
            val entry = kept?.let { recordOf(name, length, it) }
            if (entry != null) found += entry else toFetch += name to length
        }
        val batch = toFetch.take(headsAtMost)
        val total = batch.size
        val done = AtomicInteger()
        val failed = AtomicBoolean(false)
        val kept = AtomicInteger()
        if (total > 0) progress(0, total)
        val climbing = Climbing(0) { progress(it, total) }
        val queue = ConcurrentLinkedQueue(batch)
        coroutineScope {
            repeat(LANES) {
                launch {
                    while (!failed.get()) {
                        val (name, length) = queue.poll() ?: break
                        job.ensureActive()
                        if (reader.gate(allowMetered) != null) {
                            failed.set(true)
                            return@launch
                        }
                        try {
                            val head = fetchHead(name, length)
                            val entry = head?.let { recordOf(name, length, it) }
                            if (entry != null) {
                                found += entry
                                if (cache.saveHead(name, head)) kept.incrementAndGet()
                            } else {
                                notOurs.incrementAndGet()
                            }
                        } catch (e: IOException) {
                            if (CloudReader.reasonOf(e, reader.closed).first == OpenWhy.CLOSED) throw InterruptedIOException("the reader is closed")
                            failed.set(true)
                            return@launch
                        }
                        climbing.to(done.incrementAndGet())
                    }
                }
            }
        }
        if (reader.closed) return null
        val left = toFetch.size - done.get()
        val unshown = left + uncounted
        val hidden = unshown + undecided
        // Another look shows more only when a read failed, or when this one kept records the next need not read again. Past the names one look
        // keeps, or on a phone that keeps no record, it would read the same ones: the backup's check is what adds those.
        val more = left > 0 && (failed.get() || kept.get() > 0)
        if (whole && !failed.get()) cache.retainHeads(unnamed.mapTo(HashSet()) { it.first })
        // The backup's own check writes these entries into the list: due at its next run while any is left.
        // (An object of a deleted id is not one of them: the check never makes an entry for it.)
        cache.noteUnlisted(if (found.isNotEmpty() || unshown > 0) now() else 0)
        log.i(TAG, "checkObjects: ${found.size} shown from their own records, $hidden not shown, ${notOurs.get()} left alone, whole ${whole && !failed.get()}")
        return checked(last, found.toList(), if (whole && !failed.get()) ObjectsCheck.CHECKED else ObjectsCheck.PARTIAL, hidden, more) { job.ensureActive() }
    }

    /** The first [CloudChunks.HEAD] bytes of `o/<name>`, whose listed length is [length]; null when the object is gone since the listing or is another length than it says. An answer that is not the range asked (a 200, another range, another byte count) is a read that failed, as it is for a chunk. */
    private fun fetchHead(name: String, length: Long): ByteArray? {
        val answer = try {
            reader.reads.getRanged(O + name, 0, CloudChunks.HEAD - 1L)
        } catch (e: S3Error) {
            // Only the bucket's own word that the key is not there is an object that went since the listing. Any other 404 (a proxy's, a gateway's) is a read that failed.
            if (e.status == 404 && e.code == "NoSuchKey") return null
            throw e
        }
        try {
            CloudChunks.check(answer, 0, CloudChunks.HEAD - 1L, length)
        } catch (e: ChunkRefused) {
            // Another length than the listing says is this object's damage (left alone). Any other answer says nothing of the object: the read failed.
            if (e.why == OpenWhy.DAMAGED) return null
            throw e
        }
        return answer.bytes
    }

    /**
     * The entry [head] holds for the object `o/<name>` of [length] bytes, marked rebuilt: its block must open under this phone's key, name this id and
     * say the size that makes this length. Null for anything else (not ours, damaged, a record of another object).
     */
    private fun recordOf(name: String, length: Long, head: ByteArray): CloudEntry? {
        val id = PackedRows.parseId(name) ?: return null
        if (head.size != CloudChunks.HEAD) return null
        val json = try {
            reader.withMaster { CloudFormat.openMeta(it, id, head) }
        } catch (_: CloudCryptoException) {
            return null
        }
        val entry = Utf8.strict(json)?.let(CloudEntry::fromJson) ?: return null
        if (entry.id != name || CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, entry.size) != length) return null
        return entry.copy(rebuilt = true, sha256 = null)
    }

    /** The rows merged again with [extra] (when there is any) and the health of the list after a look at the objects that ended as [objects]. */
    private fun checked(last: Listed, extra: List<CloudEntry>, objects: ObjectsCheck, hidden: Int, more: Boolean = false, check: () -> Unit = {}): Checked {
        val built = if (extra.isEmpty()) {
            last.built
        } else {
            // In the order of their ids, so the rows do not depend on the order the lanes finished in.
            val sorted = extra.sortedBy { it.id }
            IndexMerge.build(last.names, { plainOf(it, last.memory, last.sizes[it]) }, last.strays, reader.lostIds, privateFolder, privateMarks, sorted, check).also {
                current = Snapshot(it.rows, last.memory, sorted.groupBy { e -> e.id })
            }
        }
        val shown = extra.count { built.rows.indexOf(it.id) >= 0 }
        // The objects were set against the visit's rows. A part of the list that was read then and cannot be read again now (its saved copy is gone:
        // another reader's listing dropped it, or the disk failed) takes its files out of these rows, and the look counted them as named.
        // Told by the files themselves, never by counts: one part lost while another became readable leaves the counts as they were.
        val lost = built !== last.built && !built.rows.holdsAll(last.built.rows)
        if (lost) log.w(TAG, "checked: a part of the list read in the visit could not be read again")
        val h = health(built, last.keyObjectMissing, last.cut)
        return Checked(built.rows, h.copy(objects = if (lost) ObjectsCheck.PARTIAL else objects, unlisted = shown, hidden = hidden, moreToRead = more), last.savedAtMs)
    }

    /** [cut]: the listing was not read to its end, so the list is not whole (counted as one part that cannot be read). */
    private fun health(built: IndexMerge.Built, keyObjectMissing: Boolean, cut: Boolean) = LibraryHealth(
        unreadable = built.stats.unreadable + (if (cut) 1 else 0), gaps = built.stats.gaps, badLines = built.stats.badLines, lost = built.lost, keyObjectMissing = keyObjectMissing,
        damagedDeletes = built.stats.damagedTombstones,
    )

    /** A visit that could not go on because of the network rule or the reader. */
    private fun stopped(why: OpenWhy): Visit = when (why) {
        OpenWhy.OFFLINE -> Visit.Offline(savedOrNull())
        OpenWhy.NEEDS_METERED -> savedOrNull().let { Visit.NeedsMetered(cache.bytes() + lookBytes(it?.rows?.entryCount ?: 0), it) }
        else -> Visit.Closed
    }

    /** About what the look at the bucket's objects weighs for a list of [entries]: one listing page for every [LIST_PAGE] objects. The records of unnamed objects (about 2 KB each) are not known before it and not counted. */
    private fun lookBytes(entries: Int): Long = (entries + LIST_PAGE - 1L) / LIST_PAGE * LIST_PAGE_BYTES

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

    /**
     * The older copies of the file [id] is the newest of, newest first: the same folder, name and bytes written under another id (a file whose time
     * changed and was sent again). An edit has other bytes and is a row of its own. A copy that cannot be read now is left out.
     */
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
        if (snap.rows.segNames[si] == IndexMerge.UNLISTED) return snap.extra
        synchronized(snap.parsed) { snap.parsed[si] }?.let { return it }
        segmentsParsed++
        val plain = plainOf(snap.rows.segNames[si], snap.memory) ?: throw IOException("a saved part of the list cannot be read now")
        val byId = CloudEntry.parseSegment(plain)?.entries?.groupBy { it.id } ?: throw IOException("a saved part of the list cannot be read now")
        synchronized(snap.parsed) { snap.parsed[si] = byId }
        return byId
    }

    /**
     * What the list read last says each object holds (spec/DEDUP.md section 3): every id with a plaintext hash, the hash of its latest write that has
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
                // An entry made again from a block is never a holder a file is skipped against, with a hash or without ([BucketBackupTarget.holderOf]).
                if (!e.rebuilt) e.sha256?.let { out.add(it, id, e.size) }
            }
        }
        // What the list has no hash for (rebuilt from an object's block, or found again after a lost ledger): a run may read such an object back.
        for ((id, size) in snap.rows.unhashed()) out.addUnhashed(id, size)
        out.build()
    }

    /** The ids the list read last says were deleted from the backup, each with the tombstone that decides it; null before a whole read. */
    fun deleted(): Map<String, Tombstone>? = listed?.built?.deleted

    /**
     * Whether the list read last is **all of the bucket's list**: the listing was read to its end and every segment it names was opened. A listing cut
     * short, or a segment that was not kept, not there or does not open, may hide a deletion; null before a visit finished.
     */
    fun readWhole(): Boolean? = listed?.let(::wholeRead)

    private fun wholeRead(l: Listed): Boolean = !l.cut && l.built.stats.unreadable == 0

    /** The list read last counted a line of a later format or a deletion that could not be read. */
    fun format2Lines(): Boolean = listed?.built?.stats?.let { it.newer > 0 || it.damagedTombstones > 0 } == true

    /** The bytes the last visit asked the bucket for (the sizes of the segments it had no saved copy of): what a visit on mobile data cost at most. */
    fun fetchedBytes(): Long = fetched

    @Volatile private var fetched = 0L

    /** The names of the segments the list read last was merged from; null before a whole read. */
    fun segmentNames(): Set<String>? = listed?.names?.toSet()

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
        private const val O = "o/"

        /** Unnamed objects whose names one look keeps (their records are read, [MAX_HEADS] a look); more are only counted. */
        internal const val MAX_UNLISTED = 20_000

        /** Records of unnamed objects read from the bucket in one look: 2,000 small ranged reads (about 4 MB). */
        const val MAX_HEADS = 2_000

        /** Pages of `o/` read at most (a million objects): a listing that goes on past it is not read to its end, and the look is not whole. */
        internal const val MAX_OBJECT_PAGES = 1_000
        private const val LIST_PAGE = 1000

        /** About what one listing page of [LIST_PAGE] objects weighs on the wire. */
        private const val LIST_PAGE_BYTES = 300_000L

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
