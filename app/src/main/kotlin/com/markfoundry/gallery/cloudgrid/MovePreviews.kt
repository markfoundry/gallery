package com.markfoundry.gallery.cloudgrid

import android.content.Context
import com.markfoundry.gallery.ui.cloudgrid.CloudGridSession
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbResult
import java.io.Closeable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** How one preview ended. */
enum class PreviewEnd {
    /** Fetched and checked (and kept, when the thumbnail store had room for it). */
    KEPT,

    /** The bucket has no usable preview of it (a file no thumbnail could be made of): not a sign of trouble. */
    NONE,

    /** The bucket could not be asked now. */
    DOWN,
}

/** One sitting of keeping previews: a session of the bucket in use, closed after. */
interface PreviewSource : Closeable {
    suspend fun keep(objectId: String): PreviewEnd
}

/**
 * Keeps the preview of each photo that was moved off the phone (docs/CLOUD_GRID.md): its thumbnail object is fetched once, checked,
 * and kept sealed in the cloud library's thumbnail store (`cache/cloud-thumbs`), where the Photos grid's tile opens it with no request.
 * On Wi-Fi only (never on mobile data, whatever the backup allows).
 *
 * **Best effort, and nothing waits for it.** It runs as a pass of its own ([PreviewPasses], asked for by [PreviewKeeper]), [AT_ONCE] previews at a time, for at most
 * [limitMs] in all: at the limit, and when the pass is cancelled from outside (Stop using, another bucket), the session is **closed
 * first**, which ends a request a thread is blocked in, and only then are the fetches waited for. No new fetch starts once [MAX_DOWN]
 * photos could not be asked for (a bucket that is down is not asked for every photo; the fetches already out may add to that count). A
 * photo with no preview in the bucket is passed over. The thumbnail store keeps nothing while the phone has under [MIN_FREE_BYTES] free
 * ([room], asked before each fetch), which is the usual case for a move made because the phone is full, and it may drop a preview again
 * under its own cap. A photo whose preview is not kept is an empty tile with its cloud mark until the Cloud library shows it. [onKept]
 * is told every [TELL_EVERY] previews and at the end of a pass that kept one, so the tiles on screen ask again. [warn] gets counts and a
 * class name only.
 */
class MovePreviews(
    private val open: () -> PreviewSource?,
    private val warn: (String) -> Unit = {},
    private val room: () -> Boolean = { true },
    private val limitMs: Long = LIMIT_MS,
    private val atOnce: Int = AT_ONCE,
    private val onKept: () -> Unit = {},
    /** Told each photo the bucket has no usable preview of, so it is not asked for again and again. */
    private val onNone: (String) -> Unit = {},
    /** The phone is on Wi-Fi now: asked before each fetch, so a pass ends when the network changes to mobile data under it. */
    // Not Wi-Fi unless the caller says so: a caller that forgets to pass it fetches nothing.
    private val unmetered: () -> Boolean = { false },
) {
    /** How many of [objectIds] were fetched and checked. */
    suspend fun keep(objectIds: Collection<String>): Int {
        if (objectIds.isEmpty()) return 0
        if (!room()) {
            warn("keep: no room on this phone to keep ${objectIds.size} previews")
            return 0
        }
        val kept = AtomicInteger()
        try {
            val source = open() ?: return 0
            val closed = AtomicBoolean()
            val close = { if (closed.compareAndSet(false, true)) source.close() }
            val late = AtomicBoolean()
            try {
                val down = AtomicInteger()
                val left = ConcurrentLinkedQueue(objectIds)
                coroutineScope {
                    val work = launch(start = CoroutineStart.LAZY) {
                        repeat(atOnce) {
                            launch {
                                while (isActive && !closed.get() && down.get() < MAX_DOWN && room() && unmetered()) {
                                    val id = left.poll() ?: break
                                    when (source.keep(id)) {
                                        PreviewEnd.KEPT -> if (!closed.get() && kept.incrementAndGet() % TELL_EVERY == 0) onKept()
                                        PreviewEnd.NONE -> onNone(id)
                                        PreviewEnd.DOWN -> down.incrementAndGet()
                                    }
                                }
                            }
                        }
                    }
                    // The limit and a cancel from outside both end here: the session is closed before anything waits for a fetch, since a
                    // fetch is a blocking read that no cancel reaches.
                    val watch = launch {
                        try {
                            delay(limitMs)
                            late.set(true)
                        } finally {
                            close()
                            work.cancel()
                        }
                    }
                    work.join()
                    watch.cancel()
                }
            } finally {
                close()
            }
            if (late.get()) warn("keep: left at the time limit")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warn("keep: the previews could not be kept, ${e.javaClass.simpleName}")
        }
        if (kept.get() > 0) onKept()
        if (kept.get() < objectIds.size) warn("keep: ${kept.get()} of ${objectIds.size} previews kept")
        return kept.get()
    }

    companion object {
        const val MAX_DOWN = 3
        const val AT_ONCE = 4

        /** The tiles on screen are told to ask again every this many previews. */
        const val TELL_EVERY = 24

        /** All the time one pass may take. */
        const val LIMIT_MS = 3L * 60 * 1000

        /** The thumbnail store's own floor (the package's `ThumbStore.MIN_FREE_BYTES`, which a host app cannot name): 1 GB. */
        const val MIN_FREE_BYTES = 1024L * 1024 * 1024

        /** What the thumbnail store answered, as an end: only a bucket that could not be asked counts against the pass. */
        fun endOf(result: ThumbResult): PreviewEnd = when (result) {
            is ThumbResult.Jpeg -> PreviewEnd.KEPT
            is ThumbResult.Unavailable -> PreviewEnd.DOWN
            else -> PreviewEnd.NONE
        }

        /**
         * Over a visit of the bucket in use that is online and has no phone library ([CloudGridSession.previewVisitOf]: opening it reads
         * neither MediaStore nor the ledger); its session ends with the pass.
         */
        fun phone(context: Context, warn: (String) -> Unit, onNone: (String) -> Unit = {}, unmetered: () -> Boolean = { false }): MovePreviews {
            val app = context.applicationContext
            return MovePreviews({
                val visit = CloudGridSession.previewVisitOf(app)
                visit.screenStarted()
                object : PreviewSource {
                    override suspend fun keep(objectId: String): PreviewEnd = endOf(visit.thumbs.jpeg(objectId, allowMetered = false))

                    override fun close() {
                        visit.screenStopped()
                        visit.end()
                    }
                }
            }, warn, room = { app.cacheDir.usableSpace >= MIN_FREE_BYTES }, onKept = CloudGridSession::previewsKept, onNone = onNone, unmetered = unmetered)
        }
    }
}

/**
 * The passes of [MovePreviews] on this phone: **one at a time** (a second move's waits for the first, so two never share the store's
 * first-use cleanup or double the requests), on a scope of their own, so a move never waits for one. [stop] ends them for a bucket
 * that is being left.
 */
class PreviewPasses(private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO), private val waitMs: Long = STOP_WAIT_MS) {
    private val one = Mutex()
    private val jobs = HashSet<Job>()

    /** Starts (or queues) a pass over [objectIds] with what [make] gives then. Returns at once. */
    fun start(objectIds: List<String>, make: () -> MovePreviews): Job = run { make().keep(objectIds) }

    /** [pass] as a pass: after the ones before it, cancelled by [stop]. Returns at once. */
    fun run(pass: suspend () -> Unit): Job {
        val job = scope.launch(start = CoroutineStart.LAZY) { one.withLock { pass() } }
        synchronized(jobs) { jobs += job }
        job.invokeOnCompletion { synchronized(jobs) { jobs -= job } }
        job.start()
        return job
    }

    /**
     * Stop using, or another bucket: every pass is cancelled, which closes its session at once (no further request, the keys wiped), and
     * waited for, so none writes a preview after this returns. Called before that bucket's caches go. Blocking, for at most [waitMs].
     */
    fun stop() {
        val running = synchronized(jobs) { jobs.toList() }
        if (running.isEmpty()) return
        running.forEach { it.cancel() }
        runBlocking { withTimeoutOrNull(waitMs) { running.joinAll() } }
    }

    companion object {
        const val STOP_WAIT_MS = 10_000L

        /** The phone's. */
        val phone = PreviewPasses()
    }
}
