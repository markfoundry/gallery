package com.markfoundry.gallery.ui.backup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.backup.BackupMessage
import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.BackupOutcomes
import com.markfoundry.gallery.backup.BackupOverview
import com.markfoundry.gallery.backup.BackupPass
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStatus
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.BackupWorkState
import com.markfoundry.gallery.backup.SafBackupTarget
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.drive.DriveGrants
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.DriveStores
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupText
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.rememberScanCondition
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.WellSize
import com.markfoundry.gallery.ui.components.WellTone
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.settings.NavRow
import com.markfoundry.gallery.ui.settings.RowContent
import com.markfoundry.gallery.ui.settings.RowSurface
import com.markfoundry.gallery.ui.settings.SegmentedChoice
import com.markfoundry.gallery.ui.settings.SettingSwitch
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.drives.rememberOpenedStore
import com.markfoundry.gallery.ui.drives.valueOr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long the library has to be quiet before the page counts what is not backed up yet. */
private const val OVERVIEW_SETTLE_MS = 400L

/** Where the chosen destination stands right now, and how much room it has. */
private data class Dest(val state: DestState, val freeBytes: Long? = null)

/**
 * Settings > Back up photos (route `backup`): choose where copies go, what to copy and how to arrange it, then "Back
 * up now". A run is a foreground job that copies one file at a time, reads every copy back to check it, goes on from where it stopped,
 * and never deletes anything from this phone. The destination is a folder or drive the user picked with the system
 * picker; nothing is sent anywhere else.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupEntry(vm: LibraryViewModel, onBack: () -> Unit, onOpenDrives: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHaptics.current
    // The two files are read off the main thread the first time (rememberOpenedStore), so nothing here blocks a frame.
    val configState = rememberOpenedStore(BackupStores::config)
    val config = configState.valueOr(BackupConfig())
    val drives = rememberOpenedStore(DriveStores::grants).valueOr(DriveGrants())
    val items by vm.items.collectAsStateWithLifecycle()
    val allAlbums by vm.albums.collectAsStateWithLifecycle()
    // A backup folder on this phone shows up as albums of its own; they are copies, never a choice to back up.
    val ownFolder = config.folderOnThisPhone
    val albums = remember(allAlbums, ownFolder) { if (ownFolder == null) allAlbums else allAlbums.filterNot { BackupSelection.isInside(it.key, ownFolder) } }
    val work by remember(context) { BackupScheduler.state(context) }.collectAsStateWithLifecycle(BackupWorkState())
    val shown by BackupOutcomes.last.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var chooseFolders by rememberSaveable { mutableStateOf(false) }
    var forget by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose {}
    }

    val tree = config.treeUri
    // The ending of the last run is kept past the app: bring it back for this destination (a different one is not shown).
    LaunchedEffect(tree) { if (tree != null) withContext(Dispatchers.IO) { BackupOutcomes.restore(context, BackupTargetIds.saf(tree)) } }
    val finish = shown?.takeIf { tree != null && it.target == BackupTargetIds.saf(tree) }
    val dest by produceState(Dest(if (tree == null) DestState.NONE else DestState.CHECKING), tree, reload, work.active) {
        value = if (tree == null) Dest(DestState.NONE) else withContext(Dispatchers.IO) { destinationOf(context, tree) }
    }
    val overview by produceState<BackupOverview?>(null, items, config, work.active) {
        val list = items
        // The library changes in bursts (a camera roll syncing, a scan): wait for it to settle before planning the whole ledger.
        if (list != null) delay(OVERVIEW_SETTLE_MS)
        // The drive is looked at too (when it is there): a copy deleted on it must count as not backed up.
        value = if (list == null) value else withContext(Dispatchers.IO) { BackupStatus.read(context, config, list, checkDrive = true) ?: value }
    }

    val placesHidden = remember(reload) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val chosen = uri.toString()
            val ok = withContext(Dispatchers.IO) { SafGrants.take(context, chosen, write = true) && SafGrants.canWrite(context, chosen) }
            if (!ok) {
                snackbar.showSnackbar("${AppInfo.NAME} cannot write to that folder. Choose another one.")
                return@launch
            }
            val name = withContext(Dispatchers.IO) { DriveGrants.nameFor(chosen, DriveSource.rootName(context, chosen)) }
            val store = configState ?: return@launch
            val before = store.flow.value.treeUri
            // A run going to the old destination ends first: it must not write on while the choice changes under it.
            if (before != null && before != chosen) withContext(Dispatchers.IO) { BackupScheduler.stopAndWait(context) }
            store.update { it.withDestination(chosen, name) }
            if (before != null && before != chosen && DriveGrants.canRelease(before, drives, chosen)) {
                withContext(Dispatchers.IO) { SafGrants.release(context, before) }
            }
            BackupOutcomes.consumed(context)
        }
    }
    val start = rememberStartBackup()

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { PushedTopBar("Back up photos", onBack, scroll) },
    ) { padding ->
        // Nothing is drawn until the stores are read (a few milliseconds): no flash of "choose a drive" for someone who has one.
        if (configState == null) return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, top = padding.calculateTopPadding(), bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
        ) {
            item(key = "status") {
                StatusCard(
                    config = config,
                    dest = dest,
                    overview = overview,
                    work = work,
                    onChoose = { pick.launch(null) },
                    onBackUp = {
                        haptics.perform(HapticFeedbackType.Confirm)
                        start()
                    },
                    onStop = { BackupScheduler.stop(context) },
                )
            }
            item(key = "message") {
                val message = finish?.let { BackupMessages.finish(it.result, config.destName) }
                AnimatedVisibility(
                    visible = message != null && !work.active,
                    enter = fadeIn(LocalMotion.current.effects()),
                    exit = fadeOut(LocalMotion.current.effects()),
                ) {
                    message?.let { m ->
                        Banner(
                            text = m.title + ". " + m.body,
                            icon = if (m.tone == BackupMessage.Tone.INFO) Icons.Outlined.Info else Icons.Outlined.FolderOff,
                            tone = if (m.tone == BackupMessage.Tone.INFO) BannerTone.INFO else BannerTone.WARNING,
                            actions = listOf(BannerAction("Dismiss") { BackupOutcomes.consumed(context) }),
                            modifier = Modifier.padding(top = Spacing.s),
                        )
                    }
                }
            }
            if (overview?.heldByVault == true && !work.active) {
                item(key = "vault-hold") {
                    val m = BackupMessages.vaultHold()
                    Banner(
                        text = m.title + ". " + m.body,
                        icon = Icons.Outlined.Lock,
                        tone = BannerTone.WARNING,
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
            if (tree != null && TreeIds.isPhoneStorage(tree)) {
                item(key = "phone") {
                    Banner(
                        text = "This folder is on the phone itself. A copy here does not protect photos if the phone is lost.",
                        icon = Icons.Outlined.Info,
                        tone = BannerTone.NEUTRAL,
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
            if (tree != null && placesHidden) {
                item(key = "places") {
                    Banner(
                        text = BackupPageText.PLACES_HIDDEN,
                        icon = Icons.Outlined.Info,
                        tone = BannerTone.NEUTRAL,
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
            item(key = "where") { GroupLabel("Where", Modifier.padding(top = Spacing.sm)) }
            // The card above already offers "Choose a folder or drive" until there is one.
            val whereRows = if (tree == null) 1 else 3
            if (tree != null) {
                item(key = "destination") {
                    NavRow(
                        title = "Destination",
                        summary = config.destName + "\n" + BackupPageText.destination(dest.state, dest.freeBytes),
                        shape = segmentShape(0, whereRows),
                        onClick = { pick.launch(null) },
                        icon = Icons.Outlined.Usb,
                        trailingText = "Change",
                    )
                }
            }
            item(key = "drives") {
                NavRow(
                    title = "Drives and folders",
                    summary = "Browse and copy from a drive, and remove the ones you added",
                    shape = segmentShape(if (tree == null) 0 else 1, whereRows),
                    onClick = onOpenDrives,
                    icon = Icons.Outlined.Folder,
                )
            }
            if (tree != null) {
                item(key = "forget") {
                    NavRow(
                        title = "Stop using this destination",
                        summary = "Photos forgets it. Files already copied stay where they are.",
                        shape = segmentShape(2, whereRows),
                        onClick = { forget = true },
                        icon = Icons.AutoMirrored.Outlined.Undo,
                    )
                }
            }
            item(key = "what") { GroupLabel("What to back up", Modifier.padding(top = Spacing.sm)) }
            item(key = "folders") {
                val names = remember(config.albums, albums) { chosenNames(config.albums, albums) }
                NavRow(
                    title = "Folders",
                    summary = BackupPageText.folders(names) + "\nThe Vault and Trash are never backed up.",
                    shape = segmentShape(0, 2),
                    onClick = { chooseFolders = true },
                    icon = Icons.Outlined.PhotoLibrary,
                )
            }
            item(key = "layout") {
                RowSurface(segmentShape(1, 2)) {
                    Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical).animateContentSize(LocalMotion.current.spatial())) {
                        Text("Folder layout", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            BackupPageText.layout(config.arrangement),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SegmentedChoice(
                            labels = BackupArrangement.entries.map { it.label },
                            selected = config.arrangement.ordinal,
                            onSelect = { i -> configState?.update { it.copy(arrangement = BackupArrangement.entries[i]) } },
                            description = "Folder layout",
                            modifier = Modifier.padding(top = Spacing.s),
                        )
                    }
                }
            }
            item(key = "auto-label") { GroupLabel("Automatic", Modifier.padding(top = Spacing.sm)) }
            item(key = "auto") {
                RowSurface(
                    segmentShape(0, 1),
                    onClick = {
                        val turnOn = !config.autoOnOpen
                        configState?.update { it.copy(autoOnOpen = turnOn) }
                        // A start that is only waiting for its retry must not run after the user turned this off.
                        if (!turnOn) BackupScheduler.cancelWaitingAutomatic(context)
                    },
                    role = Role.Switch,
                    semantics = { toggleableState = ToggleableState(config.autoOnOpen) },
                ) {
                    RowContent(
                        title = "When I open the app and the drive is there",
                        supporting = "Starts a backup of new photos. Off by default.",
                    ) { SettingSwitch(config.autoOnOpen, enabled = true, onChange = null) }
                }
            }
            item(key = "privacy") {
                Text(
                    "Backup copies go only to the folder or drive you choose. Nothing is sent anywhere else. " +
                        "${AppInfo.NAME} never deletes anything from this phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.m),
                )
            }
        }
    }

    if (chooseFolders) {
        FoldersSheet(
            albums = albums,
            chosen = config.albums,
            onToggle = { key -> configState?.update { it.toggled(key) } },
            onDismiss = { chooseFolders = false },
        )
    }
    if (forget) {
        AlertDialog(
            onDismissRequest = { forget = false },
            title = { Text("Stop using ${config.destName.ifBlank { "this destination" }}?") },
            text = { Text("Photos forgets where to back up. Nothing is deleted, on the drive or on this phone. Choosing the same drive again goes on from where this one stopped.") },
            confirmButton = {
                TextButton(onClick = {
                    forget = false
                    val old = config.treeUri
                    scope.launch {
                        // The run ends first, then the choice goes: a run must not be left writing to a forgotten place.
                        withContext(Dispatchers.IO) { BackupScheduler.stopAndWait(context) }
                        configState?.update { it.withoutDestination() }
                        // A drive that is also in "Drives and folders" keeps its permission.
                        if (old != null && DriveGrants.canRelease(old, drives, null)) withContext(Dispatchers.IO) { SafGrants.release(context, old) }
                        BackupOutcomes.consumed(context)
                    }
                }) { Text("Stop using") }
            },
            dismissButton = { TextButton(onClick = { forget = false }) { Text("Cancel") } },
        )
    }
}

/** The names of the chosen folders that exist on this phone now. */
private fun chosenNames(chosen: Set<String>, albums: List<Album>): List<String> {
    val keys = chosen.mapTo(HashSet(), BackupSelection::normal)
    return albums.filter { BackupSelection.normal(it.key) in keys }.map { it.name }
}

/** Whether [tree] can be written to now and how much room it has. Blocking. */
private fun destinationOf(context: Context, tree: String): Dest {
    if (!SafGrants.canWrite(context, tree)) return Dest(DestState.NO_ACCESS)
    if (!DriveSource.isReachable(context, tree)) return Dest(DestState.NOT_CONNECTED)
    return Dest(DestState.CONNECTED, runCatching { SafBackupTarget(context, Uri.parse(tree)).freeBytes() }.getOrNull())
}

/**
 * The big card at the top: the invitation before a destination is chosen, then the state of the backup (not backed up
 * yet, last backup), "Back up now", and while a run goes its progress and "Stop".
 */
@Composable
private fun StatusCard(
    config: BackupConfig,
    dest: Dest,
    overview: BackupOverview?,
    work: BackupWorkState,
    onChoose: () -> Unit,
    onBackUp: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = Modifier.fillMaxWidth().dotOutlined().animateContentSize(LocalMotion.current.spatial()),
    ) {
        Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            if (!config.hasDestination) {
                IconWell(Icons.Outlined.Backup, size = WellSize.LARGE, tone = WellTone.PRIMARY)
                Text("Copy new photos to a drive or folder", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Pick a USB drive, memory card or a folder. Photos copies each new photo and video there once, reads every copy back to check it, " +
                        "and never deletes anything from this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onChoose) { Text(dotCase("Choose a folder or drive")) }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    IconWell(Icons.Outlined.Backup, tone = WellTone.PRIMARY)
                    Column(Modifier.weight(1f)) {
                        Text(config.destName.ifBlank { "Backup" }, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            BackupPageText.destination(dest.state, dest.freeBytes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (work.active) {
                    Text(BackupPageText.progress(work), style = MaterialTheme.typography.bodyMedium)
                    // "Paused: phone is warm", "Slowed: low memory" (perf/ScanBudget): why a run that has begun or is queued is not moving.
                    // After the app's process died the lines are gone but the retry is still queued: what the phone says now is why.
                    LaunchedEffect(Unit) {
                        withContext(Dispatchers.IO) { Perf.pauseNow(BackupPass.job(auto = true))?.let { Perf.status.showIfAbsent(BackupPass.JOB, it) } }
                    }
                    rememberScanCondition(BackupPass.JOB)?.let(BackupPageText::pausedLine)?.let { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    LinearProgressIndicator(progress = { BackupPageText.fraction(work) }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = onStop) { Text(dotCase("Stop")) }
                } else {
                    val held = overview?.heldByVault == true
                    Text(
                        when {
                            overview == null -> "Counting"
                            held -> BackupMessages.VAULT_FIRST
                            else -> BackupPageText.pending(overview.pending)
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val tooBig = BackupPageText.tooBig(overview?.skipped ?: 0)
                    Text(
                        BackupText.lastBackup(overview?.lastRun) + if (tooBig.isEmpty()) "" else "\n$tooBig",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onBackUp, enabled = dest.state == DestState.CONNECTED && !held) { Text(dotCase("Back up now")) }
                }
            }
        }
    }
}

/**
 * "Back up now" asks once for permission to show the progress notification (Android 13 and later), then starts the
 * run whatever the answer is: the run does not need the notification, it only hides it.
 */
@Composable
internal fun rememberStartBackup(): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        BackupScheduler.start(context)
    }
    return remember(context, ask) {
        {
            val needs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needs) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else BackupScheduler.start(context)
        }
    }
}
