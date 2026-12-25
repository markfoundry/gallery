package com.markfoundry.gallery.convert

import android.content.ContentUris
import android.content.Context
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import com.markfoundry.gallery.actions.LibraryCopies
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.ActionStatus
import com.markfoundry.gallery.actions.OriginalWrites
import com.markfoundry.gallery.actions.ReplaceOutcome
import com.markfoundry.gallery.data.DateKey
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.cameraDateMs
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.data.isSet
import com.markfoundry.gallery.edit.ReplaceRules
import com.markfoundry.gallery.edit.SaveRules
import java.io.File
import java.util.EnumMap
import java.util.UUID
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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

/** What one compression run is asked to do. [replace] only for one photo whose original may be replaced ([hasAlpha] as the sheet saw it). */
class CompressJob(
    val items: List<MediaItem>,
    val preset: CompressPreset,
    val resize: ResizeTo,
    val save: CompressSave,
    val stripLocation: Boolean,
    val hasAlpha: Boolean,
)

/**
 * Convert to HEIC and Compress for the photos the owner chose (owner request 12-25), one run at a time and never beside
 * a bulk run ([SingleGate]). Process-wide, so a run goes on when the viewer closes or the phone turns; its result comes as
 * a line with Undo in the shell's snackbar ([ActionStatus.shared]) and as an [Event] for a screen that is open. A
 * conversion is the bulk tool's per-photo loop ([ConvertRun], its own journal `single.jsonl`, its own temp folders), so a
 * crash is put right the same way; with the JPG kept nothing but the new file is touched, and with Trash the stores
 * ([MediaIdRemap]) move to the HEIC only for a JPG that Android then really trashed.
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
        data class Ready(val jpgBytes: Long, val heicBytes: Long, val quality: Int, val width: Int, val height: Int, val vivid: Boolean) : Preview

        data class NotSmaller(val jpgBytes: Long, val heicBytes: Long) : Preview

        data class Stays(val reason: SkipReason) : Preview

        data class Refused(val why: RunGate.Entry) : Preview
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e(TAG, "scope: failed", e) })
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

    @Volatile private var actions: MediaActions? = null
    @Volatile private var cancelRequested = false
    @Volatile private var cached: Cached? = null
    private var job: Job? = null

    /** The screen's [MediaActions], for the system's Trash and Restore requests and for replacing an original. */
    fun bind(actions: MediaActions) {
        this.actions = actions
    }

    init {
        scope.launch { recoverLeftovers() }
    }

    // --- looking before leaping -----------------------------------------------------------------------------

    /** The reason a run cannot start now, or null. */
    fun refusal(): RunGate.Entry? = when {
        bulkBusy() -> RunGate.Entry.BULK_RUNNING
        gate.busy -> RunGate.Entry.ALREADY_RUNNING
        else -> null
    }

    private fun bulkBusy(): Boolean = ConvertEngine.get(app).state.value.let { RunGate.bulkBusy(it.running, it.estimatingPreset != null, it.undoing) }

    /** Whether this phone can make HEIC (the bulk tool's self-test, kept per app version). */
    fun heicSupport(): ConvertEngine.Support = ConvertEngine.get(app).state.value.support

    /** Each photo's findings, read off the main thread at background priority. */
    suspend fun assess(items: List<MediaItem>, fate: JpgFate): Map<Long, SingleRules.Assessment> = withContext(Dispatchers.IO) {
        background {
            items.associate { it.id to SingleRules.assess(inspector.facts(it), fate) }
        }
    }

    /**
     * The HEIC really made at [preset]'s start quality and checked, for the size the sheet shows; the file is kept (in
     * the cache) so Convert at the same setting does not encode twice. [accepted]: the warnings of this photo, as if ticked.
     */
    suspend fun preview(item: MediaItem, preset: QualityPreset, accepted: Set<SkipReason>): Preview = previewLock.withLock {
        withContext(Dispatchers.IO) {
            val entry = gate.tryEnter(bulkBusy())
            if (entry != RunGate.Entry.ENTERED) return@withContext Preview.Refused(entry)
            try {
                background {
                    dropPreview()
                    val out = File(previewDir, "${item.id}.heic")
                    HeicCodec().use { codec ->
                        when (val r = SingleConverter(app, codec).convert(item.id, item.sizeBytes, preset, accepted, requireVividAccepted = false, out = out)) {
                            is SingleConverter.Result.Ready -> {
                                cached = Cached(item.id, preset, FileId(item.name, item.relativePath, item.sizeBytes), r)
                                Preview.Ready(item.sizeBytes, r.file.length(), r.quality, r.width, r.height, r.vivid)
                            }
                            is SingleConverter.Result.Stays ->
                                if (r.reason == SkipReason.TOO_LITTLE_GAIN && r.heicBytes != null) Preview.NotSmaller(item.sizeBytes, r.heicBytes) else Preview.Stays(r.reason)
                        }
                    }
                }
            } finally {
                gate.leave()
            }
        }
    }

    /** How [item] can be compressed, or null when "Compress..." is not offered for it. */
    suspend fun compressFacts(item: MediaItem): CompressFacts? = withContext(Dispatchers.IO) { compressor.facts(item) }

    fun compressSession(item: MediaItem, facts: CompressFacts) = compressor.session(item, facts)

    fun replaceBlock(item: MediaItem, facts: CompressFacts, hasAlpha: Boolean) = compressor.replaceBlock(item, facts, hasAlpha)

    /** Deletes the kept estimate file (the sheet closed). A run that is going has its own: it is left alone. */
    fun discardPreview() {
        if (_state.value.active) return
        dropPreview()
    }

    private fun dropPreview() {
        cached = null
        previewDir.listFiles()?.forEach { it.delete() }
    }

    private class Cached(val id: Long, val preset: QualityPreset, val file: FileId, val result: SingleConverter.Result.Ready)

    private inline fun <T> background(block: () -> T): T {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            return block()
        } finally {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
        }
    }

    // --- runs ----------------------------------------------------------------------------------------------

    fun cancel() {
        cancelRequested = true
    }

    /** Starts a conversion. False (with the reason said in the snackbar) when another run, or a bulk one, is on. */
    fun startConvert(request: ConvertJob): Boolean = start(SingleText.Kind.CONVERT, request.items.size) { runConvert(request) }

    fun startCompress(request: CompressJob): Boolean = start(SingleText.Kind.COMPRESS, request.items.size) { runCompress(request) }

    private fun start(kind: SingleText.Kind, total: Int, body: suspend () -> Unit): Boolean {
        val entry = gate.tryEnter(bulkBusy())
        if (entry != RunGate.Entry.ENTERED) {
            say(entry.text.orEmpty())
            return false
        }
        cancelRequested = false
        _state.value = State(true, kind, 0, total, SingleText.progress(kind, 0, total))
        job = scope.launch {
            try {
                background { body() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "start: ${kind.name} failed", e)
                say(if (kind == SingleText.Kind.CONVERT) "Could not convert. Nothing was changed." else "Could not compress. Nothing was changed.")
            } finally {
                _state.value = State()
                gate.leave()
            }
        }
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
        if (request.fate == JpgFate.TRASH) BuiltInRemaps.register(app)
        val stays = EnumMap<SkipReason, Int>(SkipReason::class.java)
        val planned = ArrayList<Planned>()
        val dateKeeps = HashMap<Long, Pair<Long, Boolean>>()
        for (item in request.items) {
            val a = SingleRules.assess(inspector.facts(item), request.fate)
            if (!a.ready(request.accepted)) {
                val why = a.blocks.firstOrNull()?.reason ?: a.accepts.first { it.reason !in request.accepted }.reason
                stays[why] = (stays[why] ?: 0) + 1
                continue
            }
            val fileDated = a.notes.any { it.reason == SkipReason.NO_OWN_DATE }
            // A date the new file cannot carry by itself (the file's own times, or one set in Photos when the stores stay on the JPG).
            val keep = fileDated || (request.fate == JpgFate.KEEP && item.dateSource.isSet)
            if (keep) dateKeeps[item.id] = item.takenMs to (fileDated || item.dateSource == DateSource.SET_ESTIMATE)
            planned += Planned(item.id, FileId(item.name, item.relativePath, item.sizeBytes), item.width, item.height, if (keep) item.takenMs else item.cameraDateMs, item.favorite)
        }
        val made = ArrayList<Entry>()
        if (planned.isNotEmpty()) {
            journal.begin(UUID.randomUUID().toString(), System.currentTimeMillis(), RunOptions(request.preset, includePortraits = true, onlyOlderThanWeek = false, onlyWhileCharging = false, includeUltraHdr = SkipReason.ULTRA_HDR in request.accepted, includeExtraImages = SkipReason.EXTRA_IMAGES in request.accepted, trimOddSizes = SkipReason.ODD_SIZE in request.accepted), planned)
            journal.quality(request.preset.start)
            val dir = runDir.also { d -> d.listFiles()?.forEach { it.delete() } }
            val end = HeicCodec().use { codec ->
                val port = ConvertPort(SingleConverter(app, codec), request.fate, request.accepted)
                ConvertRun(journal, port, dir, log = { Log.i(TAG, it) }).run({ cancelRequested }) { p -> progress(SingleText.Kind.CONVERT, p.done, p.total) }
            }
            val state = journal.load()
            state?.entries?.values?.forEach { e ->
                when (e.step) {
                    Step.REMAPPED, Step.TRASHED -> made += e
                    Step.KEPT -> e.reason?.let { stays[it] = (stays[it] ?: 0) + 1 }
                    // Not reached: cancelled (not counted, nothing was tried) or the phone filled up (the JPG stays).
                    else -> if (end == ConvertRun.End.NO_SPACE) stays[SkipReason.NOT_SAVED] = (stays[SkipReason.NOT_SAVED] ?: 0) + 1
                }
            }
        }
        dropPreview()
        for (e in made) dateKeeps[e.sourceId]?.let { (ms, estimated) -> keepDate(e, ms, estimated) }
        val trashed: Set<Long> = if (request.fate == JpgFate.TRASH && made.isNotEmpty()) askTrash(made) else emptySet()
        val declined = if (request.fate == JpgFate.TRASH) made.filter { it.sourceId !in trashed } else emptyList()
        if (declined.isNotEmpty()) {
            BuiltInRemaps.register(app)
            MediaIdRemap.apply(declined.mapNotNull(::changeOf).map { it.reversed() })
            BuiltInRemaps.flush()
        }
        journal.file.delete()
        val dones = made.mapNotNull { e -> changeOf(e)?.let { SingleDone.Converted(it, request.fate, trashed = e.sourceId in trashed) } }
        val tally = SingleText.ConvertTally(
            converted = made.size,
            before = made.sumOf { it.planned.file.size },
            after = made.sumOf { it.target?.size ?: 0L },
            name = made.singleOrNull()?.target?.name,
            stays = stays,
            declined = declined.size,
            fate = request.fate,
        )
        finish(SingleText.Kind.CONVERT, SingleText.convertResult(tally), made.mapNotNull { it.newId }, dones, emptyMap())
    }

    private fun changeOf(e: Entry): IdChange? = e.newId?.let { id -> e.target?.let { IdChange(e.sourceId, id, e.planned.file, it) } }

    /** A date the HEIC cannot carry itself (no date of its own, or one set in Photos): kept in Photos, as a replaced photo keeps its date. */
    private fun keepDate(e: Entry, ms: Long, estimated: Boolean) {
        val id = e.newId ?: return
        val t = e.target ?: return
        if (ms <= 0) return
        DateOverrideStore.get(app).setKeys(listOf(DateKey(id, t.path, t.name, t.size) to ms), estimated = if (estimated) setOf(id) else emptySet())
    }

    /** Asks the system to move the JPGs to Trash and waits (the owner may take a while to answer) until each is there; those that are not stay. */
    private suspend fun askTrash(made: List<Entry>): Set<Long> {
        val a = actions ?: return emptySet()
        progress(SingleText.Kind.CONVERT, made.size, made.size, "Waiting for Trash")
        val seen = a.answered
        withContext(Dispatchers.Main) { a.trash(made.map { ConvertPlan.itemOf(it.planned) }) }
        return awaitTrashState(made.map { it.sourceId }, wanted = true, seen)
    }

    /**
     * The ids of [ids] whose IS_TRASHED reads [wanted]: waits for all of them (the owner may take a while to answer,
     * up to [TRASH_WAIT_MS]), and once the system dialog is answered [TRASH_AFTER_ANSWER_MS] more, so "Deny" does not
     * leave the sheet waiting. [answeredBefore] is [MediaActions.answered] before the request was made.
     */
    private suspend fun awaitTrashState(ids: List<Long>, wanted: Boolean, answeredBefore: Int): Set<Long> {
        val end = System.currentTimeMillis() + TRASH_WAIT_MS
        var answeredAt = 0L
        while (true) {
            val ok = ids.filterTo(HashSet()) { library.state(it) == wanted }
            val now = System.currentTimeMillis()
            if (ok.size == ids.size || now >= end) return ok
            if ((actions?.answered ?: answeredBefore) > answeredBefore) {
                if (answeredAt == 0L) answeredAt = now
                if (now - answeredAt >= TRASH_AFTER_ANSWER_MS) return ok
            }
            delay(TRASH_POLL_MS)
        }
    }

    /** [RunPort] for [ConvertRun] on a photo the owner chose; the cached estimate is used instead of encoding again. */
    private inner class ConvertPort(private val converter: SingleConverter?, private val fate: JpgFate, private val accepted: Set<SkipReason>) : RunPort {
        override fun current(id: Long) = library.current(id)

        override fun convert(p: Planned, preset: QualityPreset, quality: Int, allow: Allow, out: File): PhotoConverter.Outcome {
            val c = converter ?: error("convert: no converter for recovery")
            val have = cached?.takeIf { it.id == p.sourceId && it.preset == preset && it.file == p.file && it.result.file.isFile }
            if (have != null) {
                cached = null
                val r = have.result
                if (r.vivid && SkipReason.VIVID_COLOURS !in accepted) {
                    r.file.delete()
                    return PhotoConverter.Outcome.Kept(SkipReason.VIVID_COLOURS)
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

        override fun trashed(id: Long) = library.state(id)

        override fun freeBytes() = library.freeBytes()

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
    }

    // --- compress ------------------------------------------------------------------------------------------

    private suspend fun runCompress(request: CompressJob) {
        val dones = ArrayList<SingleDone>()
        val newIds = ArrayList<Long>()
        var before = 0L
        var after = 0L
        var notSmaller = 0
        var failed = 0
        var lastName: String? = null
        val dir = runDir
        for ((i, item) in request.items.withIndex()) {
            if (cancelRequested) break
            progress(SingleText.Kind.COMPRESS, i, request.items.size)
            val facts = compressor.facts(item)
            if (facts == null) {
                failed++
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
        val text = if (failed > 0 && dones.isEmpty() && notSmaller == 0) "Could not compress. Nothing was changed." else SingleText.compressResult(dones.size, before, after, lastName.takeIf { dones.size == 1 }, notSmaller)
        finish(SingleText.Kind.COMPRESS, text, newIds, dones, replaced = request.items.associateBy { it.id })
    }

    /** The compressed [file] as a new photo next to [item]: the SingleDone, its id and its name; null when it could not be saved. */
    private fun saveCopy(item: MediaItem, facts: CompressFacts, file: File, exifCarried: Boolean): Triple<SingleDone, Long?, String>? {
        val folder = SaveRules.targetFolder(item.relativePath)
        val stem = item.name.substringBeforeLast('.').replace(Regex("""_compressed\d*$""", RegexOption.IGNORE_CASE), "")
        val name = SingleNames.compressed(item.name, facts.kind, namesLike(folder, stem), facts.ext)
        val mime = when (facts.ext) {
            "jpg" -> "image/jpeg"
            "png" -> "image/png"
            else -> "image/webp"
        }
        val uri = LibraryCopies.insert(app, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name, mime, listOf(folder), item.fileDateMs, file) ?: return null
        val id = ContentUris.parseId(uri)
        val row = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE)
        val key = app.contentResolver.query(uri, row, null, null)?.use { c -> if (c.moveToFirst()) DateKey(id, c.getString(1) ?: folder, c.getString(0) ?: name, c.getLong(2)) else null }
        // A date only the file's times gave (no camera date), or one the EXIF could not carry, is kept in Photos as an estimate.
        if (key != null && item.takenMs > 0 && (item.fileDateMs == 0L || !exifCarried)) DateOverrideStore.get(app).setKeys(listOf(key to item.takenMs), estimated = setOf(id))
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
        if (compressor.replaceBlock(item, facts, request.hasAlpha) != null) return null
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

    /** Takes a finished run back, in the order that always leaves one picture ([SingleUndo]). */
    suspend fun undo(dones: List<SingleDone>, replaced: Map<Long, MediaItem> = emptyMap()) {
        val report = SingleUndo.run(SingleUndo.plan(dones), UndoPort(replaced))
        _events.tryEmit(Event.Changed)
        say(report.text)
    }

    private inner class UndoPort(private val replaced: Map<Long, MediaItem>) : SingleUndo.Port {
        override suspend fun restoreJpg(id: Long): Boolean {
            val a = actions ?: return false
            val seen = a.answered
            withContext(Dispatchers.Main) { a.restore(listOf(ConvertPlan.itemOf(Planned(id, library.current(id) ?: FileId("", "", 0), 0, 0, 0, false)))) }
            return awaitTrashState(listOf(id), wanted = false, seen).contains(id)
        }

        override fun reverseRemap(change: IdChange): Boolean {
            BuiltInRemaps.register(app)
            val failed = MediaIdRemap.apply(listOf(change))
            BuiltInRemaps.flush()
            if (failed.isNotEmpty()) Log.w(TAG, "reverseRemap: ${change.newId} not moved back in $failed")
            return failed.isEmpty()
        }

        override fun delete(id: Long): Boolean {
            DateOverrideStore.get(app).forget(setOf(id))
            return library.delete(id)
        }

        override suspend fun putOriginalBack(id: Long): Boolean {
            val item = replaced[id] ?: return false
            val writes = actions?.originals ?: return false
            return writes.undoReplace(item) is ReplaceOutcome.Replaced
        }
    }

    /**
     * At the start of the process: a run the app died in the middle of is put right like the bulk tool's. A HEIC made
     * but not confirmed is deleted; a JPG that did not reach Trash gets its stores back.
     */
    private fun recoverLeftovers() {
        if (gate.tryEnter(false) != RunGate.Entry.ENTERED) return
        try {
            BuiltInRemaps.register(app)
            val run = journal.load()
            if (run != null) {
                ConvertRun(journal, ConvertPort(null, JpgFate.TRASH, emptySet()), runDir, log = { Log.i(TAG, it) }).recover(run)
                val back = run.waitingForTrash().filter { library.state(it.sourceId) == false }.mapNotNull(::changeOf).map { it.reversed() }
                if (back.isNotEmpty()) {
                    MediaIdRemap.apply(back)
                    BuiltInRemaps.flush()
                }
                journal.file.delete()
            }
            dropPreview()
            runDir.listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "recoverLeftovers: failed", e)
        } finally {
            gate.leave()
        }
    }

    companion object {
        private const val TAG = "SingleEngine"
        private const val JOURNAL = "single.jsonl"
        private const val RUN_DIR = "single"
        private const val PREVIEW_DIR = "single-preview"
        private const val EVENT_BUFFER = 8
        private const val TRASH_WAIT_MS = 120_000L
        private const val TRASH_POLL_MS = 500L
        private const val TRASH_AFTER_ANSWER_MS = 3_000L

        @Volatile private var instance: SingleEngine? = null

        fun get(context: Context): SingleEngine = instance ?: synchronized(this) {
            instance ?: SingleEngine(context.applicationContext).also { instance = it }
        }
    }
}
