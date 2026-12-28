package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudWhy
import com.markfoundry.gallery.backup.cloud.S3Error
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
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
 * Originals of the bucket, opened by decrypting only what is needed (design section 3.3), over a [CloudReader]: a photo whole (in memory up to
 * [inMemoryMax], else in `cache/cloud-open/<random>/`), a video through a [ChunkSource] whose chunks live in a [ChunkCache]. [sizeOf] is the list's
 * size of an id (null: the list does not name it). Nothing is fetched on mobile data without the per-file tap, nor offline.
 */
class CloudOriginals(
    private val reader: CloudReader,
    /** `cache/cloud-open`. */
    private val openRoot: File,
    private val sizeOf: (String) -> Long?,
    /** The phone's free space now (the cache folder's volume). */
    private val freeBytes: () -> Long,
    private val inMemoryMax: Long = IN_MEMORY_MAX,
    /** How a client reads `o/<id>` (a test hands a maker of its own). */
    private val fetchOf: (BucketReads, String) -> RangeFetch = { reads, id -> RangeFetch { from, to -> reads.getRanged("o/$id", from, to) } },
) : OriginalOpener {

    override suspend fun photo(id: String, allowMetered: Boolean, progress: (done: Long, total: Long) -> Unit): OpenResult = withContext(Dispatchers.IO) {
        val listed = sizeOf(id) ?: return@withContext OpenResult.Failed(OpenWhy.MISSING)
        reader.gate(allowMetered)?.let { return@withContext OpenResult.Failed(it) }
        reader.checkRefusal()?.let { (why, refused) -> return@withContext OpenResult.Failed(why, refused) }
        var dir: File? = null
        try {
            val fetch = fetchOf(reader.reads, id)
            val obj = CloudChunks.head(reader, id, listed, fetch)
            if (obj.size <= inMemoryMax) {
                val out = ByteArray(obj.size.toInt())
                eachWindow(obj, fetch, allowMetered, progress) { index, plain, n -> System.arraycopy(plain, 0, out, (index * CloudChunks.CHUNK).toInt(), n) }
                OpenResult.InMemory(out)
            } else {
                val need = obj.size + ChunkCache.RESERVE_BYTES - freeBytes()
                if (need > 0) return@withContext OpenResult.Failed(OpenWhy.NO_ROOM, needBytes = need)
                val folder = ChunkCache.newFolder(openRoot).also { dir = it; it.mkdirs() }
                val file = File(folder, "original")
                disk { FileOutputStream(file) }.use { out -> eachWindow(obj, fetch, allowMetered, progress) { _, plain, n -> disk { out.write(plain, 0, n) } } }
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
        }
    }

    /** Every window of [obj] in order. The network rule is asked again before each one: a photo opened on Wi-Fi does not go on over mobile data (owner decision 1). */
    private suspend fun eachWindow(obj: ChunkedObject, fetch: RangeFetch, allowMetered: Boolean, progress: (Long, Long) -> Unit, sink: (Long, ByteArray, Int) -> Unit) {
        var done = 0L
        progress(0, obj.size)
        var first = 0L
        while (first < obj.chunkCount) {
            coroutineContext.ensureActive()
            reader.gate(allowMetered)?.let { throw ChunkRefused(it, "the network rule refuses the next window") }
            CloudChunks.window(reader, obj, first, CloudChunks.PHOTO_WINDOW, fetch) { index, plain, n ->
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
        override val uri: String = "$SCHEME://" + CloudKeys.hex(com.markfoundry.gallery.vault.Rng.bytes(8))
        override val source = VideoSource(id, allowMetered)

        override fun close() = source.end()
    }

    /**
     * One video's chunks: its own client (a far seek cancels a window in flight by cancelling that client, then takes a new one), one thread that
     * fetches, and one window ahead of what was read last. The player's loading thread waits in [read]; an interrupt of it ends the wait.
     */
    internal inner class VideoSource(private val id: String, private val allowMetered: Boolean) : ChunkSource {
        @Volatile private var ended = false
        @Volatile private var obj: ChunkedObject? = null
        @Volatile private var cache: ChunkCache? = null
        @Volatile private var reads: BucketReads? = null
        @Volatile private var inFlight: Window? = null
        private val fetcher: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "cloud-video").apply { isDaemon = true } }

        private inner class Window(val first: Long, val last: Long, val client: BucketReads, val future: Future<*>) {
            fun covers(index: Long) = index in first..last
        }

        override fun open(): Long {
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            obj?.let { return it.size }
            val listed = sizeOf(id) ?: throw ChunkSourceException(OpenWhy.MISSING)
            reader.gate(allowMetered)?.let { throw ChunkSourceException(it) }
            val cap = ChunkCache.capFor(freeBytes())
            if (cap < MIN_VIDEO_CACHE) throw ChunkSourceException(OpenWhy.NO_ROOM, needBytes = MIN_VIDEO_CACHE - cap)
            // Outside the lock: the check's requests are not this video's client, and a close must never wait for them.
            reader.checkRefusal()?.let { (why, refused) -> throw ChunkSourceException(why, refused) }
            return head(listed, cap)
        }

        @Synchronized
        private fun head(listed: Long, cap: Long): Long {
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            obj?.let { return it.size }
            val o = try {
                CloudChunks.head(reader, id, listed, fetchOf(client(), id))
            } catch (e: IOException) {
                throw failure(e)
            }
            // Ended while the head was read: no folder is made for it.
            if (ended) throw ChunkSourceException(OpenWhy.CLOSED)
            cache = ChunkCache(openRoot, cap)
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
                val c = cache ?: throw ChunkSourceException(OpenWhy.CLOSED)
                val n = c.read(index, within, buffer, offset, want)
                if (n > 0) {
                    ahead(o, index)
                    return n
                }
                val failed = await(windowFor(o, index)) ?: return@repeat
                // The window failed after the chunk asked for was kept (a damaged chunk later in it): what is good still plays.
                val kept = c.read(index, within, buffer, offset, want)
                if (kept > 0) return kept
                throw failed
            }
            throw ChunkSourceException(OpenWhy.NO_ROOM)
        }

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
            return start(o, index, index)
        }

        /** One window ahead of what was read: the first chunk after [index] (within a window's reach) that is not here starts one, when none is in flight. */
        @Synchronized
        private fun ahead(o: ChunkedObject, index: Long) {
            // On a network the video may not use now, nothing is read ahead (what is asked for says why).
            if (ended || inFlight?.future?.isDone == false || reader.gate(allowMetered) != null) return
            val c = cache ?: return
            val next = (index + 1..minOf(o.chunkCount - 1, index + CloudChunks.VIDEO_WINDOW)).firstOrNull { !c.has(it) } ?: return
            start(o, next, index)
        }

        private fun start(o: ChunkedObject, first: Long, playhead: Long): Window {
            // Asked again before each window: a video opened on Wi-Fi does not go on over mobile data (owner decision 1).
            reader.gate(allowMetered)?.let { throw ChunkSourceException(it) }
            val client = try {
                client()
            } catch (_: InterruptedIOException) {
                throw ChunkSourceException(OpenWhy.CLOSED)
            }
            val c = cache ?: throw ChunkSourceException(OpenWhy.CLOSED)
            val fetch = fetchOf(client, id)
            val future = try {
                fetcher.submit(Callable { CloudChunks.window(reader, o, first, CloudChunks.VIDEO_WINDOW, fetch) { i, plain, n -> disk { c.put(i, plain, n, playhead) } } })
            } catch (_: RejectedExecutionException) {
                // Ended meanwhile: the fetching thread is gone.
                throw ChunkSourceException(OpenWhy.CLOSED)
            }
            val last = minOf(o.chunkCount - 1, first + CloudChunks.VIDEO_WINDOW - 1)
            return Window(first, last, client, future).also { inFlight = it }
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
            return ChunkSourceException(why, refused, needBytes = if (why == OpenWhy.NO_ROOM) (MIN_VIDEO_CACHE + ChunkCache.RESERVE_BYTES - freeBytes()).coerceAtLeast(1) else 0)
        }

        /** The viewer moved on: the connection closes, the fetching thread ends and the decrypted chunks are deleted. */
        fun end() {
            ended = true
            // No lock first: an open may hold it while its head is read, and cancelling the client is what ends that read. The window in flight
            // uses this client too (an abandoned one's was cancelled when it was abandoned); one made after this asks `ended` before it sends.
            reads?.cancel()
            fetcher.shutdownNow()
            // An open that was reading the head has let go by now (its client was cancelled); then the files go, off the caller's thread.
            val c = synchronized(this) { cache } ?: return
            Thread({ c.close() }, "cloud-video-end").apply { isDaemon = true }.start()
        }

        /** What the decrypted chunks of this video weigh on disk now (tests). */
        internal fun cachedBytes(): Long = cache?.bytes() ?: 0L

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

        /** Two windows: what a video needs at least to play here. */
        const val MIN_VIDEO_CACHE = 2L * CloudChunks.VIDEO_WINDOW * CloudChunks.CHUNK
        private const val MAX_FETCHES = 4

        /** A failure of an open, as the screens word it: [ChunkRefused] says its own. */
        internal fun reasonOf(e: Throwable, closed: Boolean): Pair<OpenWhy, CloudWhy?> = when {
            closed -> OpenWhy.CLOSED to null
            e is ChunkRefused -> e.why to null
            else -> CloudReader.reasonOf(e, false)
        }
    }
}
