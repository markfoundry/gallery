package com.markfoundry.gallery.ml.ocr

import android.content.Context
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.data.SqliteTextIndexStore
import com.markfoundry.gallery.data.TextCounts
import com.markfoundry.gallery.domain.Snippet
import com.markfoundry.gallery.domain.TextSearch
import com.markfoundry.gallery.domain.TextSnapshot
import com.markfoundry.gallery.ml.ImageDecoderPhotoDecoder
import com.markfoundry.gallery.ml.MediaStoreScanLibrary
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ScanPlanner
import com.markfoundry.gallery.ml.ScanRules
import com.markfoundry.gallery.ml.smart.SmartLibrary
import com.markfoundry.gallery.ml.smart.SmartPassControl
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanThreads
import com.markfoundry.gallery.settings.DurableJson
import com.markfoundry.gallery.settings.SettingsStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The index on disk: its size and how many photos it has looked at, and how many of those hold text. */
data class TextIndexState(val bytes: Long = 0, val scanned: Int = 0, val withText: Int = 0)

/** One photo whose text matched a search, and the excerpt to show with the matches marked. */
class TextHit(val id: Long, val snippet: Snippet)

/**
 * Live Text's objects for this process, wired once: the OCR models, the text index, the pass lock and the search. The index
 * lives in the no-backup folder, so Android never backs it up and nothing leaves the phone. The worker and the screens share
 * this. Mirrors [com.markfoundry.gallery.ml.smart.SmartRuntime].
 */
class LiveTextRuntime private constructor(private val app: Context) {
    val ocr = OcrService(app)
    private val sqlite = SqliteTextIndexStore(app)
    private val stateFile = File(File(app.noBackupFilesDir, SqliteTextIndexStore.DIR), STATE_FILE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _progress = MutableStateFlow(TextProgress.IDLE)
    val progress: StateFlow<TextProgress> = _progress.asStateFlow()

    private val _index = MutableStateFlow(TextIndexState())
    val index: StateFlow<TextIndexState> = _index.asStateFlow()

    /** Bumps when the index changes in a way results should follow (a pass ended, the index went). */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    /** Pause: no automatic pass runs until "Scan now" or Resume. Kept in [STATE_FILE]. */
    @Volatile var paused: Boolean = readPaused()
        private set

    /** The index, or null while nothing has ever been indexed: reading sizes or searching an index nobody built leaves no file. */
    private fun store(create: Boolean): SqliteTextIndexStore? = if (create || sqlite.exists()) sqlite else null

    /** Reads the index's size and counts (off the main thread). */
    suspend fun refreshIndex() = withContext(Dispatchers.IO) {
        val s = store(create = false)
        _index.value = if (s == null) TextIndexState() else s.counts().let { TextIndexState(s.sizeBytes(), it.scanned, it.withText) }
    }

    /** Photos with a current entry, of those [library] makes eligible, for "Indexed 1,240 of 6,252" when no pass is running. */
    suspend fun coverage(library: SmartLibrary): TextProgress = withContext(Dispatchers.Default) {
        val s = store(create = false)
        val view = ScanRules.view(library.items, library.trashed, library.hiddenAlbums, library.vaultIds, full = true)
        val plan = ScanPlanner.plan(view, s?.markers().orEmpty(), s?.missingSince().orEmpty(), System.currentTimeMillis())
        TextProgress(if (plan.toScan.isEmpty()) TextPhase.DONE else TextPhase.IDLE, plan.done, plan.total)
    }

    /** "Delete text index": stops indexing, removes the file. */
    suspend fun deleteIndex() = withContext(Dispatchers.IO) {
        // A running pass stops at its next photo instead of finishing first.
        control.halt = true
        control.scanLock.withLock {
            control.halt = false
            sqlite.clear()
        }
        dropSnapshot()
        _progress.value = TextProgress.IDLE
        refreshIndex()
        _version.update { it + 1 }
    }

    // --- Indexing ---

    /** One pass at a time, "Scan now" over an automatic pass, "Delete the index" over any (the same shape as Smart search's). */
    private val control = SmartPassControl()

    /**
     * One pass, through the app-wide gate ([Perf.runner]: Smart search, People and Cleanup wait for this one and it for them) and
     * the pacer ([TextPass]). A manual one stops an automatic one that is running and takes over; an automatic one finding another
     * pass running does nothing. [isStopped]: WorkManager stopped the work (constraints, Pause, the system's time limit).
     * [waitMs]: how long to wait for the gate (a "Scan now" worker does not wait long: it tries again soon). [onStart] runs once
     * the pass holds the gate: the worker goes to the foreground there. STOPPED: the gate was busy, the phone said pause, or a
     * more important scan took over; the worker is run again soon, from the checkpoint.
     */
    suspend fun runScan(
        manual: Boolean,
        isStopped: () -> Boolean,
        waitMs: Long? = ScanRunner.BY_PRIORITY,
        onStart: suspend () -> Unit = {},
        onProgress: (TextProgress) -> Unit = {},
    ): TextOutcome {
        // The models are downloaded on request: without them there is nothing to read with, and nothing is marked as failed.
        if (!withContext(Dispatchers.IO) { ocr.available() }) {
            Log.i(TAG, "runScan: the Live Text model files are not on this phone, nothing to do")
            return TextOutcome.MODEL_FAILED
        }
        val job = TextPass.job(manual, SettingsStore(app).flow.value.liveTextCharging)
        // Photos being added to the Vault stay in the library, in the clear, until their move to Trash is confirmed (the Vault's import
        // journal exists meanwhile): their text must not reach the plain index, so the pass stops while that lasts, as a backup does.
        val vaultOpen = VaultImportHold.watcher(VaultImportHold.dir(app))
        var ran = false
        try {
            return TextPass.run(
                control, Perf.runner, job,
                paused = { paused },
                waitMs = waitMs,
                onManualStart = { setPaused(false) },
                isStopped = isStopped,
                hold = vaultOpen,
                heldByVault = {
                    Log.i(TAG, "runScan: photos are being added to the Vault, nothing to do")
                    TextOutcome.VAULT_IMPORT_OPEN
                },
                onStart = {
                    ran = true
                    onStart()
                },
                scanContext = ScanThreads.dispatcher,
                skipped = { TextOutcome.DONE },
                gateBusy = {
                    Log.i(TAG, "runScan: another scan holds the phone, trying again later")
                    TextOutcome.STOPPED
                },
                stopped = { TextOutcome.STOPPED },
                closeModels = ocr::closeNow,
            ) { pacing, stop ->
                val scanner = TextScanner(
                    enabled = { SettingsStore(app).flow.value.let { it.liveTextEnabled && it.liveTextIndex } },
                    library = MediaStoreScanLibrary(app),
                    decoder = ImageDecoderPhotoDecoder(app, OcrTuning.DECODE_LONG_SIDE),
                    openRecognizer = { ocr.blocking() },
                    store = sqlite,
                    pacing = pacing,
                    releaseModels = ocr::releaseIfIdle,
                    modelClosures = ocr::closeCount,
                )
                scanner.run(manual, shouldStop = stop) { p ->
                    _progress.value = p
                    onProgress(p)
                }
            }.also { Log.i(TAG, "runScan: $it") }
        } finally {
            if (ran) {
                refreshIndex()
                _version.update { it + 1 }
            }
        }
    }

    fun setPaused(on: Boolean) {
        if (paused == on) return
        paused = on
        stateFile.parentFile?.mkdirs()
        if (!DurableJson.write(stateFile, JSONObject().put("version", 1).put("paused", on).toString())) Log.w(TAG, "setPaused: not saved")
    }

    private fun readPaused(): Boolean = try {
        stateFile.takeIf { it.isFile }?.readText()?.let { JSONObject(it).optBoolean("paused", false) } ?: false
    } catch (_: Exception) {
        false
    }

    // --- Reading one photo (the viewer) ---

    /** The viewer's last few reads, by photo and modified time. */
    val cache = OcrCache()

    /** The user tapped "Get Live Text" in the viewer in this run: the chip stays away until the next start (nothing is stored). */
    @Volatile var offerAsked: Boolean = false

    /**
     * The text of one library photo for the viewer: from [cache], else decoded and read now. Null when the model files are not
     * downloaded, the photo could not be decoded, the models could not load, or the caller was cancelled (a swipe) before the work was done.
     */
    suspend fun read(id: Long, modifiedSec: Long): OcrResult? = withContext(Dispatchers.Default) {
        cache.get(id, modifiedSec)?.let { return@withContext it }
        if (!ocr.available()) return@withContext null
        val image = ImageDecoderPhotoDecoder(app, OcrTuning.DECODE_LONG_SIDE).decode(id) ?: return@withContext null
        val result = try {
            ocr.use { it.recognize(image) { !isActive } }
        } catch (e: ModelLoadException) {
            Log.w(TAG, "read: the OCR models could not be loaded", e)
            null
        }
        result?.also { cache.put(id, modifiedSec, it) }
    }

    // --- Searching ---

    private val snapshotLock = Any()
    private var snapshot: TextSnapshot? = null
    private var snapshotGeneration = -1L
    private var snapshotRelease: Job? = null

    /** The text of every indexed photo, read once and kept until the index changes or a minute passes without a search. */
    private fun snapshot(s: SqliteTextIndexStore): TextSnapshot = synchronized(snapshotLock) {
        val current = snapshot
        if (current != null && snapshotGeneration == s.generation) return current
        s.snapshot().also {
            snapshot = it
            snapshotGeneration = s.generation
        }
    }

    private fun dropSnapshot() = synchronized(snapshotLock) {
        snapshot = null
        snapshotGeneration = -1
    }

    /** Loads the snapshot ahead of the first search (the Search tab opening). */
    suspend fun warm() = withContext(Dispatchers.IO) {
        store(create = false)?.let { snapshot(it) }
        keepSnapshot()
    }

    private fun keepSnapshot() {
        snapshotRelease?.cancel()
        snapshotRelease = scope.launch {
            delay(SNAPSHOT_KEEP_MS)
            dropSnapshot()
        }
    }

    /**
     * The photos whose text has every word of [query] ([TextSearch]), among those [allowed] accepts, with an excerpt each.
     * Empty while there is no index or nothing matches.
     */
    suspend fun search(query: String, allowed: ((Long) -> Boolean)? = null): List<TextHit> = withContext(Dispatchers.Default) {
        val tokens = TextSearch.tokens(query)
        val s = store(create = false)
        if (tokens.isEmpty() || s == null) return@withContext emptyList()
        val hits = try {
            snapshot(s).search(tokens, allowed)
        } catch (e: Exception) {
            Log.w(TAG, "search: the index could not be read", e)
            return@withContext emptyList()
        }
        keepSnapshot()
        val raws = s.raw(hits.map { it.id })
        hits.mapNotNull { h -> raws[h.id]?.let { raw -> TextSearch.snippet(raw, tokens)?.let { TextHit(h.id, it) } } }
    }

    /** How many photos have text and how many are looked at (for the Search start hint and the page). */
    fun counts(): TextCounts = store(create = false)?.counts() ?: TextCounts(0, 0)

    companion object {
        private const val TAG = "LiveText"

        /** The scan's name for the gate and the status line under Settings > Live Text. Unique among the scans. */
        const val JOB = "Live Text"
        const val STATE_FILE = "state.json"
        private const val SNAPSHOT_KEEP_MS = 60_000L

        @Suppress("StaticFieldLeak") // holds the application context only, never an Activity
        @Volatile
        private var instance: LiveTextRuntime? = null

        fun get(context: Context): LiveTextRuntime = instance ?: synchronized(this) {
            instance ?: LiveTextRuntime(context.applicationContext).also { instance = it }
        }
    }
}
