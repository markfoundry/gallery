package com.markfoundry.gallery.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Storage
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.smart.ModelPhase
import com.markfoundry.gallery.ml.smart.SmartLibrary
import com.markfoundry.gallery.ml.smart.SmartModelFiles
import com.markfoundry.gallery.ml.smart.SmartProgress
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.perf.rememberScanStatusLine
import com.markfoundry.gallery.ml.smart.SmartScheduler
import com.markfoundry.gallery.ml.smart.SmartWorkState
import com.markfoundry.gallery.ml.smart.documentSources
import com.markfoundry.gallery.ml.smart.treeSources
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.models.ModelActions
import com.markfoundry.gallery.ui.models.ModelProgress
import com.markfoundry.gallery.ui.models.ModelsText
import com.markfoundry.gallery.ui.models.isBusy
import com.markfoundry.gallery.ui.models.rememberModelDownloads
import com.markfoundry.gallery.ui.models.rememberModelSizes
import com.markfoundry.gallery.ui.models.rememberModelUi
import com.markfoundry.gallery.ui.people.rememberScanNow
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The library as Smart search counts it on screen: the confirmed list (never the saved copy shown at start), the Trash
 * and the hidden albums. Null until the library has been compared with MediaStore. Only for counts and scheduling: the
 * worker reads MediaStore itself before it forgets anything.
 */
@Composable
fun rememberSmartLibrary(vm: LibraryViewModel): SmartLibrary? {
    val context = LocalContext.current
    val confirmed by vm.confirmedItems.collectAsStateWithLifecycle()
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val albumStore = remember(context) { OrganizeStores.albumPrefs(context) }
    val albums by albumStore.flow.collectAsStateWithLifecycle()
    return remember(confirmed, trashed, albums.hidden) { confirmed?.let { SmartLibrary(it, trashed, albums.hidden) } }
}

/** Everything the page and the Search tab show about Smart search. */
data class SmartUi(
    val progress: SmartProgress,
    val work: SmartWorkState,
    val ready: Boolean,
    val paused: Boolean,
)

/** Live progress while a pass runs, otherwise the coverage of [library] by the index. */
@Composable
fun rememberSmartUi(library: SmartLibrary?): SmartUi {
    val context = LocalContext.current
    val runtime = remember(context) { SmartRuntime.get(context) }
    val models by runtime.models.collectAsStateWithLifecycle()
    val live by runtime.progress.collectAsStateWithLifecycle()
    val version by runtime.version.collectAsStateWithLifecycle()
    val work by remember(context) { SmartScheduler.state(context) }.collectAsStateWithLifecycle(SmartWorkState())
    val coverage by produceState(SmartProgress.IDLE, library, version, models.phase) {
        value = library?.let { runtime.coverage(it) } ?: SmartProgress.IDLE
    }
    val progress = if (work.running && live.total > 0) live else coverage
    return SmartUi(progress, work, models.phase == ModelPhase.READY, runtime.paused)
}

/**
 * Keeps WorkManager in step with the settings and the library: Smart search off stops everything; on with "Keep up
 * automatically" schedules the daily pass, and a catch-up pass when photos are not indexed yet. [ui] comes from
 * [rememberSmartUi] with the library only while Smart search is on (off, nothing is planned at all).
 */
@Composable
fun SmartSearchSync(settings: AppSettings, ui: SmartUi) {
    val context = LocalContext.current
    val behind = ui.progress.total > 0 && !ui.progress.complete
    LaunchedEffect(settings.smartSearchEnabled, settings.smartSearchAuto, settings.smartSearchCharging, ui.ready, behind) {
        withContext(Dispatchers.IO) {
            SmartScheduler.sync(context, settings, newPhotos = behind)
            // A "Scan now" waiting for the charger follows a changed charging choice.
            if (ui.work.waiting) SmartScheduler.scanNow(context, settings.smartSearchCharging)
        }
    }
}

/** The paragraph at the top of the page: what it does, what it costs, that it stays on the phone, English only. */
@Composable
fun SmartAboutCard(ctx: PageContext, shape: Shape, flash: Boolean) {
    val photos = ctx.smartLibrary?.let { lib -> lib.items.count { it.isVideo || it.mime.startsWith("image/") } } ?: 0
    FeatureAboutCard(
        Icons.Outlined.ImageSearch, "Find photos by what is in them", SmartSearchText.LEAD,
        more = listOf(SmartSearchText.about(photos), SmartSearchText.PRIVACY, SmartSearchText.ENGLISH), shape = shape, flash = flash,
    )
}

/**
 * The card at the top of a feature's page: its promise in two sentences ([lead]), and "How it works" for the rest ([more], the
 * paragraphs the card used to stack), in a sheet.
 */
@Composable
internal fun FeatureAboutCard(icon: ImageVector, title: String, lead: String, more: List<String>, shape: Shape, flash: Boolean) {
    var details by rememberSaveable { mutableStateOf(false) }
    RowSurface(shape, highlight = flash) {
        Row(Modifier.padding(start = Spacing.m, top = Spacing.m, end = Spacing.m, bottom = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            IconWell(icon)
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                Text(lead, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
                DetailsLink(SmartSearchText.HOW_IT_WORKS) { details = true }
            }
        }
    }
    if (details) {
        DetailsSheet(title, onDismiss = { details = false }) {
            for (line in more) Text(line, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * "Model files": the state, a primary Download (about 150 MB) with its progress and Cancel, Choose folder / Choose files for
 * files you already have, copy progress with Cancel, and Remove model files. The download asks first on a sheet that names
 * the files, the host and what is sent (docs/models.md); nothing connects before "Download" is tapped there.
 */
@Composable
fun SmartModelsRow(ctx: PageContext, shape: Shape, flash: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val locale = LocalConfiguration.current.locales[0]
    val runtime = remember(context) { SmartRuntime.get(context) }
    val m by runtime.models.collectAsStateWithLifecycle()
    val installed by produceState(0L, m.phase) { value = withContext(Dispatchers.IO) { runtime.modelBytes() } }
    val downloads = rememberModelDownloads()
    val download by rememberModelUi(ModelCatalog.CLIP)
    val sizes by rememberModelSizes(ModelCatalog.CLIP, download)
    // While a download is queued, running or failed, the line says how it stands instead of "not installed".
    val fetching = m.phase != ModelPhase.READY && m.phase != ModelPhase.INSTALLING && (download.isBusy() || download is ModelUi.Failed)
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runtime.install { treeSources(context, uri) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) runtime.install { documentSources(context, uris) }
    }
    var folderFiles by rememberSaveable { mutableStateOf(false) }
    val line = if (fetching) ModelsText.stateLine(download, ModelCatalog.CLIP, installed, locale, sizes.partial) else SmartSearchText.modelsLine(m, installed, locale)
    RowSurface(shape, highlight = flash) {
        // The state sits under the title, not beside it: beside it the line had half the width and file names broke mid-word.
        RowContent(
            "Model files",
            null,
            icon = Icons.Outlined.Memory,
            alignTop = true,
            below = {
                RollingText(SmartSearchText.modelState(m), MaterialTheme.typography.labelLarge, MaterialTheme.colorScheme.primary)
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (m.phase == ModelPhase.NOT_INSTALLED && !fetching) DetailsLink(SmartSearchText.FOLDER_LINK) { folderFiles = true }
            },
        )
        AnimatedVisibility(
            m.phase == ModelPhase.INSTALLING,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
        ) {
            val fraction by animateFloatAsState(if (m.total > 0) m.copied.toFloat() / m.total else 0f, motion.effects(), label = "modelCopy")
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.listItemHorizontal).semantics { contentDescription = "Copying model files" },
            )
        }
        ModelProgress(download, ModelCatalog.CLIP)
        when (m.phase) {
            ModelPhase.INSTALLING, ModelPhase.READY -> FlowRow(
                Modifier.padding(start = Spacing.listItemHorizontal, end = Spacing.listItemHorizontal, top = Spacing.s, bottom = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                if (m.phase == ModelPhase.INSTALLING) {
                    OutlinedButton(onClick = runtime::cancelInstall) { Text(dotCase("Cancel")) }
                } else {
                    TextButton(onClick = { confirmRemove = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text(dotCase("Remove model files"))
                    }
                }
            }
            // Not installed: Download, then the two ways to add files you already have (not while a download is running).
            ModelPhase.NOT_INSTALLED, ModelPhase.WRONG_FILE -> ModelActions(ModelCatalog.CLIP, download, downloads, sizes.partial) {
                if (!download.isBusy()) {
                    OutlinedButton(onClick = { folder.launch(null) }) { Text(dotCase("Choose folder")) }
                    OutlinedButton(onClick = { files.launch(arrayOf("*/*")) }) { Text(dotCase("Choose files")) }
                }
            }
        }
    }
    if (folderFiles) {
        DetailsSheet(SmartSearchText.FOLDER_LINK, onDismiss = { folderFiles = false }) {
            Text(SmartSearchText.FOLDER_INTRO, style = MaterialTheme.typography.bodyMedium)
            // One name a line, so none breaks in the middle.
            for (file in SmartModelFiles.ALL) Text(file.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove model files?") },
            text = { Text("The ${SizeFormat.bytes(installed, locale)} of model files are deleted. Smart search stops until you download or add them again. The index is kept.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemove = false
                        scope.launch {
                            withContext(Dispatchers.IO) { SmartScheduler.stopAll(context) }
                            runtime.removeModels()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

/** "Index": progress with time left, Scan now / Pause / Resume, and Delete the index. */
@Composable
fun SmartIndexRow(ctx: PageContext, shape: Shape, flash: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val locale = LocalConfiguration.current.locales[0]
    val runtime = remember(context) { SmartRuntime.get(context) }
    val index by runtime.index.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { runtime.refreshIndex() }
    val ui = rememberSmartUi(ctx.smartLibrary)
    val s = ctx.settings
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val scanNow = rememberScanNow { scope.launch(Dispatchers.IO) { SmartScheduler.scanNow(context, s.smartSearchCharging) } }
    val action = SmartSearchText.action(s.smartSearchEnabled, ui.ready, index, ui.progress, ui.work, ui.paused)
    RowSurface(shape, highlight = flash) {
        RowContent(
            "Index",
            SmartSearchText.indexLine(s.smartSearchEnabled, ui.ready, index, ui.progress, ui.work, ui.paused, s.smartSearchCharging, locale),
            icon = Icons.Outlined.Storage,
        )
        // "Paused: phone is warm", "Slowed: low memory", "Waiting: People is scanning" (perf/ScanBudget).
        rememberScanStatusLine(SmartRuntime.JOB)?.let { line ->
            Text(
                line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.listItemHorizontal).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val showBar = s.smartSearchEnabled && ui.ready && ui.progress.total > 0 && !ui.progress.complete
        AnimatedVisibility(
            showBar,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
        ) {
            val fraction by animateFloatAsState(ui.progress.fraction, motion.effects(), label = "smartIndex")
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.listItemHorizontal)
                    // Spoken every 10 percent only, politely.
                    .semantics { contentDescription = SmartSearchText.spokenProgress(ui.progress); liveRegion = LiveRegionMode.Polite },
            )
        }
        // No buttons, no band: a card with nothing to press ends under its text.
        if (action != SmartAction.NONE || index.bytes > 0 || index.newer) FlowRow(
            Modifier.padding(start = Spacing.listItemHorizontal, end = Spacing.listItemHorizontal, top = Spacing.s, bottom = Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            when (action) {
                SmartAction.SCAN_NOW -> FilledTonalButton(onClick = scanNow) { Text(dotCase("Scan now")) }
                SmartAction.RESUME -> FilledTonalButton(onClick = scanNow) { Text(dotCase("Resume")) }
                SmartAction.PAUSE -> OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { SmartScheduler.pause(context) } }) { Text(dotCase("Pause")) }
                SmartAction.NONE -> Unit
            }
            if (index.bytes > 0 || index.newer) {
                TextButton(onClick = { confirmDelete = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(dotCase("Delete the index"))
                }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the index?") },
            text = {
                Text(
                    "The index (${SizeFormat.bytes(index.bytes, locale)}) is removed. Your photos are not touched. " +
                        if (s.smartSearchEnabled && s.smartSearchAuto) "With Keep up automatically on, Smart search starts indexing again from the beginning." else "Scan now builds it again.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            withContext(Dispatchers.IO) { SmartScheduler.pause(context) }
                            runtime.deleteIndex()
                            // Not a pause: automatic indexing (if on) starts again from the beginning, as the dialog says.
                            runtime.setPaused(false)
                            withContext(Dispatchers.IO) { SmartScheduler.sync(context, s, newPhotos = true) }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}
