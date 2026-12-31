package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Originals of the bucket, opened by decrypting only what is needed (design section 3.3, docs/CLOUD_BACKUP.md section 13.9), over a [CloudReader]: a
 * photo whole (in memory up to [inMemoryMax], else in `cache/cloud-open/<random>/`), a video through a [ChunkSource] whose decrypted chunks live **in
 * memory only** (the last [MEMORY_CHUNKS]). [sizeOf] is the list's size of an id (null: the list does not name it).
 *
 * Given a [SealedStore], everything reads **through** it: what the phone keeps sealed opens with no request at all (offline too), only the chunks it
 * does not keep are fetched, and those are kept once their tag passed. The network rule and the repository check are asked before each request, and
 * only then: nothing is fetched on mobile data without the per-file tap, nor offline, and a missing part offline says so at once.
 */
@SealedBucketInternal
class CloudOriginals(
    private val reader: CloudReader,
    /** `cache/cloud-open`: a photo too big for memory only. */
    private val openRoot: File,
    private val sizeOf: (String) -> Long?,
    /** The phone's free space now (the cache folder's volume). */
    private val freeBytes: () -> Long,
    private val inMemoryMax: Long = IN_MEMORY_MAX,
    /** How a client reads `o/<id>` (a test hands a maker of its own). */
    private val fetchOf: (BucketReads, String) -> RangeFetch = { reads, id -> RangeFetch { from, to -> reads.getRanged("o/$id", from, to) } },
    /** The sealed copies this phone keeps; none: every byte comes from the bucket. */
    private val store: SealedStore? = null,
    /** The phone's own files ([PhoneCopies]); none: nothing is on the phone. */
    private val phone: LocalCopies? = null,
) : OriginalOpener {

    /** The saved copy of [id] goes (the item was deleted from the backup and its hold is over). */
    fun forget(id: String) {
        store?.forget(id)
    }

    /** The same file on this phone: its address, with no request (an id's own form only). */
    override suspend fun onPhone(id: String): String? {
        val p = phone ?: return null
        if (CloudKeys.fromHex(id)?.size != CloudFormat.ID_BYTES || id.length != 2 * CloudFormat.ID_BYTES) return null
        return withContext(Dispatchers.IO) { p.uriOf(id) }
    }

    /**
     * [fetchOf] behind the network rule and the repository check, both asked before every request and only then (owner decision 1: a photo opened on
     * Wi-Fi does not go on over mobile data; another backup or a newer format says so, not "damaged").
     */
    private fun guarded(reads: BucketReads, id: String, allowMetered: Boolean): RangeFetch {
        val inner = fetchOf(reads, id)
        return RangeFetch { from, to ->
            reader.gate(allowMetered)?.let { throw ChunkRefused(it, "the network rule refuses a request") }
            reader.checkRefusal()?.let { (why, refused) -> throw ChunkRefused(why, "the repository check refuses", refused) }
            inner.fetch(from, to)
        }
    }

    override suspend fun photo(id: String, allowMetered: Boolean, progress: (done: Long, total: Long) -> Unit): OpenResult = withContext(Dispatchers.IO) {
        val listed = sizeOf(id) ?: return@withContext OpenResult.Failed(OpenWhy.MISSING)
        val lease = store?.open(id)
        var dir: File? = null
        try {
            val fetch = guarded(reader.reads, id, allowMetered)
            val obj = CloudChunks.head(reader, id, listed, fetch, store)
            if (obj.size <= inMemoryMax) {
                val out = ByteArray(obj.size.toInt())
                whole(obj, fetch, progress) { index, plain, n -> System.arraycopy(plain, 0, out, (index * CloudChunks.CHUNK).toInt(), n) }
                OpenResult.InMemory(out)
            } else {
                val need = obj.size + ChunkCache.RESERVE_BYTES - freeBytes()
                if (need > 0) return@withContext OpenResult.Failed(OpenWhy.NO_ROOM, needBytes = need)
                val folder = ChunkCache.newFolder(openRoot).also { dir = it; it.mkdirs() }
                val file = File(folder, "original")
                // Each chunk at its own offset: a second pass under a new head (see whole) writes the same places again.
                disk { RandomAccessFile(file, "rw") }.use { f ->
                    whole(obj, fetch, progress) { index, plain, n ->
                        disk {
                            f.seek(index * CloudChunks.CHUNK)
                            f.write(plain, 0, n)
                        }
                    }
                }
                // A viewer that went away while the last window came in never gets the result: the folder goes here, not at the next app start.
                coroutineContext.ensureActive()
                dir = null
                OpenResult.InCache(file) { folder.deleteRecursively() }
            }
        } catch (e: IOException) {
            val (why, refused) = reasonOf(e, reader.closed)
            OpenResult.Failed(why, refused, needBytes = if (why == OpenWhy.NO_ROOM) (listed + ChunkCache.RESERVE_BYTES - freeBytes()).coerceAtLeast(1) else 0)
        } finally {
            // A photo that did not open whole leaves nothing behind (a cancel too).
            dir?.deleteRecursively()
            lease?.close()
        }
    }

    /**
     * Every window of [obj] in order, through the store. A chunk fetched from the bucket that does not open under a head the phone kept: the head is
     * read again ([CloudChunks.headAgain]), and when the object was made again the whole photo is read once more under the new one.
     */
    private suspend fun whole(obj: ChunkedObject, fetch: RangeFetch, progress: (Long, Long) -> Unit, sink: (Long, ByteArray, Int) -> Unit) {
        try {
            windows(obj, fetch, progress, sink)
        } catch (e: HeadMayBeOld) {
            windows(CloudChunks.headAgain(reader, obj, fetch, store), fetch, progress, sink)
        }
    }

    private suspend fun windows(obj: ChunkedObject, fetch: RangeFetch, progress: (Long, Long) -> Unit, sink: (Long, ByteArray, Int) -> Unit) {
        var done = 0L
        progress(0, obj.size)
        var first = 0L
        while (first < obj.chunkCount) {
            coroutineContext.ensureActive()
            CloudChunks.window(reader, obj, first, CloudChunks.PHOTO_WINDOW, fetch, store) { index, plain, n ->
                sink(index, plain, n)
                done += n
            }
            progress(done, obj.size)
            first += CloudChunks.PHOTO_WINDOW
        }
    }

    override fun video(id: String, allowMetered: Boolean): VideoHandle = CloudVideo(id, allowMetered)

    private inner class CloudVideo(id: String, allowMetered: Boolean) : VideoHandle {
        // A session of its own and no object id: the player may put its source's address in its own error lines.
        override val uri: String = "$SCHEME://" + CloudKeys.hex(com.markfoundry.sealedbucket.backup.cloud.Rng.bytes(8))
        override val source = VideoSource(id, allowMetered)

        override fun close() = source.end()
    }

    /**
     * One video: its own client (a far seek cancels a window in flight by cancelling that client, then takes a new one), one thread that fetches, one
     * window ahead of what was read last, and its decrypted chunks in memory only. What the phone keeps sealed plays with no request; only the parts it
     * does not keep are fetched (and kept). The player's loading thread waits in [read]; an interrupt of it ends the wait.
     */
    internal inner class VideoSource(private val id: String, private val allowMetered: Boolean) : ChunkSource {
        @Volatile private var ended = false
        @Volatile private var obj: ChunkedObject? = null
        @Volatile private var reads: BucketReads? = null
        @Volatile private var inFlight: Window? = null
        private val fetcher: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "cloud-video").apply { isDaemon = true } }

        /** The last [MEMORY_CHUNKS] chunks read or fetched, decrypted; nowhere else. */
        private val memory = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = (size > MEMORY_CHUNKS).also { if (it) eldest?.value?.fill(0) }
        }

        /** While the video is open, the store never lets its object go. */
        private var lease: AutoCloseable? = null
        private val leaseLock = Any()

        private inner class Window(val first: Long, val last: Long, val client: BucketReads, val future: Future<*>) {
            fun covers(index: Long) = index in first..last
        }

        override fun open(): Long {
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            obj?.let { return it.size }
            val listed = sizeOf(id) ?: throw ChunkSourceException(OpenWhy.MISSING)
            lease()
            // A head the phone keeps plays with no request. Else the network rule and the repository check, outside the lock: the check's requests are
            // not this video's client, and a close must never wait for them.
            if (store?.hasHead(id, CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, listed)) != true) {
                reader.gate(allowMetered)?.let { throw ChunkSourceException(it) }
                reader.checkRefusal()?.let { (why, refused) -> throw ChunkSourceException(why, refused) }
            }
            return head(listed)
        }

        /**
         * The store's lease of this video, taken once. The store's lock (held through its first load or a sweep) is waited for outside [leaseLock], so
         * [end], which takes [leaseLock] on the caller's thread (the main one), never waits for the store. A lease that comes after the end is let go.
         */
        private fun lease() {
            val s = store ?: return
            if (synchronized(leaseLock) { lease != null || ended }) return
            val l = s.open(id)
            val extra = synchronized(leaseLock) {
                if (lease == null && !ended) {
                    lease = l
                    null
                } else {
                    l
                }
            }
            extra?.let(::letGo)
        }

        @Synchronized
        private fun head(listed: Long): Long {
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            obj?.let { return it.size }
            val o = try {
                CloudChunks.head(reader, id, listed, guarded(client(), id, allowMetered), store)
            } catch (e: IOException) {
                throw failure(e)
            }
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            obj = o
            return o.size
        }

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            val o = obj ?: run { open(); obj!! }
            if (length == 0) return 0
            if (position >= o.size) return -1
            val index = position / CloudChunks.CHUNK
            val within = (position - index * CloudChunks.CHUNK).toInt()
            val want = minOf(length, o.plainOf(index) - within)
            repeat(MAX_FETCHES) {
                val n = here(o, index, within, buffer, offset, want)
                if (n > 0) {
                    ahead(o, index)
                    return n
                }
                val failed = await(windowFor(o, index)) ?: return@repeat
                // The window failed after the chunk asked for came in (a damaged chunk later in it): what is good still plays.
                val kept = fromMemory(index, within, buffer, offset, want)
                if (kept > 0) return kept
                throw failed
            }
            throw ChunkSourceException(OpenWhy.UNREACHABLE)
        }

        /** Chunk [index] from memory, else from what the phone keeps sealed (opened and checked, no request): bytes copied, or -1. */
        private fun here(o: ChunkedObject, index: Long, within: Int, buffer: ByteArray, offset: Int, want: Int): Int {
            fromMemory(index, within, buffer, offset, want).let { if (it >= 0) return it }
            val s = store ?: return -1
            try {
                if (!CloudChunks.fromStore(reader, o, index, s) { i, plain, n -> remember(i, plain, n) }) return -1
            } catch (_: InterruptedIOException) {
                throw ChunkSourceException(OpenWhy.CLOSED)
            }
            return fromMemory(index, within, buffer, offset, want)
        }

        private fun fromMemory(index: Long, within: Int, buffer: ByteArray, offset: Int, want: Int): Int = synchronized(memory) {
            val chunk = memory[index] ?: return -1
            val n = minOf(want, chunk.size - within)
            if (n <= 0) return 0
            System.arraycopy(chunk, within, buffer, offset, n)
            n
        }

        private fun remember(index: Long, plain: ByteArray, n: Int) {
            beforeRemember?.invoke()
            // Asked under the lock [end] clears under: a window that finishes during the end never leaves a decrypted chunk behind it.
            synchronized(memory) { if (!ended) memory[index] = plain.copyOf(n) }
        }

        /** Tests: runs as a decrypted chunk comes in, before it is put in memory. */
        @Volatile internal var beforeRemember: (() -> Unit)? = null

        private fun forgetMemory() = synchronized(memory) {
            memory.values.forEach { it.fill(0) }
            memory.clear()
        }

        private fun inMemory(index: Long) = synchronized(memory) { index in memory }

        /** The window that brings chunk [index]: the one in flight when it covers it, else a new one (and one in flight elsewhere is abandoned). */
        @Synchronized
        private fun windowFor(o: ChunkedObject, index: Long): Window {
            val current = inFlight
            if (current != null && !current.future.isDone) {
                if (current.covers(index)) return current
                // A seek far from the window in flight: its body cannot be cut short otherwise.
                current.client.cancel()
                if (reads === current.client) reads = null
            }
            return start(o, index)
        }

        /** One window ahead of what was read: the first chunk after [index] (within a window's reach) that is neither in memory nor kept starts one. */
        @Synchronized
        private fun ahead(o: ChunkedObject, index: Long) {
            // On a network the video may not use now, nothing is read ahead (what is asked for says why).
            if (ended || inFlight?.future?.isDone == false || reader.gate(allowMetered) != null) return
            val next = (index + 1..minOf(o.chunkCount - 1, index + CloudChunks.VIDEO_WINDOW)).firstOrNull { !inMemory(it) && store?.has(id, it) != true } ?: return
            start(o, next)
        }

        private fun start(o: ChunkedObject, first: Long): Window {
            // Asked again before each window: a video opened on Wi-Fi does not go on over mobile data (owner decision 1); offline, a part that is not
            // kept says so at once.
            reader.gate(allowMetered)?.let { throw ChunkSourceException(it) }
            val client = try {
                client()
            } catch (_: InterruptedIOException) {
                throw ChunkSourceException(OpenWhy.CLOSED)
            }
            val fetch = guarded(client, id, allowMetered)
            val future = try {
                fetcher.submit(Callable { fetchWindow(o, first, fetch) })
            } catch (_: RejectedExecutionException) {
                // Ended meanwhile: the fetching thread is gone.
                throw ChunkSourceException(OpenWhy.CLOSED)
            }
            val last = minOf(o.chunkCount - 1, first + CloudChunks.VIDEO_WINDOW - 1)
            return Window(first, last, client, future).also { inFlight = it }
        }

        /** On the fetching thread. A head the phone kept that is not the bucket's any more: the new one is read and the window asked again under it. */
        private fun fetchWindow(o: ChunkedObject, first: Long, fetch: RangeFetch) {
            try {
                CloudChunks.window(reader, o, first, CloudChunks.VIDEO_WINDOW, fetch, store, ::remember)
            } catch (e: HeadMayBeOld) {
                val fresh = CloudChunks.headAgain(reader, o, fetch, store)
                synchronized(this) {
                    if (obj === o) obj = fresh
                }
                forgetMemory()
                CloudChunks.window(reader, fresh, first, CloudChunks.VIDEO_WINDOW, fetch, store, ::remember)
            }
        }

        /**
         * Waits for [w]: null when it came in, else why it failed. An interrupt of this thread ends the wait. (Only this thread abandons a window, and
         * never the one it then waits for.)
         */
        private fun await(w: Window): ChunkSourceException? {
            try {
                w.future.get()
                return null
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("the wait for a window was interrupted")
            } catch (e: CancellationException) {
                throw ChunkSourceException(OpenWhy.CLOSED)
            } catch (e: ExecutionException) {
                return failure(e.cause ?: e)
            }
        }

        @Synchronized
        private fun client(): BucketReads = reads ?: reader.newReads { ended }.also { reads = it }

        private fun failure(e: Throwable): ChunkSourceException {
            if (e is ChunkSourceException) return e
            val (why, refused) = reasonOf(e, ended || reader.closed)
            return ChunkSourceException(why, refused)
        }

        /** The viewer moved on: the connection closes, the fetching thread ends, the decrypted chunks are let go and the store may let the object go. */
        fun end() {
            ended = true
            // No lock first: an open may hold it while its head is read, and cancelling the client is what ends that read. The window in flight
            // uses this client too (an abandoned one's was cancelled when it was abandoned); one made after this asks `ended` before it sends.
            reads?.cancel()
            fetcher.shutdownNow()
            forgetMemory()
            // [leaseLock] is never held while the store is waited for ([lease]): this does not block.
            synchronized(leaseLock) { lease.also { lease = null } }?.let(::letGo)
        }

        /** The store's sweep at a lease's close may delete files and waits for the store's lock: off the caller's thread. */
        private fun letGo(l: AutoCloseable) {
            Thread({ l.close() }, "cloud-video-end").apply { isDaemon = true }.start()
        }

        /** What the decrypted chunks of this video weigh in memory now (tests). */
        internal fun memoryBytes(): Long = synchronized(memory) { memory.values.sumOf { it.size.toLong() } }

        /** No window is being fetched now (tests: a close ends the one in flight at once). */
        internal fun fetchIdle(): Boolean = inFlight?.future?.isDone != false
    }

    /** [block], a write to the phone's storage: a failure there is no room (a full disk, a folder that cannot be made), never "Try again". */
    private inline fun <T> disk(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw ChunkRefused(OpenWhy.NO_ROOM, "the phone did not keep it")
    }

    companion object {
        /** A photo up to this size is opened in memory (never on disk). */
        const val IN_MEMORY_MAX = 32L * 1024 * 1024
        const val SCHEME = "cloudvid"

        /** Decrypted chunks a video holds in memory: two windows (8 MiB). */
        const val MEMORY_CHUNKS = 2 * CloudChunks.VIDEO_WINDOW
        private const val MAX_FETCHES = 4

        /** A failure of an open, as the screens word it: [ChunkRefused] says its own. */
        internal fun reasonOf(e: Throwable, closed: Boolean): Pair<OpenWhy, CloudWhy?> = when {
            closed -> OpenWhy.CLOSED to null
            e is ChunkRefused -> e.why to e.refused
            else -> CloudReader.reasonOf(e, false)
        }
    }
}
