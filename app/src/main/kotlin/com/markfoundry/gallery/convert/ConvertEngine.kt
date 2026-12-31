package com.markfoundry.gallery.convert

import android.content.Context
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.actions.OriginalBackups
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.edit.Saver
import java.io.File
import java.util.EnumMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The converter's process-wide state (plan h), shared by the Cleanup card, the screen and [ConvertWorker]: whether
 * this phone can make HEIC, the file check of the library's JPGs, the estimate, the run as its journal tells it, and
 * the steps that need the screen (the system's Trash and Restore dialogs without media management, Undo all).
 * One run at a time; the journal is the truth, this only mirrors it.
 */
class ConvertEngine private constructor(private val app: Context) {
    enum class Support { CHECKING, NONE, OK }

    /**
     * The file check's result before options: [skipped] holds what no option changes. [key] is the library's fingerprint
     * (the same library gives the same key); [generation] counts the runs of the check, so an answer made for an earlier
     * run is told apart even when a forced check finds the same library.
     */
    class Scan(val candidates: List<Candidate>, val skipped: Map<SkipReason, Int>, val nowMs: Long, val key: Long, val jpgCount: Int, val generation: Long = 0)

    /** The estimate's answer for one preset: [Decision.quality] is HeifWriter's for this phone, [Decision.canRun] says whether a run is offered. */
    data class Estimate(val preset: QualityPreset, val key: Long, val decision: Decision) {
        val quality: Int get() = decision.quality

        fun savingFor(bytes: Long): Long = decision.savingFor(bytes)

        fun neededFor(bytes: Long): Long = decision.neededFor(bytes)
    }

    data class State(
        val support: Support = Support.CHECKING,
        /** The card's line before any file is read: JPGs the quick rules allow, and their bytes. */
        val card: Pair<Int, Long>? = null,
        val scan: Scan? = null,
        /** Files checked of total while the file check runs. */
        val checking: Pair<Int, Int>? = null,
        /** The estimate of each preset for the current [scan] (cleared when the file check runs again). */
        val estimates: Map<QualityPreset, Estimate> = emptyMap(),
        /** The preset whose six sample photos are being converted now. */
        val estimatingPreset: QualityPreset? = null,
        /** The preset whose estimate failed (a read or decode error, not a "no"): the screen offers a retry. */
        val estimateFailed: QualityPreset? = null,
        val run: RunState? = null,
        val progress: ConvertRun.Progress? = null,
        val running: Boolean = false,
        val lastEnd: ConvertRun.End? = null,
        /** JPGs Undo all must get back from Trash through the system dialog (no media management). */
        val toRestore: List<Long> = emptyList(),
        val undoing: Boolean = false,
        /** The stores that could not give the photos back at the last Undo all: nothing was deleted, and a retry is safe. */
        val undoBlocked: List<String> = emptyList(),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e(TAG, "scope: failed", e) })
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val journal = ConvertJournal(ConvertFiles.journal(app))
    private val library = HeicLibrary(app)
    private val runLock = ReentrantLock()

    @Volatile private var cancelRequested = false
    private var scanJob: Job? = null
    private var estimateJob: Job? = null
    private val scanGenerations = AtomicLong()

    init {
        scope.launch {
            val ok = runCatching { HeicSupport.check(app) }.getOrDefault(false)
            _state.update { it.copy(support = if (ok) Support.OK else Support.NONE) }
        }
        reload(recover = true)
    }

    private fun port(converter: PhotoConverter?) = AndroidRunPort(converter, library)

    /** A run on this phone; the stores a remap (or its reversal in recovery) must reach are registered first. */
    private fun newRun(converter: PhotoConverter? = null): ConvertRun {
        BuiltInRemaps.register(app)
        return ConvertRun(journal, port(converter), ConvertFiles.temp(app), log = { Log.i(TAG, it) })
    }

    /** Re-reads the journal off the main thread; with [recover], first puts right what a crash left (only when no run is going). */
    fun reload(recover: Boolean = false) {
        scope.launch { reloadNow(recover) }
    }

    private fun reloadNow(recover: Boolean = false) {
        if (recover && runLock.tryLock()) {
            try {
                journal.load()?.let { newRun().recover(it) }
            } catch (e: Exception) {
                Log.w(TAG, "reload: recovery failed", e)
            } finally {
                runLock.unlock()
            }
        }
        val run = runCatching { journal.load() }.getOrNull()
        _state.update { it.copy(run = run) }
    }

    private fun visible(items: List<MediaItem>): List<MediaItem> {
        val hidden = OrganizeStores.albumPrefs(app).flow.value.hidden
        return ConvertPlan.jpgs(items).filterNot { Albums.keyOf(it) in hidden }
    }

    private fun quickContext(all: List<MediaItem>, nowMs: Long): QuickContext {
        val budget = HeicBudget.pixels(Runtime.getRuntime().maxMemory(), DecodeBudget.forTotalMemory(Saver.totalMemory(app)))
        val backups = OriginalBackups(File(app.noBackupFilesDir, OriginalBackups.DIR))
        // Read only: the editor's own OriginalBackups deletes expired ones.
        val kept = backups.protectedIds(nowMs)
        return QuickContext(nowMs, onlyOlderThanWeek = false, pixelBudget = budget, keptBackups = kept, heicNames = heicNames(all))
    }

    private fun heicNames(all: List<MediaItem>): Set<String> = all.filter { it.mime.equals("image/heic", true) || it.mime.equals("image/heif", true) }
        .mapTo(HashSet()) { SkipRules.heicKey(it.relativePath, it.name) }

    /** The card's numbers: quick rules only, no file read (cheap enough for every library change). */
    fun card(items: List<MediaItem>) {
        scope.launch {
            val jpgs = visible(items)
            val ctx = quickContext(items, System.currentTimeMillis())
            val pass = jpgs.filter { SkipRules.quick(it, ctx) == null }
            _state.update { it.copy(card = pass.size to pass.sumOf { p -> p.sizeBytes }) }
        }
    }

    /**
     * The file check (plan d): quick rules for every JPG, then each one's first 256 KB and last 64 KB. Kept until the
     * library changes; [force] runs it again. Called from the screen on every library change, so nothing is worked out
     * here: the newest request waits a moment for the next ([ScanRules.SETTLE_MS], not for the first check or a forced
     * one) and is then looked at off the main thread. While a run converts it waits for the run's end ([ScanStep.AFTER_RUN]).
     */
    fun scan(items: List<MediaItem>, force: Boolean = false) {
        synchronized(askLock) {
            val settle = !force && (_state.value.scan != null || scanJob?.isActive == true)
            scanAskJob?.cancel()
            scanAskJob = scope.launch {
                if (settle) delay(ScanRules.SETTLE_MS)
                scanAsk.withLock { beginScan(items, force) }
            }
        }
    }

    private fun beginScan(items: List<MediaItem>, force: Boolean) {
        if (_state.value.running) {
            afterRun = items to (force || afterRun?.second == true)
            return
        }
        val jpgs = visible(items)
        // HEICs count too: one deleted (Undo all) lets its JPG back in ("already has a HEIC").
        val key = ConvertPlan.fingerprint(jpgs) * 31 + heicNames(items).hashCode()
        val step = ScanRules.step(running = false, force, sameAsShown = _state.value.scan?.key == key, sameAsChecking = scanJob?.isActive == true && scanKey == key)
        if (step != ScanStep.START) return
        // A forced check follows a change in what the app may read (location access), so every file is read again.
        if (force) memo.clear()
        memo.keepOnly(jpgs.mapTo(HashSet()) { it.id })
        scanKey = key
        scanJob?.cancel()
        val generation = scanGenerations.incrementAndGet()
        scanJob = scope.launch {
            val job = coroutineContext.job
            val now = System.currentTimeMillis()
            val ctx = quickContext(items, now)
            val skipped = EnumMap<SkipReason, Int>(SkipReason::class.java)
            fun skip(r: SkipReason) { skipped[r] = (skipped[r] ?: 0) + 1 }
            val pass = jpgs.filter { item -> SkipRules.quick(item, ctx)?.also(::skip) == null }
            val candidates = ArrayList<Candidate>(pass.size)
            _state.update { it.copy(checking = 0 to pass.size) }
            HeicCodec().use { codec ->
                val converter = PhotoConverter(app, codec)
                try {
                    pass.forEachIndexed { i, item ->
                        job.ensureActive()
                        val v = try {
                            memo.verdict(item) { converter.inspect(item.id, Allow.ALL) }
                        } catch (e: Exception) {
                            Log.w(TAG, "scan: ${item.id} unreadable", e)
                            SkipRules.Verdict.Skip(SkipReason.UNREADABLE)
                        }
                        when (v) {
                            is SkipRules.Verdict.Skip -> skip(v.reason)
                            is SkipRules.Verdict.Convert -> candidates += Candidate(item, v.portrait, v.ultraHdr, v.extraImages, v.oddSize)
                        }
                        if (i % PROGRESS_EVERY == 0) _state.update { it.copy(checking = i to pass.size) }
                    }
                    val byDefault = ConvertPlan.eligible(candidates, skipped, now, Allow(), olderThanWeek = false)
                    Log.i(TAG, "scan: jpgs=${jpgs.size} candidates=${candidates.size} stayFixed=${skipped.values.sum()} stayByDefault=${byDefault.stay} convertByDefault=${byDefault.items.size} ${choiceLine(candidates)} skipped=$skipped")
                    _state.update { it.copy(scan = Scan(candidates, skipped, now, key, jpgs.size, generation), estimates = emptyMap(), estimateFailed = null) }
                } finally {
                    if (scanKey == key) _state.update { it.copy(checking = null) }
                }
            }
        }
    }

    @Volatile private var scanKey = 0L

    /** One request for the file check is looked at at a time; [scanAskJob] is the newest, still settling or being looked at. */
    private val askLock = Any()
    private val scanAsk = ReentrantLock()
    private var scanAskJob: Job? = null
    private val memo = ScanMemo()

    /** The library (and whether the check was forced) of a request that came while a run was converting. */
    @Volatile private var afterRun: Pair<List<MediaItem>, Boolean>? = null

    fun eligible(allow: Allow, olderThanWeek: Boolean): Eligible? = _state.value.scan?.let {
        ConvertPlan.eligible(it.candidates, it.skipped, it.nowMs, allow, olderThanWeek)
    }

    private fun choiceLine(candidates: List<Candidate>) = ConvertPlan.choiceCounts(candidates).let { "portraits=${it.portraits} ultraHdr=${it.ultraHdr} extraImages=${it.extraImages} oddSizes=${it.oddSizes}" }

    /**
     * The estimate (plan e, f): [SpaceEstimate.SAMPLES] photos of the file check, from the middle of the sizes, are really
     * converted into the cache, from the preset's start quality up to the lowest at which enough of them look the same
     * and are smaller ([QualityLadder.decide]); [Decision] says whether a run is offered and what to expect. The options
     * only filter the photos, so the answer is kept when they change ([Estimate.savingFor]). When High fails, Smaller is
     * tried at once so the screen can offer it ([ConvertText.offersSmaller]). One estimate at a time: a newer one waits
     * for the older to stop, and each works on its own file. [force] runs it again after a failure.
     */
    fun estimate(preset: QualityPreset, force: Boolean = false) {
        val scan = _state.value.scan ?: return
        val pool = EstimateFlow.samplePool(scan.candidates)
        if (pool.isEmpty()) return
        val key = EstimateFlow.estimateKey(scan.generation, preset)
        val s = _state.value
        if (!force && (s.estimates[preset]?.key == key || (s.estimatingPreset == preset && estimateKey == key) || s.estimateFailed == preset)) return
        estimateKey = key
        _state.update { it.copy(estimatingPreset = preset, estimateFailed = null) }
        val previous = estimateJob
        estimateJob = scope.launch {
            val job = coroutineContext.job
            previous?.cancelAndJoin()
            var ranKey = key
            var ranPreset = preset
            var held = false
            try {
                // One heavy job at a time with the single-photo tool: wait for its run to end (SingleGate).
                held = SingleGate.gate.enter(RunGate.Who.BULK)
                var next: QualityPreset? = preset
                while (next != null) {
                    job.ensureActive()
                    val p: QualityPreset = next
                    ranPreset = p
                    ranKey = EstimateFlow.estimateKey(scan.generation, p)
                    estimateKey = ranKey
                    _state.update { it.copy(estimatingPreset = p) }
                    val decision = decide(p, pool, job)
                    job.ensureActive()
                    // The file check may have run again meanwhile (new generation, estimates cleared): an answer for the old one is dropped.
                    _state.update { EstimateFlow.accept(it, scan.generation, Estimate(p, ranKey, decision)) }
                    val smallerKnown = _state.value.estimates[QualityPreset.SMALLER]?.key == EstimateFlow.estimateKey(scan.generation, QualityPreset.SMALLER)
                    next = if (p == QualityPreset.HIGH && !decision.canRun && !smallerKnown) QualityPreset.SMALLER else null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "estimate: $ranPreset failed", e)
                if (estimateKey == ranKey) _state.update { if (it.scan?.generation == scan.generation) it.copy(estimateFailed = ranPreset) else it }
            } finally {
                if (estimateKey == ranKey) _state.update { it.copy(estimatingPreset = null) }
                if (held) SingleGate.gate.leave(RunGate.Who.BULK)
            }
        }
    }

    /** The six samples at each quality of the ladder until the gate has its answer; every quality and the decision go to logcat (tag HeicConvert). */
    private fun decide(preset: QualityPreset, pool: List<Candidate>, job: Job): Decision {
        val picks = SpaceEstimate.samplePicks(pool.map { PickCandidate(it.item.sizeBytes, it.portrait, SpaceEstimate.isNight(it.item.takenMs)) }).map { pool[it] }
        Log.i(TAG, "estimate: $preset samples=${picks.map { "${it.item.id}:${it.item.sizeBytes}${sampleLabel(it).let { l -> if (l.isEmpty()) "" else ":$l" }}" }}")
        // Its own file: two estimates never write or delete each other's sample.
        val out = File(ConvertFiles.temp(app), "sample-${UUID.randomUUID()}.heic")
        return try {
            HeicCodec().use { codec ->
                val converter = PhotoConverter(app, codec)
                QualityLadder.decide(preset) { q ->
                    val results = picks.map { c ->
                        job.ensureActive()
                        when (val t = converter.trial(c.item.id, preset, q, Allow.ALL, out)) {
                            is PhotoConverter.Trial.Made -> SampleResult(c.item.sizeBytes, t.ssim, t.heicBytes, sampleLabel(c))
                            is PhotoConverter.Trial.Stayed -> SampleResult(c.item.sizeBytes, label = sampleLabel(c), reason = t.reason)
                        }
                    }
                    Log.i(TAG, "estimate: $preset q=$q ssim=${results.map { it.ssim?.let { v -> "%.4f".format(v) } }} bytes=${results.map { "${it.heicBytes}/${it.jpgBytes}" }} stays=${results.mapNotNull { it.reason?.name }}")
                    results
                }
            }.also { Log.i(TAG, it.logLine()) }
        } finally {
            out.delete()
        }
    }

    private fun sampleLabel(c: Candidate): String =
        listOfNotNull("portrait".takeIf { c.portrait }, "night".takeIf { SpaceEstimate.isNight(c.item.takenMs) }).joinToString(" and ")

    @Volatile private var estimateKey = 0L

    fun freeBytes(): Long = library.freeBytes()

    /**
     * Starts a run of what is eligible now with [options] at the estimate's quality, deciding from one snapshot of the
     * state ([EstimateFlow.start]). Null when it started, else why it did not (in words for the screen).
     */
    fun start(options: RunOptions): String? {
        val go = when (val d = EstimateFlow.start(_state.value, options)) {
            is EstimateFlow.Start.Refused -> return d.why
            is EstimateFlow.Start.Go -> d
        }
        scope.launch {
            // The recovery below can move stores back: not while a single photo's run is moving them.
            SingleGate.gate.enter(RunGate.Who.BULK)
            val began = try {
                runLock.withLock {
                    // What the last run left half done is put right first: a new journal would forget its HEIC, a permanent duplicate.
                    journal.load()?.let { newRun().recover(it) }
                    if (journal.load()?.let { ConvertJournal.recovery(it).isNotEmpty() } == true) return@withLock false
                    journal.begin(UUID.randomUUID().toString(), System.currentTimeMillis(), options, go.items.map(ConvertPlan::planned))
                    journal.quality(go.quality)
                    true
                }
            } finally {
                SingleGate.gate.leave(RunGate.Who.BULK)
            }
            if (!began) {
                Log.w(TAG, "start: the last run still has a HEIC to put right (a store cannot give its photo back); no new run")
                _state.update { it.copy(lastEnd = ConvertRun.End.NOT_READY) }
                reloadNow()
                return@launch
            }
            cancelRequested = false
            _state.update { it.copy(lastEnd = null, progress = null) }
            reloadNow()
            ConvertWork.enqueue(app, options.onlyWhileCharging)
        }
        return null
    }

    /** The worker's body: the run under the lock, its progress mirrored here. */
    fun runWork(shouldStop: () -> Boolean, onProgress: (ConvertRun.Progress) -> Unit): ConvertRun.End {
        // A single-photo run (SingleGate) finishes first; a Pause or Cancel meanwhile ends the wait.
        if (!SingleGate.gate.enterBlocking(RunGate.Who.BULK, shouldStop = { shouldStop() || cancelRequested })) return ConvertRun.End.STOPPED
        // Recovery at start or a Cancel may hold the lock for a moment; never give up the run for it.
        runLock.lock()
        var end = ConvertRun.End.STOPPED
        try {
            BuiltInRemaps.register(app)
            _state.update { it.copy(running = true, lastEnd = null) }
            end = HeicCodec().use { codec ->
                newRun(PhotoConverter(app, codec)).run({ shouldStop() || cancelRequested }) { p ->
                    _state.update { it.copy(progress = p) }
                    onProgress(p)
                }
            }
            if (cancelRequested) endCancelled()
            return end
        } finally {
            _state.update { it.copy(running = false, lastEnd = end) }
            runLock.unlock()
            SingleGate.gate.leave(RunGate.Who.BULK)
            reloadNow()
            // The file check that was held back for the run.
            afterRun?.let { (items, force) ->
                afterRun = null
                scan(items, force)
            }
        }
    }

    private fun endCancelled() {
        journal.load()?.takeIf { !it.ended }?.let { journal.ended(System.currentTimeMillis(), cancelled = true) }
        cancelRequested = false
    }

    /** Pause: the worker stops after the photo it is on; the journal keeps the place. */
    fun pause() = ConvertWork.cancel(app)

    fun resume() {
        val run = _state.value.run ?: return
        if (run.ended) return
        _state.update { it.copy(lastEnd = null) }
        ConvertWork.enqueue(app, run.options.onlyWhileCharging)
    }

    /** Cancel: no more photos; those converted stay converted (Undo all takes them back). */
    fun cancel() {
        cancelRequested = true
        ConvertWork.cancel(app)
        scope.launch {
            if (runLock.tryLock()) {
                try {
                    journal.load()?.let { if (!it.ended) newRun().recover(it) }
                    endCancelled()
                } finally {
                    runLock.unlock()
                }
            }
            reloadNow()
        }
    }

    /**
     * The next JPGs waiting for Trash, up to [ConvertPlan.DIALOG_CHUNK], for the screen to hand to `MediaActions.trash`.
     * Android lets an app trash another app's files only through its request (emulator, 12-25: a direct IS_TRASHED
     * update is refused even with media management), which needs an activity: with media management it asks nothing.
     * Checked as it is asked: a JPG whose HEIC was trashed or deleted meanwhile keeps its place (its stores go back to it).
     */
    suspend fun nextTrashBatch(): List<MediaItem> = withContext(Dispatchers.IO) {
        val run = journal.load() ?: return@withContext emptyList()
        val (ok, lost) = ConvertPlan.trashable(run.waitingForTrash(), library::state)
        if (lost.isNotEmpty()) {
            Log.i(TAG, "nextTrashBatch: ${lost.size} JPGs stay, their HEIC is gone")
            finishUndo(lost, deleteHeic = false)
            reloadNow()
        }
        ok.take(ConvertPlan.DIALOG_CHUNK).map { ConvertPlan.itemOf(it.planned) }
    }

    /** After a system Trash or Restore dialog: notes what MediaStore now says, then goes on with Undo all. */
    fun afterSystemDialog() {
        scope.launch {
            SingleGate.gate.enter(RunGate.Who.BULK)
            try {
                confirmNow()
                if (_state.value.undoing) continueUndo()
            } finally {
                SingleGate.gate.leave(RunGate.Who.BULK)
            }
        }
    }

    private fun confirmNow() {
        val run = journal.load() ?: return
        for (e in run.waitingForTrash()) {
            // A library that cannot be read says nothing: the JPG keeps waiting (never noted as in Trash by mistake).
            val known = runCatching { library.stateOrThrow(e.sourceId) }
            if (known.isSuccess && known.getOrNull() != false) journal.trashed(e.sourceId)
        }
        reloadNow()
    }

    /**
     * Undo all (plan h): JPGs still waiting get their stores back and lose their HEIC at once; JPGs in Trash come back
     * first, through [State.toRestore] and the system's request on the screen (no dialog with media management), then
     * the same. A JPG that left Trash for good keeps its HEIC: it is the only copy.
     */
    fun undoAll() {
        val s = _state.value
        if (s.running || s.run == null) return
        scope.launch {
            SingleGate.gate.enter(RunGate.Who.BULK)
            try {
                runLock.withLock {
                    _state.update { it.copy(undoing = true, undoBlocked = emptyList()) }
                    val run = journal.load() ?: return@withLock
                    finishUndo(run.waitingForTrash())
                }
                continueUndo()
            } finally {
                SingleGate.gate.leave(RunGate.Who.BULK)
            }
        }
    }

    private fun continueUndo() {
        runLock.withLock {
            val run = journal.load() ?: return
            val back = run.converted().filter { library.state(it.sourceId) == false }
            finishUndo(back)
            val left = run.converted().filter { e -> e !in back && library.state(e.sourceId) == true }.map { it.sourceId }
            _state.update { it.copy(toRestore = left, undoing = left.isNotEmpty()) }
        }
        reloadNow()
    }

    /** The JPGs of [toRestore] for the system Restore dialog, up to [ConvertPlan.DIALOG_CHUNK]. */
    fun restoreBatch(): List<MediaItem> {
        val run = _state.value.run ?: return emptyList()
        return _state.value.toRestore.take(ConvertPlan.DIALOG_CHUNK).mapNotNull { id -> run.entries[id]?.planned?.let(ConvertPlan::itemOf) }
    }

    /** Stops asking: what was put back stays put back. */
    fun stopUndo() = _state.update { it.copy(toRestore = emptyList(), undoing = false) }

    private fun finishUndo(entries: List<Entry>, deleteHeic: Boolean = true) {
        if (entries.isEmpty()) return
        val failed = newRun().undo(entries, deleteHeic)
        if (failed.isNotEmpty()) _state.update { it.copy(undoBlocked = failed) }
    }

    companion object {
        private const val TAG = "HeicConvert"
        private const val PROGRESS_EVERY = 20

        @Suppress("StaticFieldLeak") // holds the application context only, never an Activity
        @Volatile private var instance: ConvertEngine? = null

        fun get(context: Context): ConvertEngine = instance ?: synchronized(this) {
            instance ?: ConvertEngine(context.applicationContext).also { instance = it }
        }
    }
}

/** [RunPort] on MediaStore, the converter and [MediaIdRemap]. */
internal class AndroidRunPort(private val converter: PhotoConverter?, private val library: HeicLibrary) : RunPort {
    override fun current(id: Long): FileId? = library.current(id)

    override fun convert(p: Planned, preset: QualityPreset, quality: Int, allow: Allow, out: File): PhotoConverter.Outcome {
        val c = converter ?: error("convert: no converter for recovery")
        val o = c.convert(p.sourceId, p.file.size, preset, quality, allow, out)
        when (o) {
            is PhotoConverter.Outcome.Ready -> Log.i(TAG, "convert: ${p.sourceId} q=${o.quality} ssim=${"%.4f".format(o.ssim)} ${o.file.length()} of ${p.file.size} bytes, ${c.lastTimings}")
            is PhotoConverter.Outcome.Kept -> Log.i(TAG, "convert: ${p.sourceId} stays (${o.reason.name})")
        }
        return o
    }

    override fun publish(p: Planned, heic: File, onInserted: (Long) -> Unit) = library.publish(p, heic, onInserted)

    override fun verify(id: Long, width: Int, height: Int) = library.verify(id, width, height)

    override fun delete(id: Long) = library.delete(id)

    override fun trashed(id: Long) = library.stateOrThrow(id)

    override fun freeBytes() = library.freeBytes()

    // The JPGs are another app's files (the camera's): only the system's request can trash them, from the screen.
    override val canTrash: Boolean = false

    override fun trash(ids: Collection<Long>): Set<Long> = emptySet()

    // Each JSON store answers only once its write is on disk (BuiltInRemaps).
    override fun remap(changes: List<IdChange>): List<String> = MediaIdRemap.apply(changes)

    override fun storesNotReady(): List<String> = MediaIdRemap.notReady()

    private companion object {
        const val TAG = "HeicConvert"
    }
}
