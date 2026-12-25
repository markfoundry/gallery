package com.markfoundry.gallery.ui.cleanup

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.convert.Allow
import com.markfoundry.gallery.convert.ConvertEngine
import com.markfoundry.gallery.convert.ConvertPlan
import com.markfoundry.gallery.convert.ConvertRun
import com.markfoundry.gallery.convert.ConvertText
import com.markfoundry.gallery.convert.ConvertWork
import com.markfoundry.gallery.convert.ConvertWorkState
import com.markfoundry.gallery.convert.Eligible
import com.markfoundry.gallery.convert.QualityPreset
import com.markfoundry.gallery.convert.RunOptions
import com.markfoundry.gallery.convert.RunState
import com.markfoundry.gallery.convert.SkipReason
import com.markfoundry.gallery.convert.Step
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.SegmentedList
import com.markfoundry.gallery.ui.components.ToolCard
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.RadioButton
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.settings.RowContent
import com.markfoundry.gallery.ui.settings.RowSurface
import com.markfoundry.gallery.ui.settings.SettingSwitch
import com.markfoundry.gallery.ui.theme.Spacing

/** The Cleanup overview's card (plan h): hidden until this phone is known to make HEIC and there is something to say. */
@Composable
internal fun HeicToolCard(items: List<MediaItem>?, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val engine = remember { ConvertEngine.get(context) }
    val s by engine.state.collectAsStateWithLifecycle()
    LaunchedEffect(items) { items?.let(engine::card) }
    if (s.support != ConvertEngine.Support.OK) return
    val status = HeicStatus.card(s) ?: return
    ToolCard(Icons.Outlined.Compress, HeicStatus.TITLE, onOpen, modifier.fillMaxWidth(), status = status)
}

/** The lines the card and the screen share. */
internal object HeicStatus {
    const val TITLE = "Save space: JPG to HEIC"

    /** The estimate over every photo the file check passed (the options only narrow it down). */
    private fun saving(s: ConvertEngine.State): Long {
        val scan = s.scan ?: return 0L
        return s.estimate?.savingFor(scan.candidates.sumOf { it.item.sizeBytes }) ?: 0L
    }

    fun card(s: ConvertEngine.State): String? {
        val run = s.run
        return when {
            s.running -> s.progress?.let { ConvertText.progress(it.done, it.total, it.savedBytes) } ?: "Converting"
            run != null && !run.ended -> "Paused at ${CleanupFormat.count(run.total - run.todo().size)} of ${CleanupFormat.count(run.total)}"
            run != null && run.waitingForTrash().isNotEmpty() -> "${CleanupFormat.count(run.waitingForTrash().size, "JPG", "JPGs")} ready for Trash"
            saving(s) > 0 -> "${ConvertText.estimate(saving(s))} smaller"
            s.card != null && s.card.first > 0 -> ConvertText.eligible(s.card.first, s.card.second)
            run != null && run.undoable().isNotEmpty() -> "${CleanupFormat.count(run.converted().size)} converted, Undo all available"
            else -> null
        }
    }
}

/**
 * "Save space: JPG to HEIC" (plan h): the check of the library's JPGs, the estimate and options, then the run with
 * its progress, Pause and Cancel, the JPGs' way to Trash, the summary and Undo all. Everything is in
 * [ConvertEngine]; leaving the screen changes nothing (the run goes on in its notification).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HeicConvertScreen(items: List<MediaItem>?, onBack: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { ConvertEngine.get(context) }
    val s by engine.state.collectAsStateWithLifecycle()
    val work by remember { ConvertWork.state(context) }.collectAsStateWithLifecycle(ConvertWorkState.NONE)
    val actions = rememberMediaActions(onChanged = { engine.afterSystemDialog() })
    var presetName by rememberSaveable { mutableStateOf(QualityPreset.HIGH.name) }
    val preset = QualityPreset.valueOf(presetName)
    var portraits by rememberSaveable { mutableStateOf(true) }
    var older by rememberSaveable { mutableStateOf(false) }
    var charging by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var confirmUndo by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) { engine.reload(recover = true) }
    LaunchedEffect(items) { items?.let { engine.scan(it) } }
    val eligible = remember(s.scan, portraits, older) { engine.eligible(Allow(portraits = portraits), older) }
    val run = s.run
    // A run still needing something (or its result) is shown instead of the options; "Convert more" goes back to them.
    val showRun = run != null && (!run.ended || run.waitingForTrash().isNotEmpty() || s.toRestore.isNotEmpty() || s.undoing || !more)
    LaunchedEffect(s.support, s.scan, preset, showRun) {
        if (s.support == ConvertEngine.Support.OK && !showRun && s.scan != null) engine.estimate(preset)
    }
    val estimate = s.estimate?.takeIf { it.preset == preset }
    val allowLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) items?.let { engine.scan(it, force = true) }
    }
    val onAllowLocation = { allowLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }
    val onlyCharging = charging ?: ((eligible?.items?.size ?: 0) > ConvertPlan.CHARGING_DEFAULT_OVER)
    // With media management the system's Trash and Restore requests ask nothing: they go as soon as there is a batch
    // (each batch once; a refused one waits for the button).
    val manage = remember(run, s.toRestore) { MediaManage.isGranted(context) }
    val waiting = run?.waitingForTrash()?.size ?: 0
    var trashAskedAt by remember { mutableStateOf(-1) }
    LaunchedEffect(manage, waiting, s.running) {
        if (manage && waiting > 0 && waiting != trashAskedAt && (!s.running || waiting >= ConvertPlan.DIALOG_CHUNK)) {
            trashAskedAt = waiting
            engine.nextTrashBatch().takeIf { it.isNotEmpty() }?.let(actions::trash)
        }
    }
    var restoreAskedAt by remember { mutableStateOf(-1) }
    LaunchedEffect(manage, s.toRestore.size) {
        if (manage && s.toRestore.isNotEmpty() && s.toRestore.size != restoreAskedAt) {
            restoreAskedAt = s.toRestore.size
            engine.restoreBatch().takeIf { it.isNotEmpty() }?.let(actions::restore)
        }
    }
    val askNotifications = rememberNotificationAsk()

    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { PushedTopBar(HeicStatus.TITLE, onBack, scroll) },
    ) { padding ->
        when {
            s.support == ConvertEngine.Support.CHECKING -> Working("Checking this phone's HEIC encoder", null, Modifier.padding(padding))
            s.support == ConvertEngine.Support.NONE -> EmptyState(
                Icons.Outlined.ErrorOutline,
                "This phone can't make HEIC",
                Modifier.padding(padding),
                body = "Its HEIC encoder is missing or didn't pass a test, so your JPGs stay as they are.",
                tone = EmptyTone.ERROR,
            )
            showRun && run != null -> RunBody(
                run = run,
                s = s,
                work = work,
                padding = padding,
                onPause = engine::pause,
                onResume = engine::resume,
                onCancel = engine::cancel,
                onTrash = { scope.launch { engine.nextTrashBatch().takeIf { it.isNotEmpty() }?.let(actions::trash) } },
                onRestore = { engine.restoreBatch().takeIf { it.isNotEmpty() }?.let(actions::restore) },
                onStopUndo = engine::stopUndo,
                onUndo = { confirmUndo = true },
                onMore = { more = true },
            )
            s.scan == null -> Working(
                s.checking?.let { (done, total) -> "Checking ${CleanupFormat.count(done)} of ${CleanupFormat.count(total, "JPG", "JPGs")}" } ?: "Checking your JPGs",
                s.checking?.let { (done, total) -> if (total > 0) done.toFloat() / total else 0f },
                Modifier.padding(padding),
            )
            eligible == null || eligible.items.isEmpty() -> NothingBody(eligible, padding, onAllowLocation)
            else -> OptionsBody(
                eligible = eligible,
                s = s,
                estimate = estimate,
                onAllowLocation = onAllowLocation,
                preset = preset,
                portraits = portraits,
                older = older,
                charging = onlyCharging,
                padding = padding,
                onPreset = { presetName = it.name },
                onPortraits = { portraits = it },
                onOlder = { older = it },
                onCharging = { charging = it },
                freeBytes = remember(estimate) { engine.freeBytes() },
                onConvert = { confirm = true },
            )
        }
    }

    if (confirm && eligible != null) {
        ConfirmDialog(
            count = eligible.items.size,
            portraits = portraits,
            replacesUndo = run?.undoable()?.isNotEmpty() == true,
            onConfirm = {
                confirm = false
                askNotifications {
                    more = false
                    engine.start(RunOptions(preset, portraits, older, onlyCharging))
                }
            },
            onDismiss = { confirm = false },
        )
    }
    if (confirmUndo && run != null) {
        AlertDialog(
            onDismissRequest = { confirmUndo = false },
            title = { Text("Undo all?") },
            text = {
                val n = run.undoable().size
                val ask = if (MediaManage.isGranted(context)) "" else " Android asks you to allow putting the JPGs back, once for every 200 photos."
                Text("${CleanupFormat.count(n, "JPG comes", "JPGs come")} back where ${if (n == 1) "it was" else "they were"} and ${if (n == 1) "its HEIC is" else "their HEICs are"} deleted.$ask")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUndo = false
                    more = false
                    engine.undoAll()
                }) { Text(dotCase("Undo all")) }
            },
            dismissButton = { TextButton(onClick = { confirmUndo = false }) { Text(dotCase("Cancel")) } },
        )
    }
}

/** POST_NOTIFICATIONS is asked only here, when Convert is tapped (the run works without it, just without a notification). */
@Composable
private fun rememberNotificationAsk(): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var then by remember { mutableStateOf<(() -> Unit)?>(null) }
    val latest by rememberUpdatedState(then)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        latest?.invoke()
        then = null
    }
    return remember(context, ask) {
        { go ->
            val needs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needs) {
                then = go
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                go()
            }
        }
    }
}

@Composable
private fun Working(text: String, progress: Float?, modifier: Modifier) {
    Column(
        modifier.fillMaxSize().padding(Spacing.screenMargin),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
    }
}

private fun contentPadding(padding: PaddingValues) = PaddingValues(
    start = Spacing.screenMargin,
    end = Spacing.screenMargin,
    top = padding.calculateTopPadding() + Spacing.s,
    bottom = Spacing.m,
)

@Composable
private fun NothingBody(eligible: Eligible?, padding: PaddingValues, onAllowLocation: () -> Unit) {
    val skipped = eligible?.skipped.orEmpty()
    if (skipped.values.sum() == 0) {
        EmptyState(Icons.Outlined.Info, "No JPGs to convert", Modifier.padding(padding), body = "There are no JPG photos in your library outside hidden folders.")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding(padding).withBar(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        item { Text("Nothing to convert", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() }) }
        item { Text("Every JPG here stays as it is, for these reasons:", style = MaterialTheme.typography.bodyMedium) }
        reasons(skipped, onAllowLocation)
    }
}

@Composable
private fun PaddingValues.withBar(): PaddingValues = PaddingValues(
    start = Spacing.screenMargin,
    end = Spacing.screenMargin,
    top = calculateTopPadding(),
    bottom = barClearance() + Spacing.m,
)

/** Why JPGs stay, most first. Photo location access can be allowed from its row (those photos are then checked again). */
private fun LazyListScope.reasons(skipped: Map<SkipReason, Int>, onAllowLocation: (() -> Unit)? = null) {
    val rows = skipped.entries.filter { it.value > 0 }.sortedByDescending { it.value }
    if (rows.isEmpty()) return
    item(key = "reasons") {
        SegmentedList {
            for ((reason, n) in rows) {
                val allow = onAllowLocation?.takeIf { reason == SkipReason.LOCATION_HIDDEN }
                item(
                    headline = reason.count(n).replaceFirstChar { it.uppercase() },
                    supporting = reason.why,
                    trailing = allow?.let { a -> { TextButton(onClick = a) { Text(dotCase("Allow")) } } },
                )
            }
        }
    }
}

@Composable
private fun OptionsBody(
    eligible: Eligible,
    s: ConvertEngine.State,
    estimate: ConvertEngine.Estimate?,
    onAllowLocation: () -> Unit,
    preset: QualityPreset,
    portraits: Boolean,
    older: Boolean,
    charging: Boolean,
    padding: PaddingValues,
    onPreset: (QualityPreset) -> Unit,
    onPortraits: (Boolean) -> Unit,
    onOlder: (Boolean) -> Unit,
    onCharging: (Boolean) -> Unit,
    freeBytes: Long,
    onConvert: () -> Unit,
) {
    val needed = estimate?.neededFor(eligible.bytes) ?: 0L
    val tooFull = estimate != null && freeBytes in 0 until needed
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding(padding).withBar(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        item(key = "summary") {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(ConvertText.eligible(eligible.items.size, eligible.bytes), style = MaterialTheme.typography.titleMedium)
                val line = when {
                    s.estimating || estimate == null -> "Working out the saving on a few photos"
                    !estimate.decision.canRun -> "Too few sample photos made a good enough HEIC on this phone, so nothing can be converted"
                    else -> "${ConvertText.estimate(estimate.savingFor(eligible.bytes))} smaller (estimate), once the JPGs leave Trash"
                }
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (s.estimating) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = Spacing.xs))
            }
        }
        if (tooFull) {
            item(key = "full") {
                Banner(
                    "Needs about ${CleanupFormat.size(needed)} free while the JPGs wait in Trash; this phone has ${CleanupFormat.size(freeBytes)}.",
                    icon = Icons.Outlined.WarningAmber,
                    tone = BannerTone.WARNING,
                )
            }
        }
        item(key = "quality") { GroupTitle("Quality") }
        item(key = "quality-rows") {
            SegmentedList {
                custom { shape -> ChoiceItem("High (default)", "Looks the same as the JPG", preset == QualityPreset.HIGH, shape) { onPreset(QualityPreset.HIGH) } }
                custom { shape -> ChoiceItem("Smaller", "Smaller files; the finest detail can soften", preset == QualityPreset.SMALLER, shape) { onPreset(QualityPreset.SMALLER) } }
            }
        }
        item(key = "options") { GroupTitle("Options") }
        item(key = "option-rows") {
            SegmentedList {
                custom { shape ->
                    ToggleItem("Include portraits", "Their HEIC can't keep the data Samsung Gallery uses to change the background blur", portraits, shape) { onPortraits(!portraits) }
                }
                custom { shape -> ToggleItem("Only photos older than 7 days", "Leaves recent photos as they are", older, shape) { onOlder(!older) } }
                custom { shape ->
                    ToggleItem(
                        "Only while charging",
                        "On by default for more than ${ConvertPlan.CHARGING_DEFAULT_OVER} photos: a long run uses the battery",
                        charging,
                        shape,
                    ) { onCharging(!charging) }
                }
            }
        }
        item(key = "convert") {
            Button(
                onClick = onConvert,
                enabled = estimate?.decision?.canRun == true && !s.estimating && !tooFull,
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.s),
            ) { Text(dotCase("Convert ${CleanupFormat.count(eligible.items.size, "photo", "photos")}")) }
        }
        if (eligible.skipped.values.sum() > 0) {
            item(key = "kept") { GroupTitle("Staying as JPG") }
            reasons(eligible.skipped, onAllowLocation)
        }
    }
}

/** A row that is one switch for TalkBack (role and state on the row, the switch only draws). */
@Composable
private fun ToggleItem(title: String, supporting: String, checked: Boolean, shape: Shape, onToggle: () -> Unit) {
    RowSurface(shape, onClick = onToggle, role = Role.Switch, semantics = { toggleableState = ToggleableState(checked) }) {
        RowContent(title, supporting) { SettingSwitch(checked, enabled = true, onChange = null) }
    }
}

@Composable
private fun ChoiceItem(title: String, supporting: String, chosen: Boolean, shape: Shape, onChoose: () -> Unit) {
    RowSurface(shape, onClick = onChoose, role = Role.RadioButton, semantics = { selected = chosen }) {
        RowContent(title, supporting) { RadioButton(selected = chosen, onClick = null) }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        dotCase(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = Spacing.s, start = Spacing.xs).semantics { heading() },
    )
}

@Composable
private fun ConfirmDialog(count: Int, portraits: Boolean, replacesUndo: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Convert ${CleanupFormat.count(count, "photo", "photos")} to HEIC?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text("Each photo is saved as a HEIC next to its JPG and checked. Only then does the JPG move to Trash, where it stays for 30 days. Nothing is deleted for good.")
                val caveats = buildString {
                    if (portraits) append("Portraits lose the data Samsung Gallery uses to change their blur. ")
                    append("Some apps and websites can't open HEIC.")
                }
                Text(caveats)
                if (MediaManage.isGranted(context)) {
                    Text("The JPGs move to Trash while this screen is open, without asking (media management is on).")
                } else {
                    Text("Android will ask you to allow moving the JPGs to Trash, once for every 200 photos.")
                }
                if (replacesUndo) Text("Undo all for your last conversion ends here.")
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(dotCase("Convert")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase("Cancel")) } },
    )
}

@Composable
private fun RunBody(
    run: RunState,
    s: ConvertEngine.State,
    work: ConvertWorkState,
    padding: PaddingValues,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
    onStopUndo: () -> Unit,
    onUndo: () -> Unit,
    onMore: () -> Unit,
) {
    val context = LocalContext.current
    val handled = run.total - run.todo().size
    val waiting = run.waitingForTrash().size
    val running = s.running || work == ConvertWorkState.RUNNING
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding(padding).withBar(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (!run.ended) {
            item(key = "progress") {
                val p = s.progress?.takeIf { running }
                val done = p?.done ?: handled
                val saved = p?.savedBytes ?: run.undoable().sumOf { (it.planned.file.size - (it.target?.size ?: it.planned.file.size)).coerceAtLeast(0) }
                val line = when {
                    running -> ConvertText.progress(done, run.total, saved)
                    work == ConvertWorkState.QUEUED && run.options.onlyWhileCharging -> "Waiting for the charger. ${ConvertText.progress(done, run.total, saved)}"
                    work == ConvertWorkState.QUEUED -> "Starting. ${ConvertText.progress(done, run.total, saved)}"
                    else -> "Paused. ${ConvertText.progress(done, run.total, saved)}"
                }
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(line, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator({ if (run.total == 0) 0f else done.toFloat() / run.total }, Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        if (running || work == ConvertWorkState.QUEUED) {
                            OutlinedButton(onClick = onPause) { Text(dotCase("Pause")) }
                        } else {
                            Button(onClick = onResume) { Text(dotCase("Resume")) }
                        }
                        TextButton(onClick = onCancel) { Text(dotCase("Cancel")) }
                    }
                }
            }
            if (s.lastEnd == ConvertRun.End.NO_SPACE && !running) {
                item(key = "full") {
                    Banner("Stopped: this phone is nearly full. Free some space, then resume.", icon = Icons.Outlined.WarningAmber, tone = BannerTone.WARNING)
                }
            }
        } else {
            item(key = "summary") {
                val (skipped, failed) = ConvertText.keptCounts(run)
                val undone = run.entries.values.count { it.step == Step.UNDONE }
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(if (run.cancelled) "Stopped" else "Done", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                    // HEICs whose JPG waits for Trash count as converted: the banner below says what is left to do.
                    val made = run.undoable()
                    val saved = made.sumOf { (it.planned.file.size - (it.target?.size ?: it.planned.file.size)).coerceAtLeast(0) }
                    Text(ConvertText.summary(made.size, saved, skipped, failed), style = MaterialTheme.typography.bodyMedium)
                    if (undone > 0) Text("${CleanupFormat.count(undone, "photo was", "photos were")} put back as JPG.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (waiting > 0) {
            item(key = "trash") {
                val manage = MediaManage.isGranted(context)
                val chunk = minOf(waiting, ConvertPlan.DIALOG_CHUNK)
                Banner(
                    "${CleanupFormat.count(waiting, "HEIC is", "HEICs are")} ready and checked. " +
                        if (manage) "Their JPGs go to Trash 200 at a time, and the rest when the run stops." else "Android asks you to allow moving their JPGs to Trash, once for every 200 photos. With media management access (Settings) the app does it without asking.",
                    icon = Icons.Outlined.Info,
                    actions = listOf(BannerAction(if (manage) "Move JPGs to Trash" else "Move ${CleanupFormat.count(chunk)} JPGs to Trash", onTrash)),
                )
            }
        }
        if (s.toRestore.isNotEmpty()) {
            item(key = "restore") {
                Banner(
                    "${CleanupFormat.count(s.toRestore.size, "JPG is", "JPGs are")} still in Trash. Android asks you to allow putting them back, once for every 200 photos.",
                    icon = Icons.Outlined.Info,
                    actions = listOf(
                        BannerAction("Put back ${CleanupFormat.count(minOf(s.toRestore.size, ConvertPlan.DIALOG_CHUNK))}", onRestore),
                        BannerAction("Stop", onStopUndo),
                    ),
                )
            }
        }
        if (run.ended && !s.undoing) {
            item(key = "after") {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.padding(top = Spacing.s)) {
                    if (run.undoable().isNotEmpty()) OutlinedButton(onClick = onUndo) { Text(dotCase("Undo all")) }
                    if (waiting == 0) Button(onClick = onMore) { Text(dotCase("Convert more")) }
                }
            }
        }
        val failures = run.kept().filter { it.reason?.failure == true }
        if (failures.isNotEmpty()) {
            item(key = "failed") { GroupTitle("Couldn't convert") }
            item(key = "failed-rows") {
                SegmentedList {
                    for (e in failures.take(MAX_FAILURES_SHOWN)) item(headline = e.planned.file.name, supporting = e.reason?.why)
                }
            }
            if (failures.size > MAX_FAILURES_SHOWN) {
                item(key = "failed-more") { Text("and ${CleanupFormat.count(failures.size - MAX_FAILURES_SHOWN)} more", style = MaterialTheme.typography.bodySmall) }
            }
        }
        val (skipped, _) = ConvertText.keptCounts(run)
        if (skipped.isNotEmpty()) {
            item(key = "kept") { GroupTitle("Stayed as JPG") }
            reasons(skipped)
        }
    }
}

private const val MAX_FAILURES_SHOWN = 30
