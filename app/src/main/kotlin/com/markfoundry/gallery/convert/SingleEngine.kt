package com.markfoundry.gallery.convert

import android.content.ContentUris
import android.content.Context
import android.os.Process
import android.provider.MediaStore
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.actions.ActionStatus
import com.markfoundry.gallery.actions.LibraryCopies
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.OriginalWrites
import com.markfoundry.gallery.actions.ReplaceOutcome
import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.data.DateKey
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.cameraDateMs
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.data.isSet
import com.markfoundry.gallery.edit.ReplaceRules
import com.markfoundry.gallery.edit.SaveRules
import com.markfoundry.gallery.icon.IconSwitchHold
import java.io.File
import java.lang.ref.WeakReference
import java.util.EnumMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What one conversion run is asked to do: [accepted] are the warnings the owner ticked. */
class ConvertJob(val items: List<MediaItem>, val preset: QualityPreset, val fate: JpgFate, val accepted: Set<SkipReason>)

/**
 * What one compression run is asked to do. [replace] only for one photo whose original may be replaced ([hasAlpha] and
 * [hasGainmap] as the sheet saw them). [accepted]: the owner ticked what a smaller copy drops (HDR brightness, a moving part).
 */
class CompressJob(
    val items: List<MediaItem>,
    val preset: CompressPreset,
    val resize: ResizeTo,
    val save: CompressSave,
    val stripLocation: Boolean,
    val hasAlpha: Boolean,
    val hasGainmap: Boolean = false,
    val accepted: Boolean = false,
)

/**
 * Convert to HEIC and Compress for the photos the owner chose (owner request 12-25), one run at a time and never beside
 * a bulk run ([SingleGate]). Process-wide, so a run goes on when the viewer closes or the phone turns; its result comes as
 * a line with Undo in the shell's snackbar ([ActionStatus.shared]) and as an [Event] for a screen that is open. A
 * conversion is the bulk tool's per-photo loop ([ConvertRun], its own journal `single.jsonl`, its own temp folders), so a
 * crash is put right the same way; with the JPG kept nothing but the new file is touched, and with Trash the stores
 * ([MediaIdRemap]) move to the HEIC before the JPG is asked for, and go back when the owner says no ([SingleSettle]). A
 * selection keeps the process in the foreground ([SingleRunWorker]) so a long run is not lost when the app is left.
 */
class SingleEngine private constructor(private val app: Context) {
    data class State(val active: Boolean = false, val kind: SingleText.Kind? = null, val done: Int = 0, val total: Int = 0, val text: String = "")

    sealed interface Event {
        /** A run ended; [newIds] are the files it made, [message] what was said. */
        data class Finished(val kind: SingleText.Kind, val newIds: List<Long>, val message: String) : Event

        /** Something was undone: screens should read the library again. */
        data object Changed : Event
    }

    /** The estimate of one conversion. */
    sealed interface Preview {
        /** [vivid] and [gainmap]: what the HEIC would lose that the owner must accept; [hasRoom]: the phone has space for it. */
        data class Ready(
            val jpgBytes: Long,
            val heicBytes: Long,
            val quality: Int,
            val width: Int,
            val height: Int,
            val vivid: Boolean,
            val gainmap: Boolean = false,
            val hasRoom: Boolean = true,
        ) : Preview

        data class NotSmaller(val jpgBytes: Long, val heicBytes: Long) : Preview

        data class Stays(val reason: SkipReason) : Preview

        data class Refused(val why: RunGate.Entry) : Preview
    }

    /** The estimate of one compression, or why there is none. */
    sealed interface Measured {
        data class Bytes(val bytes: Long) : Measured

        data object TooBig : Measured

        /** The decoder could not read the photo (truncated or damaged): the sheet says so. */
        data object Unreadable : Measured

        /** The photo is gone (deleted, trashed) or the app may no longer open it. */
        data object Gone : Measured

        /** Something else failed (the encoder, the provider): nothing is known about the photo. */
        data object Failed : Measured

        data class Refused(val why: RunGate.Entry) : Measured
    }

    /** Threads of the engine's own, at background priority for good: the work never competes with the screen. */
    private val dispatcher = Executors.newFixedThreadPool(WORK_THREADS) { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "single-convert").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> Log.e(TAG, "scope: failed", e) })
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = EVENT_BUFFER)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    private val gate = SingleGate.gate
    private val journal = ConvertJournal(File(File(app.noBackupFilesDir, ConvertFiles.DIR), JOURNAL))
    private val library = HeicLibrary(app)
    private val inspector = SingleInspector(app)
    private val compressor = SingleCompressor(app)
    private val previewLock = Mutex()
    private val runDir get() = File(ConvertFiles.temp(app), RUN_DIR).apply { mkdirs() }
    private val previewDir get() = File(ConvertFiles.temp(app), PREVIEW_DIR).apply { mkdirs() }

    private var actionsRef: WeakReference<MediaActions>? = null
    private val actions: MediaActions? get() = actionsRef?.get()
    @Volatile private var cancelRequested = false
    @Volatile private var cached: Cached? = null
    @Volatile private var previewEpoch = 0
    private var job: Job? = null

    /** What a photo's date needs after the run, kept in memory for the run's photos (a restart settles without it). */
    private class DateInfo(val source: DateSource, val takenMs: Long, val fileDated: Boolean)

    private val dates = ConcurrentHashMap<Long, DateInfo>()

    /**
     * The screen's [MediaActions], for the system's Trash and Restore requests and for replacing an original. Held weakly: a
     * screen that is gone is not kept alive, and a Trash request with nobody to ask fails at once instead of waiting.
     */
    fun bind(actions: MediaActions) {
        if (actionsRef?.get() === actions) return
        actionsRef = WeakReference(actions)
        actions.onAnswered = { onAnswered() }
    }

    init {
        scope.launch { recoverLeftovers() }
    }

    // --- looking before leaping -----------------------------------------------------------------------------

    /** The reason a run cannot start now, or null. */
    fun refusal(): RunGate.Entry? = when (gate.heldBy) {
        RunGate.Who.BULK -> RunGate.Entry.BULK_RUNNING
        RunGate.Who.SINGLE -> RunGate.Entry.ALREADY_RUNNING
        null -> null
    }

    /** Whether this phone can make HEIC (the bulk tool's self-test, kept per app version). */
    fun heicSupport(): ConvertEngine.Support = ConvertEngine.get(app).state.value.support

    /** Each photo's findings, read off the main thread at background priority. */
    suspend fun assess(items: List<MediaItem>, fate: JpgFate): Map<Long, SingleRules.Assessment> = withContext(dispatcher) {
        items.associate { it.id to SingleRules.assess(inspector.facts(it), fate) }
    }

    /**
     * The HEIC really made at [preset]'s start quality and checked, for the size the sheet shows; the file is kept (in
     * the cache) so Convert at the same setting does not encode twice, and the same estimate is handed back until the photo, the
     * quality or the warnings change. [accepted]: the warnings of this photo, as if ticked.
     */
    suspend fun preview(item: MediaItem, preset: QualityPreset, accepted: Set<SkipReason>): Preview = previewLock.withLock {
        withContext(dispatcher) {
            val key = PreviewKey(item.id, preset, FileId(item.name, item.relativePath, item.sizeBytes), item.modifiedSec, accepted)
            cached?.takeIf { it.key == key && it.result.file.isFile }?.let { return@withContext it.preview }
            val entry = gate.tryEnter(RunGate.Who.SINGLE)
            if (entry != RunGate.Entry.ENTERED) return@withContext Preview.Refused(entry)
            val epoch = previewEpoch
            try {
                dropPreview()
                val out = File(previewDir, "${item.id}.heic")
                HeicCodec().use { codec ->
                    when (val r = SingleConverter(app, codec).convert(item.id, item.sizeBytes, preset, accepted, requireVividAccepted = false, out = out)) {
                        is SingleConverter.Result.Ready -> {
                            val ready = Preview.Ready(item.sizeBytes, r.file.length(), r.quality, r.width, r.height, r.vivid, r.gainmap, SingleSize.hasRoom(library.freeBytes(), r.file.length()))
                            // A sheet that closed meanwhile has no use for it: the file goes now, not at the next preview.
                            if (epoch == previewEpoch) cached = Cached(key, r, ready) else r.file.delete()
                            ready
                        }
                        is SingleConverter.Result.Stays ->
                            if (r.reason == SkipReason.TOO_LITTLE_GAIN && r.heicBytes != null) Preview.NotSmaller(item.sizeBytes, r.heicBytes) else Preview.Stays(r.reason)
                    }
                }
            } finally {
                gate.leave(RunGate.Who.SINGLE)
            }
        }
    }

    /** How [item] can be compressed, or null when "Compress..." is not offered for it. */
    suspend fun compressFacts(item: MediaItem): CompressFacts? = withContext(dispatcher) { compressor.facts(item) }

    /** The facts of every photo of a selection, so the sheet's ticks and notes cover each of them and not only the first. */
    suspend fun compressFactsAll(items: List<MediaItem>): List<CompressFacts?> = withContext(dispatcher) { items.map { compressor.facts(it) } }

    fun compressSession(item: MediaItem, facts: CompressFacts) = compressor.session(item, facts)

    /** The size [session] makes at [preset] and [resize], made under the gate like every other encode. */
    suspend fun measure(session: SingleCompressor.CompressSession, preset: CompressPreset, resize: ResizeTo): Measured {
        val entry = gate.enterUnlessOtherSide(RunGate.Who.SINGLE, MEASURE_WAIT_MS)
        if (entry != RunGate.Entry.ENTERED) return Measured.Refused(entry)
        try {
            return guardedMeasure(onFailure = { Log.w(TAG, "measure: no size", it) }) { session.estimate(preset, resize) }
        } finally {
            gate.leave(RunGate.Who.SINGLE)
        }
    }

    fun replaceBlock(item: MediaItem, facts: CompressFacts, hasAlpha: Boolean, hasGainmap: Boolean = false, stripLocation: Boolean = false) =
        compressor.replaceBlock(item, facts, hasAlpha, hasGainmap, stripLocation)

    /** Deletes the kept estimate file (the sheet closed), off the main thread. A run that is going has its own: it is left alone. */
    fun discardPreview() {
        previewEpoch++
        scope.launch {
            previewLock.withLock { if (!_state.value.active) dropPreview() }
        }
    }

    private fun dropPreview() {
        cached = null
        previewDir.listFiles()?.forEach { it.delete() }
    }

    private class PreviewKey(val id: Long, val preset: QualityPreset, val file: FileId, val modifiedSec: Long, val accepted: Set<SkipReason>) {
        override fun equals(other: Any?) = other is PreviewKey && id == other.id && preset == other.preset && file == other.file && modifiedSec == other.modifiedSec && accepted == other.accepted

        override fun hashCode() = id.hashCode() * 31 + preset.hashCode()
    }

    private class Cached(val key: PreviewKey, val result: SingleConverter.Result.Ready, val preview: Preview.Ready)

    // --- runs ----------------------------------------------------------------------------------------------

    /** Stops after the photo that is being made, or stops waiting for the system's Trash dialog. */
    fun cancel() {
        cancelRequested = true
    }

    /** Starts a conversion. False (with the reason said in the snackbar) when another run, or a bulk one, is on. */
    fun startConvert(request: ConvertJob): Boolean {
        if (request.fate == JpgFate.TRASH && actions == null) {
            say(SingleText.NO_ACTIONS)
            return false
        }
        return start(SingleText.Kind.CONVERT, request.items.size) { runConvert(request) }
    }

    fun startCompress(request: CompressJob): Boolean = start(SingleText.Kind.COMPRESS, request.items.size) { runCompress(request) }

    private fun start(kind: SingleText.Kind, total: Int, body: suspend () -> Unit): Boolean {
        val entry = gate.tryEnter(RunGate.Who.SINGLE)
        if (entry != RunGate.Entry.ENTERED) {
            say(entry.text.orEmpty())
            return false
        }
        cancelRequested = false
        _state.value = State(true, kind, 0, total, SingleText.progress(kind, 0, total))
        job = scope.launch {
            try {
                body()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "start: $kind failed", e)
                say(if (kind == SingleText.Kind.CONVERT) SingleText.CONVERT_FAILED else SingleText.COMPRESS_FAILED)
            } finally {
                _state.value = State()
                gate.leave(RunGate.Who.SINGLE)
            }
        }
        // A selection keeps the process in the foreground, so leaving the app does not end it half way.
        if (total >= WORKER_FROM) SingleRunWorker.enqueue(app)
        return true
    }

    private fun progress(kind: SingleText.Kind, done: Int, total: Int, text: String = SingleText.progress(kind, done, total)) {
        _state.update { it.copy(done = done, total = total, text = text) }
    }

    private fun say(text: String, action: String? = null, onAction: () -> Unit = {}) {
        if (text.isEmpty()) return
        ActionStatus.shared?.message(text, action, onAction)
    }

    private suspend fun runConvert(request: ConvertJob) {
        BuiltInRemaps.register(app)
        // What the last run left undone is put right first: a new journal would forget a file the app made.
        if (!settleLeftovers(answered = true)) {
            say(SingleText.LEFTOVERS)
            return
        }
        val stays = EnumMap<SkipReason, Int>(SkipReason::class.java)
        val planned = ArrayList<Planned>()
        val reusable = cached?.takeIf { c -> request.items.any { it.id == c.key.id && it.modifiedSec == c.key.modifiedSec } }
        for (item in request.items) {
            val a = SingleRules.assess(inspector.facts(item), request.fate)
            if (!a.ready(request.accepted)) {
                val why = a.blocks.firstOrNull()?.reason ?: a.accepts.first { it.reason !in request.accepted }.reason
                stays[why] = (stays[why] ?: 0) + 1
                continue
            }
            val fileDated = a.notes.any { it.reason == SkipReason.NO_OWN_DATE }
            dates[item.id] = DateInfo(item.dateSource, item.takenMs, fileDated)
            // The HEIC's own date: the old file's when it has none of its own, or the date set in Photos when the stores stay on the JPG.
            val keep = fileDated || (request.fate == JpgFate.KEEP && item.dateSource.isSet)
            planned += Planned(item.id, FileId(item.name, item.relativePath, item.sizeBytes), item.width, item.height, if (keep) item.takenMs else item.cameraDateMs, item.favorite)
        }
        var end = ConvertRun.End.DONE
        if (planned.isNotEmpty()) {
            journal.begin(UUID.randomUUID().toString(), System.currentTimeMillis(), RunOptions(request.preset, includePortraits = true, onlyOlderThanWeek = false, onlyWhileCharging = false, includeUltraHdr = SkipReason.ULTRA_HDR in request.accepted, includeExtraImages = SkipReason.EXTRA_IMAGES in request.accepted, trimOddSizes = SkipReason.ODD_SIZE in request.accepted), planned)
            journal.quality(request.preset.start)
            val dir = runDir.also { d -> d.listFiles()?.forEach { it.delete() } }
            end = HeicCodec().use { codec ->
                val port = ConvertPort(SingleConverter(app, codec), request.fate, request.accepted, reusable)
                ConvertRun(journal, port, dir, log = { Log.i(TAG, it) }).run({ cancelRequested }) { p -> progress(SingleText.Kind.CONVERT, p.done, p.total) }
            }
        }
        val run = journal.load()
        val made = run?.entries?.values?.filter { it.step == Step.REMAPPED || it.step == Step.TRASHED }.orEmpty()
        val madeIds = made.mapTo(HashSet()) { it.sourceId }
        for (p in planned) if (p.sourceId !in madeIds) dates.remove(p.sourceId)
        run?.entries?.values?.forEach { e -> if (e.step == Step.KEPT) e.reason?.let { stays[it] = (stays[it] ?: 0) + 1 } }
        dropPreview()

        // The JPGs: asked for here, once, and settled on what the system really did.
        val port = SettlePort()
        val waiting = made.filter { it.step == Step.REMAPPED }
        val outcome = if (request.fate == JpgFate.TRASH && waiting.isNotEmpty()) {
            val answered = askTrash(waiting).settlesAsAnswered
            SingleSettle.settle(waiting, answered, port)
        } else {
            // Kept: the stores stayed on the JPG, so a date that only the HEIC lacks is kept for it.
            for (e in made) port.keepDate(e, onJpg = true)
            null
        }
        val after = journal.load()
        if (after != null && SingleSettle.journalDone(after.entries.values, request.fate)) journal.file.delete()

        val declinedIds = outcome?.declined?.mapTo(HashSet()) { it.sourceId }.orEmpty()
        val dones = made.mapNotNull { e ->
            e.remapChange()?.let { SingleDone.Converted(it, request.fate, storesOnHeic = request.fate == JpgFate.TRASH && e.sourceId !in declinedIds) }
        }
        val tally = SingleText.ConvertTally(
            converted = made.size,
            before = made.sumOf { it.planned.file.size },
            after = made.sumOf { it.target?.size ?: 0L },
            name = made.singleOrNull()?.target?.name,
            stays = stays,
            fate = request.fate,
            trashed = outcome?.trashed?.size ?: 0,
            declined = declinedIds.size,
            pending = outcome?.pending?.size ?: 0,
            stuck = outcome?.stuck?.size ?: 0,
            cancelled = end == ConvertRun.End.STOPPED && cancelRequested,
            noSpace = end == ConvertRun.End.NO_SPACE,
            notReady = end == ConvertRun.End.NOT_READY,
        )
        finish(SingleText.Kind.CONVERT, SingleText.convertResult(tally), made.mapNotNull { it.newId }, dones, emptyMap())
    }

    /** Applies a HEIC's date rule and ends a photo in the journal, for [SingleSettle]. */
    private inner class SettlePort : SingleSettle.Port {
        override fun inTrash(sourceId: Long) = library.stateOrThrow(sourceId)

        override fun reverse(change: IdChange): Boolean {
            val failed = MediaIdRemap.apply(listOf(change))
            BuiltInRemaps.flush()
            if (failed.isNotEmpty()) Log.w(TAG, "reverse: ${change.newId} not moved back in $failed")
            return failed.isEmpty()
        }

        override fun keepDate(e: Entry, onJpg: Boolean) {
            val info = dates.remove(e.sourceId) ?: return
            val keep = SingleDates.forConvert(info.source, info.takenMs, info.fileDated, onJpg) ?: return
            val id = e.newId ?: return
            val t = e.target ?: return
            DateOverrideStore.get(app).setKeys(listOf(DateKey(id, t.path, t.name, t.size) to keep.ms), estimated = if (keep.estimated) setOf(id) else emptySet())
        }

        override fun finish(sourceId: Long, fate: SingleSettle.Fate) {
            when (fate) {
                SingleSettle.Fate.DECLINED -> journal.kept(sourceId, SkipReason.NOT_SAVED)
                else -> journal.trashed(sourceId)
            }
        }
    }

    /**
     * Asks the system to move the JPGs to Trash and waits for the answer: the owner may take a while, so up to
     * [TrashWait.TIMEOUT_MS], and a moment after the dialog is answered ([TrashWait.AFTER_ANSWER_MS]) so "Deny" does not leave the
     * sheet waiting. The counter read is the asking screen's own: another screen's dialogs do not count as the answer.
     */
    private suspend fun askTrash(waiting: List<Entry>): TrashWait.End {
        val a = actions ?: return TrashWait.End.NOT_ASKED
        progress(SingleText.Kind.CONVERT, waiting.size, waiting.size, "Waiting for Trash")
        val seen = a.answered
        withContext(Dispatchers.Main) { a.trash(waiting.map { ConvertPlan.itemOf(it.planned) }) }
        return awaitTrash(waiting.map { it.sourceId }, wanted = true, a, seen, cancellable = true)
    }

    private suspend fun awaitTrash(ids: List<Long>, wanted: Boolean, asked: MediaActions, seen: Int, cancellable: Boolean): TrashWait.End {
        val wait = TrashWait(System.currentTimeMillis())
        while (true) {
            val all = ids.all { library.state(it) == wanted }
            wait.poll(System.currentTimeMillis(), all, asked.answered > seen, cancellable && cancelRequested)?.let { return it }
            delay(TRASH_POLL_MS)
        }
    }

    /** [RunPort] for [ConvertRun] on a photo the owner chose; the cached estimate is used instead of encoding again. */
    private inner class ConvertPort(
        private val converter: SingleConverter?,
        private val fate: JpgFate,
        private val accepted: Set<SkipReason>,
        private var reusable: Cached?,
    ) : RunPort {
        override fun current(id: Long) = library.current(id)

        override fun convert(p: Planned, preset: QualityPreset, quality: Int, allow: Allow, out: File): PhotoConverter.Outcome {
            val c = converter ?: error("convert: no converter for recovery")
            val have = reusable?.takeIf { it.key.id == p.sourceId && it.key.preset == preset && it.key.file == p.file && it.result.file.isFile }
            if (have != null) {
                reusable = null
                cached = null
                val r = have.result
                if (r.vivid && SkipReason.VIVID_COLOURS !in accepted) {
                    r.file.delete()
                    return PhotoConverter.Outcome.Kept(SkipReason.VIVID_COLOURS)
                }
                SingleRules.gainMapVerdict(r.gainmap, required = true, accepted)?.let {
                    r.file.delete()
                    return PhotoConverter.Outcome.Kept(it)
                }
                return PhotoConverter.Outcome.Ready(r.file, r.quality, r.ssim, r.width, r.height, portrait = false)
            }
            return when (val r = c.convert(p.sourceId, p.file.size, preset, accepted, requireVividAccepted = true, out = out)) {
                is SingleConverter.Result.Ready -> PhotoConverter.Outcome.Ready(r.file, r.quality, r.ssim, r.width, r.height, portrait = false)
                is SingleConverter.Result.Stays -> PhotoConverter.Outcome.Kept(r.reason)
            }
        }

        override fun publish(p: Planned, heic: File, onInserted: (Long) -> Unit) = library.publish(p, heic, onInserted)

        override fun verify(id: Long, width: Int, height: Int) = library.verify(id, width, height)

        override fun delete(id: Long) = library.delete(id)

        override fun trashed(id: Long) = library.stateOrThrow(id)

        // A single photo keeps a smaller margin free than the bulk run's: the run's check is made the same as the sheet's.
        override fun freeBytes() = SingleSize.runFree(library.freeBytes())

        // The JPGs are another app's files: only the system's request, asked for here after the run, can move them.
        override val canTrash: Boolean = false

        override fun trash(ids: Collection<Long>): Set<Long> = emptySet()

        // With the JPG kept the stores stay on it; only Trash moves them to the HEIC (and a declined Trash moves them back).
        override fun remap(changes: List<IdChange>): List<String> {
            if (fate == JpgFate.KEEP) return emptyList()
            val failed = MediaIdRemap.apply(changes)
            BuiltInRemaps.flush()
            return failed
        }

        // A store that cannot take a photo's data over now (the tags, while their file cannot be read) stops a Trash run before an encode is spent.
        override fun storesNotReady(): List<String> = if (fate == JpgFate.KEEP) emptyList() else MediaIdRemap.notReady()
    }

    // --- compress ------------------------------------------------------------------------------------------

    private suspend fun runCompress(request: CompressJob) {
        val dones = ArrayList<SingleDone>()
        val newIds = ArrayList<Long>()
        var before = 0L
        var after = 0L
        var notSmaller = 0
        var stayed = 0
        var failed = 0
        var cancelled = false
        var lastName: String? = null
        val dir = runDir
        for ((i, item) in request.items.withIndex()) {
            if (cancelRequested) {
                cancelled = true
                break
            }
            progress(SingleText.Kind.COMPRESS, i, request.items.size)
            val facts = compressor.facts(item)
            if (facts == null) {
                // A HEIC or a GIF in the selection is not a failure: Compress does not work on it and it stays as it was.
                if (CompressPlan.offered(item.mime)) failed++ else stayed++
                continue
            }
            // What the sheet's tick covers: HDR brightness and a moving part dropped from a copy. An animated picture is never made a still.
            if (facts.animated || (!request.accepted && (facts.features.ultraHdr || facts.features.motionPhoto))) {
                stayed++
                continue
            }
            val tmp = File(dir, "compress-${item.id}.${facts.ext}")
            try {
                val rendered = try {
                    compressor.render(item, facts, request.preset, request.resize, request.stripLocation, forReplace = request.save == CompressSave.REPLACE, out = tmp)
                } catch (e: OutOfMemoryError) {
                    null
                } catch (e: Exception) {
                    Log.w(TAG, "runCompress: ${item.id} could not be written", e)
                    null
                }
                if (rendered == null) {
                    failed++
                    continue
                }
                // A gain map only the decoder found was dropped on the way: the photo stays as it was unless the owner accepted that for a copy.
                if (rendered.hadGainmap && (!request.accepted || request.save == CompressSave.REPLACE)) {
                    stayed++
                    continue
                }
                if (cancelRequested) {
                    cancelled = true
                    break
                }
                val size = tmp.length()
                if (SingleSize.compressVerdict(item.sizeBytes, size) is SingleSize.Verdict.NotSmaller) {
                    notSmaller++
                    continue
                }
                if (!SingleSize.hasRoom(library.freeBytes(), size)) {
                    failed++
                    continue
                }
                val done = if (request.save == CompressSave.REPLACE) replaceOriginal(item, facts, request, tmp) else saveCopy(item, facts, tmp, rendered.exifCarried)
                if (done == null) {
                    failed++
                    continue
                }
                dones += done.first
                done.second?.let { newIds += it }
                lastName = done.third
                before += item.sizeBytes
                after += size
            } finally {
                tmp.delete()
            }
        }
        val text = SingleText.compressResult(dones.size, before, after, lastName.takeIf { dones.size == 1 }, notSmaller, stayed, failed, cancelled)
        finish(SingleText.Kind.COMPRESS, text, newIds, dones, replaced = request.items.associateBy { it.id })
    }

    /** The compressed [file] as a new photo next to [item], on its volume: the SingleDone, its id and its name; null when it could not be saved. */
    private fun saveCopy(item: MediaItem, facts: CompressFacts, file: File, exifCarried: Boolean): Triple<SingleDone, Long?, String>? {
        val folder = SaveRules.targetFolder(item.relativePath)
        val stem = item.name.substringBeforeLast('.').replace(Regex("""_compressed\d*$""", RegexOption.IGNORE_CASE), "")
        val name = SingleNames.compressed(item.name, facts.kind, namesLike(folder, stem), facts.ext)
        val mime = when (facts.ext) {
            "jpg" -> "image/jpeg"
            "png" -> "image/png"
            else -> "image/webp"
        }
        val collection = MediaStore.Images.Media.getContentUri(library.volumeOf(item.id))
        val uri = LibraryCopies.insert(app, collection, name, mime, listOf(folder), item.fileDateMs, file) ?: return null
        val id = ContentUris.parseId(uri)
        val row = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE)
        val key = app.contentResolver.query(uri, row, null, null)?.use { c -> if (c.moveToFirst()) DateKey(id, c.getString(1) ?: folder, c.getString(0) ?: name, c.getLong(2)) else null }
        // A date the copy cannot carry itself (the file's times, one set in Photos, a camera date the EXIF could not take) is kept in Photos.
        val keep = SingleDates.forCopy(item.dateSource, item.takenMs, exifCarried)
        if (key != null && keep != null) DateOverrideStore.get(app).setKeys(listOf(key to keep.ms), estimated = if (keep.estimated) setOf(id) else emptySet())
        return Triple(SingleDone.CompressedCopy(id), id, key?.name ?: name)
    }

    private fun namesLike(folder: String, stem: String): List<String> {
        val args = android.os.Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(folder, "${stem}_compressed%"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val names = ArrayList<String>()
        app.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), args, null)
            ?.use { c -> while (c.moveToNext()) c.getString(0)?.let(names::add) }
        return names
    }

    private suspend fun replaceOriginal(item: MediaItem, facts: CompressFacts, request: CompressJob, file: File): Triple<SingleDone, Long?, String>? {
        val writes: OriginalWrites = actions?.originals ?: return null
        if (compressor.replaceBlock(item, facts, request.hasAlpha, request.hasGainmap, request.stripLocation) != null) return null
        return when (val out = writes.replace(item, file)) {
            is ReplaceOutcome.Replaced -> {
                // A photo dated only by its file's last change keeps that date in Photos (a replace would make it "today").
                ReplaceRules.keepDate(item)?.let { ms -> DateOverrideStore.get(app).set(listOf(item to ms), estimated = setOf(item.id)) }
                Triple(SingleDone.CompressedReplace(item.id), null, item.name)
            }
            else -> {
                Log.w(TAG, "replaceOriginal: ${item.id} not replaced: $out")
                null
            }
        }
    }

    // --- the end of a run -----------------------------------------------------------------------------------

    private fun finish(kind: SingleText.Kind, text: String, newIds: List<Long>, dones: List<SingleDone>, replaced: Map<Long, MediaItem>) {
        _events.tryEmit(Event.Finished(kind, newIds, text))
        say(text, if (dones.isEmpty()) null else ActionStatus.UNDO) { scope.launch { undo(dones, replaced) } }
    }

    /**
     * Takes a finished run back, in the order that always leaves one picture ([SingleUndo]), and not beside another run. The whole Undo holds the
     * icon switch: it can need the system's Restore dialog (the JPGs out of Trash) and its write dialog (an original put back), which only the
     * activity can show (docs/ICON.md).
     */
    suspend fun undo(dones: List<SingleDone>, replaced: Map<Long, MediaItem> = emptyMap()): Unit = IconSwitchHold.during("undo convert or compress") {
        if (!gate.enter(RunGate.Who.SINGLE, UNDO_WAIT_MS)) {
            say(SingleText.UNDO_BUSY)
            return@during
        }
        try {
            val report = SingleUndo.run(SingleUndo.plan(dones), UndoPort(replaced))
            _events.tryEmit(Event.Changed)
            say(report.text)
        } finally {
            gate.leave(RunGate.Who.SINGLE)
        }
    }

    private inner class UndoPort(private val replaced: Map<Long, MediaItem>) : SingleUndo.Port {
        override fun inTrash(id: Long) = library.state(id)

        override suspend fun restoreAll(ids: List<Long>) {
            val a = actions ?: return
            val seen = a.answered
            val items = ids.map { id -> ConvertPlan.itemOf(Planned(id, library.current(id) ?: FileId("", "", 0), 0, 0, 0, false)) }
            withContext(Dispatchers.Main) { a.restore(items) }
            awaitTrash(ids, wanted = false, a, seen, cancellable = false)
        }

        override fun reverseRemap(change: IdChange): Boolean {
            BuiltInRemaps.register(app)
            val failed = MediaIdRemap.apply(listOf(change))
            if (failed.isNotEmpty()) {
                // The HEIC stays, so the stores that did move back must follow it again, as Undo all of the bulk tool does.
                Log.w(TAG, "reverseRemap: ${change.newId} not moved back in $failed")
                MediaIdRemap.apply(listOf(change.reversed()))
            }
            BuiltInRemaps.flush()
            return failed.isEmpty()
        }

        override fun delete(id: Long): Boolean {
            DateOverrideStore.get(app).forget(setOf(id))
            return library.delete(id)
        }

        override suspend fun putOriginalBack(id: Long): SingleUndo.PutBack {
            val item = replaced[id] ?: return SingleUndo.PutBack.FAILED
            val writes = actions?.originals ?: return SingleUndo.PutBack.FAILED
            // Inside the hold of the whole Undo (undo): the system write dialog it can need shows from the activity.
            return when (val r = writes.undoReplace(item)) {
                is ReplaceOutcome.Replaced -> if (r.pastEarlierReplace) SingleUndo.PutBack.DONE_WITH_LATER else SingleUndo.PutBack.DONE
                is ReplaceOutcome.Failed -> if (r.problem == ReplaceProblem.ORIGINAL_SAVED_AS_COPY) SingleUndo.PutBack.SAVED_AS_COPY else SingleUndo.PutBack.FAILED
                else -> SingleUndo.PutBack.FAILED
            }
        }
    }

    // --- what a restart or a late answer leaves ----------------------------------------------------------------

    /** The owner answered a system dialog of the screen: a Trash request that timed out is settled a moment later, when MediaStore shows the answer. */
    private fun onAnswered() {
        scope.launch {
            delay(TrashWait.AFTER_ANSWER_MS)
            if (gate.tryEnter(RunGate.Who.SINGLE) != RunGate.Entry.ENTERED) return@launch
            try {
                if (settleLeftovers(answered = true)) _events.tryEmit(Event.Changed)
            } finally {
                gate.leave(RunGate.Who.SINGLE)
            }
        }
    }

    /**
     * Puts right what the journal still holds, under the gate: a HEIC row made but not published is deleted, one published but not
     * confirmed has its remap reversed and goes, a JPG that waits for Trash is settled on what the library says ([SingleSettle]).
     * True when nothing is left undone; the journal is deleted then and only then. [announce]: a start after a crash tells what happened.
     */
    private fun settleLeftovers(answered: Boolean, announce: Boolean = false): Boolean {
        val run = journal.load() ?: return true
        BuiltInRemaps.register(app)
        return try {
            ConvertRun(journal, ConvertPort(null, JpgFate.TRASH, emptySet(), null), runDir, log = { Log.i(TAG, it) }).recover(run)
            val outcome = SingleSettle.settle(journal.load()?.waitingForTrash().orEmpty(), answered, SettlePort())
            val last = journal.load()
            val clean = last == null || (SingleSettle.journalDone(last.entries.values, JpgFate.TRASH) && ConvertJournal.recovery(last).isEmpty())
            if (clean) journal.file.delete()
            if (announce) {
                val done = run.entries.values.count { it.step == Step.REMAPPED || it.step == Step.TRASHED }
                val notReached = run.todo().size
                if ((!run.ended && (done > 0 || notReached > 0)) || outcome.declined.isNotEmpty()) {
                    SingleNotifications.interrupted(app, SingleText.interrupted(done, notReached, outcome.declined.size))
                }
            }
            clean
        } catch (e: Exception) {
            Log.w(TAG, "settleLeftovers: failed", e)
            false
        }
    }

    /** At the start of the process: a run the app died in the middle of is put right like the bulk tool's, once nothing else is working. */
    private suspend fun recoverLeftovers() {
        gate.enter(RunGate.Who.SINGLE)
        try {
            settleLeftovers(answered = true, announce = true)
            dropPreview()
            runDir.listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "recoverLeftovers: failed", e)
        } finally {
            gate.leave(RunGate.Who.SINGLE)
        }
    }

    companion object {
        private const val TAG = "SingleEngine"
        private const val JOURNAL = "single.jsonl"
        private const val RUN_DIR = "single"
        private const val PREVIEW_DIR = "single-preview"
        private const val EVENT_BUFFER = 8
        private const val TRASH_POLL_MS = 500L
        private const val WORK_THREADS = 2
        private const val UNDO_WAIT_MS = 60_000L

        /** How long an estimate waits for the one of an older setting that is still ending (one encode, slow on a busy phone). */
        private const val MEASURE_WAIT_MS = 15_000L

        /** From this many photos the run also keeps the process in the foreground ([SingleRunWorker]). */
        const val WORKER_FROM = 3

        @Suppress("StaticFieldLeak") // holds the application context only, never an Activity
        @Volatile private var instance: SingleEngine? = null

        fun get(context: Context): SingleEngine = instance ?: synchronized(this) {
            instance ?: SingleEngine(context.applicationContext).also { instance = it }
        }
    }
}
