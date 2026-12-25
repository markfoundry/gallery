package com.markfoundry.gallery.ml.ocr

import android.content.Context
import android.util.Log
import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelFiles
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ModelRuntime
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The OCR models for this process: opened on the first use, shared by the viewer and the indexing pass, closed
 * [OcrTuning.SESSION_KEEP_MS] after the last use. Each photo is one lock, so the viewer waits at most for the photo the pass
 * is reading. The files come through the model store's seam ([OcrModelSource]): a downloaded copy first, else the one inside
 * the app; either way they are checked against their pinned checksums before they are loaded.
 *
 * A plain lock, not a coroutine one: both callers do blocking work (the pass is a blocking loop, the viewer's read is moved to
 * a worker thread by [use]), and a `runBlocking` inside the pass's coroutine recursed until the stack was full.
 */
class OcrService(private val app: Context) : AutoCloseable {
    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var engine: OcrEngine? = null
    private var release: Job? = null

    /** Counts uses, so an idle timer that fires after a later use knows it is stale. */
    private var uses = 0L

    private val files by lazy {
        OcrModelSource(ModelCatalog.OCR, BundledOrDownloaded(ModelRuntime.get(app).store) { name -> bundled(name) })
    }

    /** Whether the models can be read and are the pinned files (they always are in a build that passed its tests; a damaged install is not). */
    fun available(): Boolean = files.available()

    /**
     * Runs [block] with the engine on the calling thread, opening the models first when they are closed. One caller at a
     * time (the others wait on the lock). The engine closes itself after the idle time; a caller that finds the models cannot
     * load gets a [ModelLoadException].
     */
    fun <T> useBlocking(block: (TextRecognizer) -> T): T = lock.withLock {
        try {
            val e = engine ?: open().also { engine = it }
            block(e)
        } finally {
            scheduleClose(++uses)
        }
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
        val det = OrtOcrRunner.create(detector)
        val rec = try {
            OrtOcrRunner.create(recognizerBytes)
        } catch (e: Exception) {
            det.close()
            throw e
        }
        Log.i(TAG, "open: models loaded (${alphabet.size} classes)")
        return OcrEngine(det, rec, alphabet)
    }

    private fun closeEngine() {
        engine?.close()
        engine = null
        release = null
    }

    override fun close() {
        scope.launch { lock.withLock { closeEngine() } }
    }

    /** The copy inside the app of catalogue file [name], or null (the store then has nothing to fall back on). */
    private fun bundled(name: String): ByteArray? {
        val asset = OcrFiles.assetName(name) ?: return null
        return try {
            app.assets.open("${ModelFiles.DIR}/$asset").use { it.readBytes() }
        } catch (e: IOException) {
            null
        }
    }

    private companion object {
        const val TAG = "LiveText"
    }
}
