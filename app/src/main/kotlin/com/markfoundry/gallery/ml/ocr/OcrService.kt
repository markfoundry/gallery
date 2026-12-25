package com.markfoundry.gallery.ml.ocr

import android.content.Context
import android.util.Log
import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.ModelFiles
import com.markfoundry.gallery.ml.ModelLoadException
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
 * is reading. The models are checked against their pinned checksums once per process before they are loaded.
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

    @Volatile private var verified = false

    /** Whether the bundled models are the pinned files (they always are in a build that passed its tests; a damaged install is not). */
    fun available(): Boolean = try {
        verify()
        true
    } catch (e: ModelLoadException) {
        false
    }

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
        val detector = read(ModelFiles.OCR_DETECTOR)
        val recognizerBytes = read(ModelFiles.OCR_RECOGNIZER)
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

    /** The bundled bytes of [name], hashed against its pin the first time. */
    private fun read(name: String): ByteArray {
        verify()
        return app.assets.open("${ModelFiles.DIR}/$name").use { it.readBytes() }
    }

    private fun verify() {
        if (verified) return
        for ((name, pin) in ModelFiles.ocrPins()) {
            val bytes = try {
                app.assets.open("${ModelFiles.DIR}/$name").use { it.readBytes() }
            } catch (e: Exception) {
                throw ModelLoadException("OCR: $name is missing from the app", e)
            }
            if (!pin.equals(ModelFiles.sha256Hex(bytes), ignoreCase = true)) throw ModelLoadException("OCR: $name is not the approved file")
        }
        verified = true
    }

    private companion object {
        const val TAG = "LiveText"
    }
}
