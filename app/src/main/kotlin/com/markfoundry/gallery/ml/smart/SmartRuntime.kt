package com.markfoundry.gallery.ml.smart

import android.content.Context
import android.util.Log
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Pacing
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanRunner
import com.markfoundry.gallery.perf.ScanThreads
import com.markfoundry.gallery.settings.DurableJson
import com.markfoundry.gallery.settings.SettingsStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** NOT_INSTALLED until all five files are in place; WRONG_FILE after an install found a file that is not the pinned one. */
enum class ModelPhase { NOT_INSTALLED, INSTALLING, READY, WRONG_FILE }

/** The model files: [copied] of [total] bytes while installing, the files still [missing], and the last [problem]. */
data class SmartModelState(
    val phase: ModelPhase,
    val copied: Long = 0,
    val total: Long = 0,
    val missing: List<String> = emptyList(),
    val problem: String? = null,
)

/** The index on disk: its size, how many photos have a vector, and whether a newer app made it (never written then). */
data class SmartIndexState(val bytes: Long = 0, val vectors: Int = 0, val newer: Boolean = false)

/**
 * Smart search's objects for this process, wired once: the model files and their install, the index, the text model for
 * queries, and the scan lock. Everything lives in the no-backup folder ([MODELS_DIR], [INDEX_FILE], [STATE_FILE]), so
 * Android never backs it up and nothing leaves the phone. The scan worker and the screens share this.
 *
 * Memory: the image model (about 100 MB once loaded) is open only while a pass runs ([scanLock] makes that one pass at
 * a time); the text model is opened on the first search and closed [SmartTuning.TEXT_SESSION_KEEP_MS] after the last.
 */
class SmartRuntime private constructor(private val app: Context) {
    val modelsDir = File(app.noBackupFilesDir, MODELS_DIR)
    val indexFile = File(app.noBackupFilesDir, INDEX_FILE)
    private val stateFile = File(app.noBackupFilesDir, STATE_FILE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _models = MutableStateFlow(onDisk(null))
    val models: StateFlow<SmartModelState> = _models.asStateFlow()

    private val _progress = MutableStateFlow(SmartProgress.IDLE)
    val progress: StateFlow<SmartProgress> = _progress.asStateFlow()

    private val _index = MutableStateFlow(SmartIndexState())
    val index: StateFlow<SmartIndexState> = _index.asStateFlow()

    /** Bumps when the index changes in a way results should follow (a pass ended, the index or models went). */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    /** The Smart search switch as the screens last said (the worker also reads the settings file). */
    @Volatile var enabled: Boolean = SettingsStore(app).flow.value.smartSearchEnabled

    /** Pause: no automatic pass runs until "Scan now" or Resume. Kept in [STATE_FILE]. */
    @Volatile var paused: Boolean = readPaused()
        private set

    val readyNow: Boolean get() = _models.value.phase == ModelPhase.READY

    // --- The model files ---

    private fun onDisk(problem: String?): SmartModelState {
        val missing = SmartModelFiles.missing(modelsDir)
        return when {
            missing.isEmpty() -> SmartModelState(ModelPhase.READY)
            else -> SmartModelState(ModelPhase.NOT_INSTALLED, missing = if (missing.size == SmartModelFiles.ALL.size) emptyList() else missing.map { it.name }, problem = problem)
        }
    }

    private var installJob: Job? = null

    /** Copies the picked files ([sources] is read on a background thread) into the model folder, with progress. */
    fun install(sources: () -> List<SmartSource>) {
        if (installJob?.isActive == true) return
        _models.value = SmartModelState(ModelPhase.INSTALLING, 0, SmartModelFiles.TOTAL_BYTES)
        installJob = scope.launch {
            val job = coroutineContext[Job]
            val result = try {
                SmartInstall.install(modelsDir, sources(), cancelled = { job?.isActive != true }) { done, total ->
                    _models.update { it.copy(copied = done, total = total) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "install: failed", e)
                InstallResult.Failed("The files could not be read")
            }
            Log.i(TAG, "install: ${result.javaClass.simpleName}")
            _models.value = when (result) {
                InstallResult.Ready -> SmartModelState(ModelPhase.READY).also { verified.clear() }
                is InstallResult.Wrong -> SmartModelState(ModelPhase.WRONG_FILE, missing = onDisk(null).missing, problem = "${result.name} is not the expected file")
                is InstallResult.Missing -> onDisk(null).copy(missing = result.names, problem = MISSING_PROBLEM)
                is InstallResult.Failed -> onDisk(result.message)
                InstallResult.Cancelled -> onDisk(null)
            }
            _version.update { it + 1 }
        }
    }

    fun cancelInstall() {
        installJob?.cancel()
    }

    /** Files arrived (or went) without [install]: a download finished, or the folder was changed. Looks at the disk again. */
    fun modelsChanged() {
        verified.clear()
        if (_models.value.phase != ModelPhase.INSTALLING) _models.value = onDisk(null)
        _version.update { it + 1 }
    }

    /** "Remove model files": closes the text model, deletes the folder. The index stays (the same files make it valid again). */
    suspend fun removeModels() = withContext(Dispatchers.IO) {
        closeText()
        modelsDir.deleteRecursively()
        verified.clear()
        _models.value = onDisk(null)
        _version.update { it + 1 }
    }

    fun modelBytes(): Long = modelsDir.listFiles().orEmpty().sumOf { if (it.isFile) it.length() else 0L }

    /** Files already hashed in this process, by name, with the modified time they had then. */
    private val verified = ConcurrentHashMap<String, Long>()

    /**
     * Hashes [pins] once per process (about a second for all 150 MB) before a model is loaded from them. A file that does
     * not match (damaged since it was copied) is deleted and the state says so.
     */
    private fun verify(pins: List<SmartModelFiles.Pin>): Boolean {
        for (pin in pins) {
            val f = File(modelsDir, pin.name)
            if (!f.isFile || f.length() != pin.bytes) {
                _models.value = onDisk(null)
                return false
            }
            if (verified[pin.name] == f.lastModified()) continue
            if (SmartInstall.sha256(f) != pin.sha256) {
                Log.w(TAG, "verify: ${pin.name} does not match its checksum; removed")
                f.delete()
                _models.value = onDisk("A model file was damaged and was removed. Install the model files again.")
                return false
            }
            verified[pin.name] = f.lastModified()
        }
        return true
    }

    // --- The index ---

    private var opened: EmbeddingStore.Opened? = null

    /**
     * The index, opened on first use; null when a newer version of the app made it (it is left alone). Only a scan
     * [create]s the file: reading sizes, coverage or a search with no index yet leaves nothing on disk.
     */
    @Synchronized
    fun store(create: Boolean = true): EmbeddingStore? {
        if (opened == null && !create && !indexFile.isFile) return null
        val o = opened ?: try {
            EmbeddingStore.open(indexFile, SmartModelFiles.MODEL_ID, ClipPreprocess.VERSION).also {
                if (it is EmbeddingStore.Opened.Ready && it.invalidated) Log.i(TAG, "store: index from another model or damaged, started over")
            }
        } catch (e: Exception) {
            Log.w(TAG, "store: index could not be opened", e)
            return null
        }
        opened = o
        return (o as? EmbeddingStore.Opened.Ready)?.store
    }

    /** Reads the index's size and count (off the main thread). */
    suspend fun refreshIndex() = withContext(Dispatchers.IO) {
        val s = store(create = false)
        _index.value = SmartIndexState(bytes = if (indexFile.isFile) indexFile.length() else 0L, vectors = s?.vectorCount ?: 0, newer = opened is EmbeddingStore.Opened.Newer)
    }

    /** "Delete the index": stops indexing, removes the file. A newer version's file is removed too (the user asked). */
    suspend fun deleteIndex() = withContext(Dispatchers.IO) {
        // A running pass stops at its next checkpoint (a few seconds) instead of finishing first.
        halt = true
        scanLock.withLock {
            halt = false
            synchronized(this@SmartRuntime) {
                (opened as? EmbeddingStore.Opened.Ready)?.store?.delete()
                indexFile.delete()
                opened = null
            }
        }
        _progress.value = SmartProgress.IDLE
        refreshIndex()
        _version.update { it + 1 }
    }

    /** Photos with a vector of those [library] makes eligible, for "Indexed 1,240 of 6,252" when no pass is running. */
    suspend fun coverage(library: SmartLibrary): SmartProgress = withContext(Dispatchers.Default) {
        val s = store(create = false)
        if (s == null && opened is EmbeddingStore.Opened.Newer) return@withContext SmartProgress(SmartPhase.INDEX_NEWER)
        val plan = SmartPlanner.plan(library, s?.meta().orEmpty(), System.currentTimeMillis())
        SmartProgress(if (plan.toEmbed.isEmpty()) SmartPhase.DONE else SmartPhase.IDLE, plan.done, plan.total)
    }

    // --- Scanning ---

    /** One pass at a time, so one image model in memory at a time. */
    val scanLock = Mutex()

    /** Set while a "Scan now" waits for an automatic pass to stop and hand over the lock. */
    @Volatile private var preempt = false

    /** Set while "Delete the index" waits for any pass to stop. */
    @Volatile private var halt = false

    /**
     * One pass. A manual one stops an automatic one that is running and takes over; an automatic one finding another
     * pass running does nothing. [isStopped]: WorkManager stopped the work (constraints, Pause, the system's time limit).
     * [waitMs]: how long to wait for the one-heavy-scan-at-a-time gate (see [Perf.gated]); [onStart] runs once the gate is
     * held, before anything is read (the worker goes foreground there, so a scan that only waits never shows a notice).
     * STOPPED also means "the phone said pause" for an automatic pass, which ends at once and is tried again later.
     */
    suspend fun runScan(
        manual: Boolean,
        isStopped: () -> Boolean,
        waitMs: Long? = ScanRunner.BY_PRIORITY,
        onStart: suspend () -> Unit = {},
        onProgress: (SmartProgress) -> Unit = {},
    ): SmartOutcome {
        enabled = SettingsStore(app).flow.value.smartSearchEnabled
        val job = ScanJob(JOB, if (manual) JobPriority.MANUAL else JobPriority.AUTOMATIC, onlyWhileCharging = SettingsStore(app).flow.value.smartSearchCharging)
        if (manual) {
            // Asks a running Smart search pass (and, through the gate, any other automatic scan) to hand over.
            preempt = true
        } else if (paused) {
            return SmartOutcome.DONE
        }
        var skipped = false
        var ran = false
        try {
            // One heavy scan at a time across the app (Perf.gate): People, Cleanup and Places wait for this one, and it for them.
            return Perf.gated(
                job,
                waitMs = waitMs,
                busy = {
                    if (skipped) {
                        SmartOutcome.DONE
                    } else {
                        Log.i(TAG, "runScan: another scan holds the phone, trying again later")
                        SmartOutcome.STOPPED
                    }
                },
                enter = {
                    preempt = false
                    if (manual) {
                        scanLock.lock()
                        setPaused(false)
                        true
                    } else if (paused || !scanLock.tryLock()) {
                        skipped = true
                        false
                    } else {
                        true
                    }
                },
                leave = { scanLock.unlock() },
            ) { run ->
                ran = true
                enabled = SettingsStore(app).flow.value.smartSearchEnabled
                onStart()
                val scanner = { pacing: Pacing ->
                    SmartScanner(
                        enabled = { enabled },
                        hasAccess = { MediaAccess.current(app) != Access.NONE },
                        modelsReady = { readyNow && verify(listOf(SmartModelFiles.VISION, SmartModelFiles.PREPROCESSOR)) },
                        store = ::store,
                        library = { readSmartLibrary(app) },
                        thumbs = MediaStoreThumbs(app),
                        openModel = { OrtImageModel(OrtClipSession.open(File(modelsDir, SmartModelFiles.VISION.name), SmartTuning.SCAN_THREADS)) },
                        pacing = pacing,
                    )
                }
                // On the scan thread (background priority, so ONNX's pool is too).
                withContext(ScanThreads.dispatcher) {
                    val stop = { isStopped() || halt || (!manual && (preempt || paused)) || !isActive || run.shouldYield() }
                    val pacing = run.pacing(stop)
                    if (!pacing.mayStart()) {
                        SmartOutcome.STOPPED
                    } else {
                        scanner(pacing).run(manual, shouldStop = stop) { p ->
                            _progress.value = p
                            onProgress(p)
                        }
                    }
                }.also { Log.i(TAG, "runScan: $it") }
            }
        } finally {
            preempt = false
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

    // --- Searching ---

    private val textLock = Mutex()
    private var registeredRelease = false
    private var text: TextEncoder? = null
    private var textRelease: Job? = null
    /** A query's vector, and whether it had a word the model knows whole (else the stricter floor applies). */
    private class QueryVector(val vector: FloatArray, val knownWord: Boolean)

    private val recent = object : LinkedHashMap<String, QueryVector>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, QueryVector>?): Boolean = size > 8
    }

    /**
     * The photos that look like [query], best first, among those [allowed] accepts. Null while Smart search cannot run
     * (models not ready, the index from a newer version); empty when nothing passes the thresholds.
     */
    suspend fun query(query: String, allowed: ((Long) -> Boolean)? = null): List<SmartHit>? = withContext(Dispatchers.Default) {
        if (!readyNow) return@withContext null
        val s = store(create = false) ?: return@withContext null
        val q = try {
            encode(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A model that will not load or run (ModelLoadException, OrtException) leaves the normal search working.
            Log.w(TAG, "query: the text model could not run", e)
            return@withContext null
        } ?: return@withContext emptyList()
        val floor = if (q.knownWord) SmartTuning.FLOOR else SmartTuning.FLOOR_UNKNOWN_WORDS
        SmartVectors.select(s.search(q.vector, SmartTuning.MAX_RESULTS, allowed, SmartTuning.THREADS), floor = floor)
    }

    // --- Suggested tags (domain/TagSuggest.kt): read what the index already holds, never an image ---

    /** The stored unit vector of photo [id], or null (no index, or none for it yet). Reads the index only. */
    fun vectorOf(id: Long): FloatArray? = store(create = false)?.vector(id)

    /**
     * The vectors of [texts], each made the way a query is (both prompts, averaged, unit length), in order. Null while the
     * text model cannot run. Opens the text model like a search does and keeps it open the same short time. A few texts at
     * a time: the text lock is let go between them, so a search typed meanwhile waits for a moment, not for all of them.
     */
    suspend fun embedTexts(texts: List<String>): List<FloatArray?>? = withContext(Dispatchers.Default) {
        if (!readyNow) return@withContext null
        try {
            texts.chunked(EMBED_CHUNK).flatMap { chunk ->
                textLock.withLock {
                    val enc = text ?: openText().also { text = it }
                    textRelease?.cancel()
                    textRelease = scope.launch {
                        delay(SmartTuning.TEXT_SESSION_KEEP_MS)
                        closeText()
                    }
                    chunk.map { enc.encode(it) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "embedTexts: the text model could not run", e)
            null
        }
    }

    private suspend fun encode(query: String): QueryVector? = textLock.withLock {
        val key = SmartQuery.clean(query).lowercase()
        synchronized(recent) { recent[key] }?.let { return@withLock it }
        val enc = text ?: openText().also {
            text = it
            if (!registeredRelease) {
                registeredRelease = true
                Perf.memory.onShortage { scope.launch { closeText() } }
            }
        }
        textRelease?.cancel()
        textRelease = scope.launch {
            delay(SmartTuning.TEXT_SESSION_KEEP_MS)
            closeText()
        }
        enc.encode(query)?.let { QueryVector(it, enc.knowsAWord(query)) }?.also { synchronized(recent) { recent[key] = it } }
    }

    private fun openText(): TextEncoder {
        if (!verify(listOf(SmartModelFiles.TEXT, SmartModelFiles.VOCAB, SmartModelFiles.MERGES))) throw ModelLoadException("Smart search: model files missing")
        val tokenizer = ClipTokenizer.load(File(modelsDir, SmartModelFiles.VOCAB.name).readText(), File(modelsDir, SmartModelFiles.MERGES.name).readText())
        val session = OrtClipSession.open(File(modelsDir, SmartModelFiles.TEXT.name), SmartTuning.THREADS)
        Log.i(TAG, "openText: text model loaded")
        return TextEncoder(tokenizer, OrtTextModel(session))
    }

    private suspend fun closeText() = textLock.withLock {
        text?.close()
        text = null
    }

    companion object {
        private const val TAG = "SmartSearch"
        const val JOB = "Smart search"
        const val MODELS_DIR = "smartsearch/models"
        const val INDEX_FILE = "smartsearch/index.bin"
        const val STATE_FILE = "smartsearch/state.json"
        private const val MISSING_PROBLEM = "Some files were not in what you picked"
        /** Texts embedded under one hold of the text lock (see [embedTexts]). */
        private const val EMBED_CHUNK = 4

        @Volatile
        private var instance: SmartRuntime? = null

        fun get(context: Context): SmartRuntime = instance ?: synchronized(this) {
            instance ?: SmartRuntime(context.applicationContext).also { instance = it }
        }
    }
}
