package com.markfoundry.gallery.ui.viewer.convert

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.convert.ConvertEngine
import com.markfoundry.gallery.convert.ConvertJob
import com.markfoundry.gallery.convert.ConvertText
import com.markfoundry.gallery.convert.JpgFate
import com.markfoundry.gallery.convert.QualityPreset
import com.markfoundry.gallery.convert.RunGate
import com.markfoundry.gallery.convert.SingleEngine
import com.markfoundry.gallery.convert.SingleGate
import com.markfoundry.gallery.convert.SingleRules
import com.markfoundry.gallery.convert.SingleSize
import com.markfoundry.gallery.convert.SingleSummary
import com.markfoundry.gallery.convert.SingleText
import com.markfoundry.gallery.convert.SkipReason
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.ui.components.dot.FilterChip
import com.markfoundry.gallery.ui.dates.SaveChoiceRows
import com.markfoundry.gallery.ui.dates.SaveOption
import com.markfoundry.gallery.ui.theme.Spacing

/** What the estimate of one photo is doing. */
private sealed interface Estimate {
    data object Idle : Estimate

    data object Working : Estimate

    data class Done(val preview: SingleEngine.Preview) : Estimate
}

/**
 * "Convert to HEIC..." (owner request 12-25) for one photo or a selection. For one photo the HEIC is really made at the
 * chosen quality (off the main thread, with a spinner) so the sizes shown are true; the owner sees what the bulk tool
 * would skip the photo for as warnings to accept, and decides what happens to the JPG. Closing the sheet during a run
 * leaves the run going (the engine is the app's, not the sheet's).
 */
@Composable
internal fun ConvertSheet(items: List<MediaItem>, engine: SingleEngine, onStarted: () -> Unit, onClose: () -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val one = items.singleOrNull()
    var preset by rememberSaveable { mutableStateOf(QualityPreset.HIGH) }
    var fate by rememberSaveable { mutableStateOf(JpgFate.KEEP) }
    var acceptedNames by rememberSaveable { mutableStateOf(SingleRules.DEFAULT_ACCEPTED.map { it.name }) }
    var started by remember { mutableStateOf(false) }
    val accepted = remember(acceptedNames) { acceptedNames.mapNotNullTo(HashSet()) { n -> SkipReason.entries.firstOrNull { it.name == n } } }
    val run by engine.state.collectAsStateWithLifecycle()
    val bulk by ConvertEngine.get(app).state.collectAsStateWithLifecycle()
    val holder by SingleGate.gate.flow.collectAsStateWithLifecycle()
    // The bulk tool holds the gate while it estimates, runs or works through its worker; its Undo all also waits for a system dialog.
    val bulkRunning = holder == RunGate.Who.BULK || bulk.undoing
    val noHeic = bulk.support == ConvertEngine.Support.NONE
    // The self-test of this phone's HEIC encoder runs once per app version: the estimate waits for it so the two never encode together.
    val supportKnown = bulk.support == ConvertEngine.Support.OK

    val ids = remember(items) { items.map { it.id } }
    val assessments by produceState<Map<Long, SingleRules.Assessment>?>(null, ids, fate) { value = engine.assess(items, fate) }
    val summary = remember(assessments, accepted) { assessments?.let { SingleSummary.of(it.values, accepted) } }

    // One photo: the HEIC really made. Its warnings count as accepted for the estimate only; Convert still needs the ticks.
    val own = one?.let { assessments?.get(it.id) }
    val canEstimate = own != null && own.blocks.isEmpty() && !noHeic && supportKnown && !bulkRunning
    // The estimate depends on the photo, the quality and the warnings of the photo; Keep or Trash does not change it.
    val ownWarnings: Set<SkipReason> = own?.accepts.orEmpty().mapTo(HashSet()) { it.reason }
    val estimate by produceState<Estimate>(Estimate.Idle, one?.id, preset, canEstimate, started, ownWarnings) {
        if (one == null || !canEstimate || started) {
            value = Estimate.Idle
            return@produceState
        }
        value = Estimate.Working
        value = Estimate.Done(engine.preview(one, preset, ownWarnings))
    }
    DisposableEffect(Unit) { onDispose { engine.discardPreview() } }
    // The sheet closes when its run ends; a run that was over before the sheet saw it start closes it after a moment.
    var sawActive by remember { mutableStateOf(false) }
    LaunchedEffect(run.active) {
        if (run.active) sawActive = true else if (started && sawActive) onClose()
    }
    LaunchedEffect(started) {
        if (started) {
            delay(START_GRACE_MS)
            if (!engine.state.value.active) onClose()
        }
    }

    val preview = (estimate as? Estimate.Done)?.preview
    val ready = preview as? SingleEngine.Preview.Ready
    val vividAsk = ready?.takeIf { it.vivid }?.let { SingleRules.decide(SkipReason.VIVID_COLOURS, fate) }
    val vividOk = vividAsk == null || SkipReason.VIVID_COLOURS in accepted
    // The decoder found a gain map the file's XMP did not show: the same Ultra HDR warning, asked now.
    val gainAsk = ready?.takeIf { it.gainmap && SkipReason.ULTRA_HDR !in ownWarnings }?.let { SingleRules.decide(SkipReason.ULTRA_HDR, fate) }
    val gainOk = gainAsk == null || SkipReason.ULTRA_HDR in accepted
    val canGo = !run.active && !started && !noHeic && !bulkRunning && (summary?.ready ?: 0) > 0 && vividOk && gainOk &&
        (one == null || (ready != null && ready.hasRoom))
    val subtitle = if (one != null) "${one.name} · ${MediaFormat.fileSize(one.sizeBytes)}" else "${items.size} photos · ${MediaFormat.fileSize(items.sumOf { it.sizeBytes })}"

    SingleSheet(SingleSheetText.CONVERT_TITLE, subtitle, onDismiss = onClose) {
        if (started || run.active) {
            RunProgress(run.text.ifEmpty { SingleText.progress(SingleText.Kind.CONVERT, 0, items.size) }, run.done, run.total, onCancel = engine::cancel)
            return@SingleSheet
        }
        when {
            noHeic -> Note(SingleSheetText.NO_HEIC, error = true)
            bulkRunning -> Note(RunGate.Entry.BULK_RUNNING.text.orEmpty(), error = true)
            one != null -> OneEstimate(one, own, estimate, preview)
            summary != null -> ManyEstimate(items, summary)
            else -> EstimateRow(SingleSheetText.MEASURING, null)
        }

        Section(SingleSheetText.QUALITY) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                FilterChip(selected = preset == QualityPreset.HIGH, onClick = { preset = QualityPreset.HIGH }, label = { Text(SingleSheetText.HIGH) })
                FilterChip(selected = preset == QualityPreset.SMALLER, onClick = { preset = QualityPreset.SMALLER }, label = { Text(SingleSheetText.SMALLER) })
            }
        }

        val summaryNow = summary
        val notes = summaryNow?.notes.orEmpty()
        val asks = summaryNow?.toAccept.orEmpty()
        if (notes.isNotEmpty() || asks.isNotEmpty() || vividAsk != null || gainAsk != null) {
            val unticked = asks.any { it.reason.name !in acceptedNames } || !vividOk || !gainOk
            Section(if (unticked) SingleSheetText.TICK_TO_GO_ON else SingleSheetText.GOOD_TO_KNOW) {
                for (n in notes) Note(if (items.size > 1) SingleSheetText.counted(n.count, n.text) else n.text)
                for (g in asks) {
                    AcceptRow(g.reason.name in acceptedNames, { on -> acceptedNames = if (on) acceptedNames + g.reason.name else acceptedNames - g.reason.name }, if (items.size > 1) SingleSheetText.counted(g.count, g.text) else g.text)
                }
                vividAsk?.let { v ->
                    AcceptRow(SkipReason.VIVID_COLOURS.name in acceptedNames, { on -> acceptedNames = if (on) acceptedNames + SkipReason.VIVID_COLOURS.name else acceptedNames - SkipReason.VIVID_COLOURS.name }, v.text)
                }
                gainAsk?.let { g ->
                    AcceptRow(SkipReason.ULTRA_HDR.name in acceptedNames, { on -> acceptedNames = if (on) acceptedNames + SkipReason.ULTRA_HDR.name else acceptedNames - SkipReason.ULTRA_HDR.name }, g.text)
                }
            }
        }

        Section(SingleSheetText.JPG_FATE) {
            SaveChoiceRows(
                listOf(
                    SaveOption(JpgFate.KEEP, SingleSheetText.KEEP_JPG, SingleSheetText.KEEP_JPG_LINE),
                    SaveOption(JpgFate.TRASH, SingleSheetText.TRASH_JPG, SingleSheetText.TRASH_JPG_LINE),
                ),
                fate,
                onSelect = { fate = it },
            )
        }

        SheetButtons(
            label = if (items.size > 1) "Convert ${summary?.ready ?: 0}" else SingleSheetText.CONVERT,
            enabled = canGo,
            onCancel = onClose,
            onGo = {
                if (engine.startConvert(ConvertJob(items, preset, fate, accepted))) {
                    started = true
                    onStarted()
                }
            },
        )
    }
}

/** The numbers of one photo: the real estimate, why it cannot go on, or what is being made. */
@Composable
private fun OneEstimate(item: MediaItem, own: SingleRules.Assessment?, estimate: Estimate, preview: SingleEngine.Preview?) {
    when {
        own == null -> EstimateRow(SingleSheetText.MEASURING, null)
        own.blocks.isNotEmpty() -> EstimateRow(null, own.blocks.first().text, error = true)
        estimate is Estimate.Working || estimate is Estimate.Idle -> EstimateRow(SingleSheetText.MAKING, null)
        preview is SingleEngine.Preview.Ready && !preview.hasRoom -> EstimateRow(null, SingleSize.estimate(item.sizeBytes, preview.heicBytes), SingleSize.NO_ROOM, error = true)
        preview is SingleEngine.Preview.Ready -> {
            val v = SingleSize.convertVerdict(item.sizeBytes, preview.heicBytes) as SingleSize.Verdict.Smaller
            EstimateRow(null, SingleSize.estimate(item.sizeBytes, preview.heicBytes), SingleSheetText.smaller(v.percent))
        }
        preview is SingleEngine.Preview.NotSmaller ->
            EstimateRow(null, SingleSize.estimate(item.sizeBytes, preview.heicBytes), SingleSize.NOT_SMALLER_CONVERT, error = true)
        preview is SingleEngine.Preview.Stays -> EstimateRow(null, SingleRules.decide(preview.reason, JpgFate.KEEP)?.text ?: preview.reason.why, error = true)
        preview is SingleEngine.Preview.Refused -> EstimateRow(null, preview.why.text.orEmpty(), error = true)
    }
}

/** A selection: how many can go, and what stays as it is. */
@Composable
private fun ManyEstimate(items: List<MediaItem>, summary: SingleSummary.Summary) {
    val stays = summary.stays.values.sum()
    EstimateRow(
        null,
        "${summary.ready} of ${items.size} can be converted",
        if (stays > 0) "$stays stay as they are: ${ConvertText.reasons(summary.stays)}" else null,
        error = summary.ready == 0,
    )
}

/** After Convert is tapped: how long the sheet waits for the run to show before it takes a missing run for a finished one. */
private const val START_GRACE_MS = 1_500L
