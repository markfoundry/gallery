package com.markfoundry.gallery.ui.viewer.convert

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.convert.CompressJob
import com.markfoundry.gallery.convert.CompressKind
import com.markfoundry.gallery.convert.CompressPlan
import com.markfoundry.gallery.convert.CompressPreset
import com.markfoundry.gallery.convert.CompressSave
import com.markfoundry.gallery.convert.ConvertEngine
import com.markfoundry.gallery.convert.CompressFacts
import com.markfoundry.gallery.convert.RunGate
import com.markfoundry.gallery.convert.ResizeTo
import com.markfoundry.gallery.convert.SingleEngine
import com.markfoundry.gallery.convert.SingleGate
import com.markfoundry.gallery.convert.SingleNames
import com.markfoundry.gallery.convert.SingleSize
import com.markfoundry.gallery.convert.SingleText
import com.markfoundry.gallery.convert.SkipReason
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.ui.components.dot.FilterChip
import com.markfoundry.gallery.ui.dates.SaveChoiceRows
import com.markfoundry.gallery.ui.dates.SaveOption
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.delay

/** What the size of the photo at the chosen setting is doing. */
private sealed interface Measure {
    data object Working : Measure

    data class Bytes(val bytes: Long) : Measure

    data object TooBig : Measure

    /** The decoder cannot read the photo (truncated or damaged). */
    data object Unreadable : Measure

    /** The photo is no longer there, or the app may no longer open it. */
    data object Gone : Measure

    /** The size could not be made for another reason. */
    data object Failed : Measure

    /** Another run, or the bulk tool, is working: the size is made when it is done. */
    data class Busy(val why: RunGate.Entry) : Measure
}

/**
 * "Compress..." (owner request 12-25): Medium, Small or Tiny, an optional smaller picture size, and a live size read
 * off the real photo (debounced, the previous measure replaced when a setting moves). The result is a copy next to the
 * original, or the original itself when the editor's setting and the photo allow it; nothing is saved that is not smaller.
 * For a selection every photo is checked, not the first: what a copy drops is counted and asked once, and what cannot be
 * compressed (an animated picture) is said.
 */
@Composable
internal fun CompressSheet(items: List<MediaItem>, saveMode: SaveEditMode, engine: SingleEngine, onStarted: () -> Unit, onClose: () -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val one = items.singleOrNull()
    var preset by rememberSaveable { mutableStateOf(CompressPreset.MEDIUM) }
    var resize by rememberSaveable { mutableStateOf(ResizeTo.KEEP) }
    var stripLocation by rememberSaveable { mutableStateOf(false) }
    var accepted by rememberSaveable { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    val run by engine.state.collectAsStateWithLifecycle()
    val bulk by ConvertEngine.get(app).state.collectAsStateWithLifecycle()
    val holder by SingleGate.gate.flow.collectAsStateWithLifecycle()
    val bulkRunning = holder == RunGate.Who.BULK || bulk.undoing

    val allFacts by produceState<List<CompressFacts?>?>(null, items.map { it.id }) { value = engine.compressFactsAll(items) }
    val known = allFacts?.filterNotNull().orEmpty()
    val facts = if (one != null) allFacts?.firstOrNull() else known.firstOrNull { !it.animated } ?: known.firstOrNull()
    val kind = facts?.kind
    val animatedN = known.count { it.animated }
    val hdrN = known.count { it.features.ultraHdr && !it.animated }
    val motionN = known.count { it.features.motionPhoto && !it.animated }
    val samsungN = known.count { it.losesSamsungData && !it.animated }
    // The photo, decoded once at the size chosen, for as long as the sheet is open.
    val session = remember(one?.id, facts) { if (one != null) facts?.takeIf { !it.animated }?.let { engine.compressSession(one, it) } else null }
    DisposableEffect(session) { onDispose { session?.close() } }
    // Not with the app in the background: the picture is decoded again by the next measure.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { session?.release() }

    val measure by produceState<Measure>(Measure.Working, session, preset, resize, bulkRunning, run.active) {
        value = Measure.Working
        if (session == null) return@produceState
        delay(DEBOUNCE_MS)
        value = when (val m = engine.measure(session, preset, resize)) {
            is SingleEngine.Measured.Bytes -> Measure.Bytes(m.bytes)
            SingleEngine.Measured.TooBig -> Measure.TooBig
            SingleEngine.Measured.Unreadable -> Measure.Unreadable
            SingleEngine.Measured.Gone -> Measure.Gone
            SingleEngine.Measured.Failed -> Measure.Failed
            is SingleEngine.Measured.Refused -> Measure.Busy(m.why)
        }
    }
    val hasAlpha = session?.hasAlpha == true
    // The decoder is the truth about an Ultra HDR gain map: one the file's XMP did not show counts as much as one it did.
    val hasGain = session?.hasGainmap == true
    val canRead = facts?.canReadLocation ?: true
    val block = if (one != null && facts != null) engine.replaceBlock(one, facts, hasAlpha, hasGain, stripLocation) else null
    val choice = CompressPlan.saveChoice(saveMode, block)
    var save by rememberSaveable { mutableStateOf<CompressSave?>(null) }
    val effectiveSave = if (items.size > 1) CompressSave.COPY else (save ?: choice.start).let { if (it == CompressSave.REPLACE && !choice.replaceAllowed) CompressSave.COPY else it }

    fun counted(n: Int, text: String) = if (items.size > 1) SingleSheetText.counted(n, text) else text
    val hdrCount = if (one != null) (if (facts?.features?.ultraHdr == true || hasGain) 1 else 0) else hdrN
    val motionCount = if (one != null) (if (facts?.features?.motionPhoto == true) 1 else 0) else motionN
    val warnings = buildList {
        if (hdrCount > 0) add(counted(hdrCount, CompressPlan.HDR_DROPPED))
        if (motionCount > 0) add(counted(motionCount, CompressPlan.MOTION_DROPPED))
    }
    val samsungCount = if (one != null) (if (facts?.losesSamsungData == true) 1 else 0) else samsungN
    val notes = CompressPlan.notes(samsungCount > 0).map { counted(samsungCount, it) }
    val animatedOne = one != null && facts?.animated == true
    val needsTick = warnings.isNotEmpty() && effectiveSave == CompressSave.COPY && !accepted

    // A run that ended before the sheet saw it start still closes it.
    var sawActive by remember { mutableStateOf(false) }
    LaunchedEffect(run.active) { if (run.active) sawActive = true else if (started && sawActive) onClose() }
    LaunchedEffect(started) {
        if (started) {
            delay(START_GRACE_MS)
            if (!engine.state.value.active) onClose()
        }
    }

    val subtitle = if (one != null) "${one.name} · ${MediaFormat.fileSize(one.sizeBytes)} · ${one.width} x ${one.height}" else "${items.size} photos · ${MediaFormat.fileSize(items.sumOf { it.sizeBytes })}"
    val bytes = (measure as? Measure.Bytes)?.bytes
    val smaller = one != null && bytes != null && SingleSize.compressVerdict(one.sizeBytes, bytes) is SingleSize.Verdict.Smaller
    val shrinkable = kind != null && (one == null || CompressPlan.canShrink(kind, one.width, one.height))
    val anyToCompress = one != null || known.any { !it.animated }
    val canGo = !run.active && !started && !bulkRunning && kind != null && shrinkable && !needsTick && !animatedOne && anyToCompress && (one == null || smaller)

    SingleSheet(SingleSheetText.COMPRESS_TITLE, subtitle, onDismiss = onClose) {
        if (started || run.active) {
            RunProgress(run.text.ifEmpty { SingleText.progress(SingleText.Kind.COMPRESS, 0, items.size) }, run.done, run.total, onCancel = engine::cancel)
            return@SingleSheet
        }
        when {
            bulkRunning -> Note(RunGate.Entry.BULK_RUNNING.text.orEmpty(), error = true)
            allFacts == null -> EstimateRow(SingleSheetText.MEASURING, null)
            animatedOne -> EstimateRow(null, CompressPlan.ANIMATED_STAYS, error = true)
            facts == null && one != null -> EstimateRow(null, SingleSheetText.NOT_COMPRESSIBLE, error = true)
            one == null && !anyToCompress -> EstimateRow(null, CompressPlan.ANIMATED_STAYS, error = true)
            one == null -> EstimateRow(null, "${items.size - animatedN} photos, ${MediaFormat.fileSize(items.sumOf { it.sizeBytes })}", "Each one is saved only if it gets smaller.")
            !shrinkable -> EstimateRow(null, SingleSheetText.NOTHING_TO_SHRINK, error = true)
            measure is Measure.Working -> EstimateRow(SingleSheetText.MEASURING, null)
            measure is Measure.Busy -> EstimateRow(null, (measure as Measure.Busy).why.text.orEmpty(), error = true)
            measure is Measure.TooBig -> EstimateRow(null, SingleSheetText.NO_MEMORY, error = true)
            measure is Measure.Unreadable -> EstimateRow(null, SkipReason.UNREADABLE.why, error = true)
            measure is Measure.Gone -> EstimateRow(null, SingleSheetText.PHOTO_GONE, error = true)
            measure is Measure.Failed -> EstimateRow(null, SingleSheetText.NO_SIZE, error = true)
            bytes != null && smaller -> EstimateRow(null, SingleSize.estimate(one.sizeBytes, bytes), SingleSheetText.smaller((SingleSize.compressVerdict(one.sizeBytes, bytes) as SingleSize.Verdict.Smaller).percent))
            bytes != null -> EstimateRow(null, SingleSize.estimate(one.sizeBytes, bytes), SingleSize.NOT_SMALLER_COMPRESS, error = true)
        }
        if (one == null && animatedN > 0 && anyToCompress) Note(counted(animatedN, CompressPlan.ANIMATED_STAYS))

        if (kind != null && !animatedOne && known.any { CompressPlan.hasQuality(it.kind) }) {
            Section(SingleSheetText.SIZE) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    for (p in CompressPreset.entries) FilterChip(selected = preset == p, onClick = { preset = p }, label = { Text(p.label) })
                }
            }
        }
        // The long side of the biggest photo decides which sizes mean something; a smaller photo keeps its size.
        val widest = (if (one != null) listOf(one) else items).maxByOrNull { maxOf(it.width, it.height) } ?: items.first()
        val choices = CompressPlan.resizeChoices(widest.width, widest.height)
        if (kind != null && !animatedOne && choices.size > 1) {
            Section(SingleSheetText.RESIZE) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    for (r in choices) FilterChip(selected = resize == r, onClick = { resize = r }, label = { Text(r.label) })
                }
            }
        }
        if (kind != null && !animatedOne) SwitchRow(SingleSheetText.REMOVE_LOCATION, stripLocation) { stripLocation = it }

        for (w in warnings) if (effectiveSave == CompressSave.COPY) AcceptRow(accepted, { accepted = it }, w) else Note(w)
        for (n in notes) Note(n)

        if (one == null) {
            Note(SingleSheetText.COPIES_ONLY)
        } else if (saveMode == SaveEditMode.COPY) {
            Note(SingleSheetText.COPY_MODE)
        } else if (!animatedOne) {
            val copyName = SingleNames.compressed(one.name, kind ?: CompressKind.JPEG, emptyList(), facts?.ext)
            SaveChoiceRows(
                listOf(
                    SaveOption(CompressSave.COPY, SingleSheetText.SAVE_COPY, SingleSheetText.copyLine(copyName, stripLocation, canRead)),
                    SaveOption(CompressSave.REPLACE, SingleSheetText.REPLACE, SingleSheetText.replaceLine(stripLocation), reason = if (choice.replaceAllowed) null else choice.replaceReason ?: "Not available for this photo."),
                ),
                effectiveSave,
                onSelect = { save = it },
            )
        }

        SheetButtons(
            label = if (effectiveSave == CompressSave.REPLACE) "Replace" else if (items.size > 1) "Compress ${items.size - animatedN}" else SingleSheetText.SAVE,
            enabled = canGo,
            onCancel = onClose,
            onGo = {
                val job = CompressJob(items, preset, resize, effectiveSave, stripLocation, hasAlpha, hasGain, accepted)
                // The sheet's own decoded picture goes first: a save decodes again, and two full pictures must not be in memory at once.
                // It is only let go of, not closed: a start that is refused leaves the sheet working.
                session?.release()
                if (engine.startCompress(job)) {
                    started = true
                    onStarted()
                }
            },
        )
    }
}

/** How long a setting must rest before the photo is measured at it: moving a chip fast measures once. */
private const val DEBOUNCE_MS = 250L

private const val START_GRACE_MS = 1_500L
