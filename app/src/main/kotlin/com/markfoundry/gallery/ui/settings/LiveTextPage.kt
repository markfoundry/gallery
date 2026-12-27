package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.ml.ocr.LiveTextRuntime
import com.markfoundry.gallery.ml.ocr.LiveTextScheduler
import com.markfoundry.gallery.ml.ocr.TextIndexState
import com.markfoundry.gallery.ml.ocr.TextProgress
import com.markfoundry.gallery.ml.ocr.TextWorkState
import com.markfoundry.gallery.ml.smart.SmartLibrary
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanCondition
import com.markfoundry.gallery.perf.rememberScanCondition
import com.markfoundry.gallery.perf.rememberScanHeldBack
import com.markfoundry.gallery.perf.rememberScanStatusLine
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.models.ModelActions
import com.markfoundry.gallery.ui.models.ModelProgress
import com.markfoundry.gallery.ui.models.ModelsText
import com.markfoundry.gallery.ui.models.rememberModelDownloads
import com.markfoundry.gallery.ui.models.rememberModelSizes
import com.markfoundry.gallery.ui.models.rememberModelUi
import com.markfoundry.gallery.ui.people.rememberScanNow
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything the Live Text page and the Search tab show about the text index. */
data class LiveTextUi(val progress: TextProgress, val work: TextWorkState, val paused: Boolean, val index: TextIndexState)

/** Live progress while a pass runs, otherwise the coverage of [library] by the index. [library] null: nothing is counted. */
@Composable
fun rememberLiveTextUi(library: SmartLibrary?): LiveTextUi {
    val context = LocalContext.current
    val runtime = remember(context) { LiveTextRuntime.get(context) }
    val live by runtime.progress.collectAsStateWithLifecycle()
    val version by runtime.version.collectAsStateWithLifecycle()
    val index by runtime.index.collectAsStateWithLifecycle()
    val work by remember(context) { LiveTextScheduler.state(context) }.collectAsStateWithLifecycle(TextWorkState())
    LaunchedEffect(version) { runtime.refreshIndex() }
    val coverage by produceState(TextProgress.IDLE, library, version) {
        value = library?.let { runtime.coverage(it) } ?: TextProgress.IDLE
    }
    val progress = if (work.running && live.total > 0) live else coverage
    return LiveTextUi(progress, work, runtime.paused, index)
}

/**
 * Keeps WorkManager in step with the settings and the library: Live Text or its index off stops everything; on, it schedules
 * the daily pass, and a catch-up pass when photos are not read yet, once the model files are on the phone. [ui] comes from
 * [rememberLiveTextUi] with the library only while the index is on (off, nothing is planned at all).
 */
@Composable
fun LiveTextSync(settings: AppSettings, ui: LiveTextUi) {
    val context = LocalContext.current
    val behind = ui.progress.total > 0 && !ui.progress.complete
    // The model files are downloaded on request: passes are scheduled once they are here, and dropped when they go.
    val modelReady = rememberModelUi(ModelCatalog.OCR).value is ModelUi.Ready
    LaunchedEffect(settings.liveTextEnabled, settings.liveTextIndex, settings.liveTextCharging, behind, modelReady) {
        withContext(Dispatchers.IO) {
            LiveTextScheduler.sync(context, settings, newPhotos = behind)
            // A "Scan now" waiting for the charger follows a changed charging choice.
            if (ui.work.waiting) LiveTextScheduler.scanNow(context, settings.liveTextCharging)
        }
    }
}

/** The paragraph at the top of the page: what it does, what it reads and does not, where the words are kept. */
@Composable
fun LiveTextAboutCard(ctx: PageContext, shape: Shape, flash: Boolean) {
    val photos = ctx.smartLibrary?.let { lib -> lib.items.count { !it.isVideo && it.mime.startsWith("image/") } } ?: 0
    RowSurface(shape, highlight = flash) {
        Row(Modifier.padding(Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            IconWell(Icons.Outlined.TextFields)
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text("Copy and search the text in photos", style = MaterialTheme.typography.titleMedium)
                for (line in listOf(LiveTextText.about(photos), LiveTextText.LIMITS, LiveTextText.PRIVACY, LiveTextText.STORED)) {
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * "Model files": the two PP-OCRv4 files Live Text reads with (about 16 MB). Downloaded once, after the sheet that names them,
 * then used offline. Its state, progress, Download / Cancel / Try again; Delete is under Settings > Privacy > Downloaded models.
 */
@Composable
fun LiveTextModelRow(ctx: PageContext, shape: Shape, flash: Boolean) {
    val locale = LocalConfiguration.current.locales[0]
    val downloads = rememberModelDownloads()
    val model = ModelCatalog.OCR
    val ui by rememberModelUi(model)
    val sizes by rememberModelSizes(model, ui)
    RowSurface(shape, highlight = flash) {
        RowContent("Model files", ModelsText.stateLine(ui, model, sizes.onDisk, locale, sizes.partial), icon = Icons.Outlined.DataObject, alignTop = true)
        ModelProgress(ui, model)
        ModelActions(model, ui, downloads, sizes.partial)
    }
}

/** How often the page looks for the end of a Vault import while it shows that a pass waits for it. */
private const val VAULT_LOOK_MS = 2_000L

/** "Text index": progress with time left, Scan now / Pause / Resume, and Delete the text index. */
@Composable
fun LiveTextIndexRow(ctx: PageContext, shape: Shape, flash: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val locale = LocalConfiguration.current.locales[0]
    val runtime = remember(context) { LiveTextRuntime.get(context) }
    val s = ctx.settings
    val ui = rememberLiveTextUi(ctx.smartLibrary.takeIf { s.liveTextEnabled && s.liveTextIndex })
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val scanNow = rememberScanNow { scope.launch(Dispatchers.IO) { LiveTextScheduler.scanNow(context, s.liveTextCharging) } }
    val index = s.liveTextEnabled && s.liveTextIndex
    val modelReady = rememberModelUi(ModelCatalog.OCR).value is ModelUi.Ready
    val action = LiveTextText.action(index, ui.progress, ui.work, ui.paused, modelReady)
    val held = rememberScanHeldBack(LiveTextRuntime.JOB)
    // A pass that found photos being added to the Vault says so until the import is over (the journal file is gone): then the line goes.
    val vaultHeld = rememberScanCondition(LiveTextRuntime.JOB) == ScanCondition.VaultImport
    LaunchedEffect(vaultHeld) {
        while (vaultHeld) {
            delay(VAULT_LOOK_MS)
            if (!withContext(Dispatchers.IO) { VaultImportHold.isOpen(context) }) Perf.status.clearIf(LiveTextRuntime.JOB, ScanCondition.VaultImport)
        }
    }
    RowSurface(shape, highlight = flash) {
        RowContent(
            "Text index",
            LiveTextText.indexLine(s.liveTextEnabled, s.liveTextIndex, ui.index.bytes, runtimeCounts(ui), ui.progress, ui.work, ui.paused, s.liveTextCharging, locale, modelReady, retrying = held),
            icon = Icons.Outlined.Storage,
        )
        // "Paused: phone is warm", "Slowed: low memory", "Waiting: Smart search is scanning" (perf/ScanBudget).
        if (index && modelReady) {
            rememberScanStatusLine(LiveTextRuntime.JOB)?.let { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.listItemHorizontal).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        val showBar = index && modelReady && ui.progress.total > 0 && !ui.progress.complete
        AnimatedVisibility(
            showBar,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatialFast()) + fadeOut(motion.effects()),
        ) {
            val fraction by animateFloatAsState(ui.progress.fraction, motion.effects(), label = "liveTextIndex")
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.listItemHorizontal)
                    // Spoken every 10 percent only, politely.
                    .semantics { contentDescription = LiveTextText.spokenProgress(ui.progress); liveRegion = LiveRegionMode.Polite },
            )
        }
        // No buttons, no band: a card with nothing to press ends under its text.
        if (action != TextAction.NONE || ui.index.bytes > 0) FlowRow(
            Modifier.padding(start = Spacing.listItemHorizontal, end = Spacing.listItemHorizontal, top = Spacing.s, bottom = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            when (action) {
                TextAction.SCAN_NOW -> FilledTonalButton(onClick = scanNow) { Text(dotCase("Scan now")) }
                TextAction.RESUME -> FilledTonalButton(onClick = scanNow) { Text(dotCase("Resume")) }
                TextAction.PAUSE -> OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { LiveTextScheduler.pause(context) } }) { Text(dotCase("Pause")) }
                TextAction.NONE -> Unit
            }
            if (ui.index.bytes > 0) TextButton(onClick = { confirmDelete = true }) { Text(dotCase("Delete the text index")) }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the text index?") },
            text = { Text(LiveTextText.deleteBody(ui.index.bytes, index, locale)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            withContext(Dispatchers.IO) { LiveTextScheduler.pause(context) }
                            runtime.deleteIndex()
                            // Not a pause: automatic indexing (if on) starts again from the beginning, as the dialog says.
                            runtime.setPaused(false)
                            withContext(Dispatchers.IO) { LiveTextScheduler.sync(context, s, newPhotos = true) }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

private fun runtimeCounts(ui: LiveTextUi) = com.markfoundry.gallery.data.TextCounts(ui.index.scanned, ui.index.withText)
