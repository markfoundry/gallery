package com.markfoundry.gallery.ml.ocr

import android.content.Context
import android.os.SystemClock
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.perf.LazySession
import com.markfoundry.gallery.perf.OrtTuning
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.SizedPool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The OCR models for this process: opened on the first use, shared by the viewer and the indexing pass, closed
 * [OcrTuning.SESSION_KEEP_MS] after the last use, and let go of early when memory is short or the pass that holds them has
 * been paused a long time ([releaseIfIdle]; a [LazySession], docs/EFFICIENCY.md). Each photo is one lock, so the viewer waits at most for the photo the pass
 * is reading. The files are the ones the user downloaded (`ModelCatalog.OCR`), read through the model store's seam
 * ([OcrModelSource], nothing bundled) and checked against their pinned checksums before they are loaded. Without them every
 * call is a [ModelLoadException].
 *
 * A plain lock, not a coroutine one: both callers do blocking work (the pass is a blocking loop, the viewer's read is moved to
 * a worker thread by [use]), and a `runBlocking` inside the pass's coroutine recursed until the stack was full.
 */
class OcrService(private val app: Context) : AutoCloseable {
    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val closes = AtomicLong(0)

    /** The two models, opened by whoever needs them first (a pass does it on the scan thread, so ONNX's pool is at background priority). */
    private val session = LazySession(OcrTuning.SESSION_KEEP_MS, SystemClock::elapsedRealtime, OcrTuning.SESSION_MIN_OPEN_MS) { Counted(open(), closes) }
    private var release: Job? = null

    /** How many times the models have been closed (idle, a pause, a trim, the end of a deferred pass): a pass compares it to know a failed read had to reopen them. */
    fun closeCount(): Long = closes.get()

    init {
        // One service per process, so one registration. Closes the models when memory is short (never within a minute of opening).
        // Android calls this on the main thread, and closing takes the session's lock, which a model load holds for about a second:
        // the close goes to a background thread.
        Perf.onShortage { scope.launch { session.closeIfIdle(0) } }
        Perf.onShortage(detInputs::clear)
    }

    /** Counts uses, so an idle timer that fires after a later use knows it is stale. */
    private var uses = 0L

    private val files by lazy {
        OcrModelSource(ModelCatalog.OCR, BundledOrDownloaded(ModelRuntime.get(app).store) { null })
    }

    /** Whether the downloaded models are on this phone and are the pinned files. */
    fun available(): Boolean = files.available()

    /**
     * Runs [block] with the engine on the calling thread, opening the models first when they are closed. One caller at a
     * time (the others wait on the lock). The engine closes itself after the idle time; a caller that finds the models cannot
     * load gets a [ModelLoadException].
     */
    fun <T> useBlocking(block: (TextRecognizer) -> T): T = lock.withLock {
        try {
            session.use(block)
        } finally {
            scheduleClose(++uses)
        }
    }

    /** A pass that has been paused for a long time, or a phone short of memory: close the models if nothing is reading (they open again on the next photo). */
    fun releaseIfIdle() {
        session.closeIfIdle(0)
    }

    /** A pass that was told to leave the phone alone has no use for the models: closed now, or the moment a read in progress (the viewer's) ends. */
    fun closeNow() {
        session.closeNow()
    }

    /** [useBlocking] on a background thread, for the viewer. A swipe cancels the wait, not the read in progress (the read checks its own flag). */
    suspend fun <T> use(block: (TextRecognizer) -> T): T = withContext(Dispatchers.IO) { useBlocking(block) }

    /**
     * A [TextRecognizer] for blocking callers (the indexing pass): each photo takes the lock for itself, so the viewer is never
     * kept waiting for more than the photo being read. Closing it does nothing; the models close on idle.
     */
    fun blocking(): TextRecognizer = object : TextRecognizer {
        override fun recognize(image: ArgbImage, cancelled: () -> Boolean): OcrResult? = useBlocking { it.recognize(image, cancelled) }

        override fun close() = Unit
    }

    private fun scheduleClose(use: Long) {
        release?.cancel()
        release = scope.launch {
            delay(OcrTuning.SESSION_KEEP_MS)
            // Only when nothing has used the models since this timer was set.
            lock.withLock { if (uses == use) closeEngine() }
        }
    }

    private fun open(): OcrEngine {
        val detector = files.bytes(OcrFiles.DETECTOR)
        val recognizerBytes = files.bytes(OcrFiles.RECOGNIZER)
        val character = OnnxMetadata.read(recognizerBytes)["character"] ?: throw ModelLoadException("OCR: the recognizer carries no dictionary")
        val alphabet = CtcAlphabet.fromCharacters(character)
        val det = OrtOcrRunner.create(detector, OrtTuning.BACKGROUND_THREADS)
        val rec = try {
            OrtOcrRunner.create(recognizerBytes, OrtTuning.BACKGROUND_THREADS)
        } catch (e: Exception) {
            det.close()
            throw e
        }
        Log.i(TAG, "open: models loaded (${alphabet.size} classes)")
        return OcrEngine(det, rec, alphabet, detInputs = detInputs)
    }

    private fun closeEngine() {
        session.closeNow()
        release = null
    }

    override fun close() {
        scope.launch { lock.withLock { closeEngine() } }
    }

    /** The engine, counting its own close. */
    private class Counted(private val engine: OcrEngine, private val closes: AtomicLong) : TextRecognizer {
        override fun recognize(image: ArgbImage, cancelled: () -> Boolean): OcrResult? = engine.recognize(image, cancelled)

        override fun close() {
            engine.close()
            closes.incrementAndGet()
        }
    }

    private companion object {
        const val TAG = "LiveText"

        /**
         * The detector's input floats (about 11 MB for a photo shrunk to 960 px; a camera roll has only a few sizes), reused
         * instead of becoming garbage after every photo. One pool for the process, emptied on a memory trim.
         */
        val detInputs = SizedPool<FloatArray>(maxKept = 2, maxBytes = 16L shl 20, bytesPer = 4, create = { FloatArray(it) }, size = { it.size })
    }
}
