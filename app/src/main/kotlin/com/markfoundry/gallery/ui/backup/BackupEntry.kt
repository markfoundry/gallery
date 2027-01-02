package com.markfoundry.gallery.ui.backup

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.text.style.TextAlign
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
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.cloud.engine.KeyPresence
import com.markfoundry.sealedbucket.backup.cloud.engine.keyPresence
import com.markfoundry.gallery.backup.BackupTruth
import com.markfoundry.gallery.backup.BackupWatch
import com.markfoundry.gallery.backup.BackupWatchState
import com.markfoundry.gallery.backup.BackupWorkState
import com.markfoundry.gallery.backup.CloudAuto
import com.markfoundry.gallery.backup.MobileData
import com.markfoundry.gallery.backup.MobileRun
import com.markfoundry.gallery.backup.SafBackupTarget
import com.markfoundry.gallery.backup.selected.SelectedBackups
import com.markfoundry.gallery.backup.selected.SelectedSet
import com.markfoundry.gallery.backup.selected.SelectedText
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.ShareStores
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteFacts
import com.markfoundry.gallery.backup.cloud.restore.PhoneRestoreQueue
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.drive.DriveGrants
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.DriveStores
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.Album
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupText
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.rememberScanCondition
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryGate
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryText
import com.markfoundry.gallery.ui.cloudlib.LibraryFilter
import com.markfoundry.gallery.ui.cloudlib.RestoreCard
import com.markfoundry.gallery.ui.cloudlib.SavedCopies
import com.markfoundry.gallery.ui.cloudlib.SavedCopiesSheet
import com.markfoundry.gallery.ui.cloudlib.SavedCopiesText
import com.markfoundry.gallery.ui.cloudlib.rememberReturns
import com.markfoundry.gallery.ui.cloudlib.rememberSavedCopies
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.settings.DetailsSheet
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
import com.markfoundry.gallery.ui.freeup.FreeUpRow
import com.markfoundry.gallery.ui.freeup.FreeUpText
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
 * Settings > Backup (route `backup`): choose where copies go, what to copy and how to arrange it, then "Back
 * up now". A run is a foreground job that copies one file at a time, reads every copy back to check it, goes on from where it stopped,
 * and never deletes anything from this phone (taking backed-up photos off the phone is the separate, user-started Free up space).
 * The destination is a folder or drive the user picked with the system picker; nothing is sent anywhere else.
 */
@Composable
fun BackupEntry(
    vm: LibraryViewModel,
    onBack: () -> Unit,
    onOpenDrives: () -> Unit,
    onOpenFreeUp: () -> Unit,
    // cloudlib: the bucket's list, on a chip when one is asked for (the restore card's Show them opens Not restored).
    onOpenCloudLibrary: (LibraryFilter?) -> Unit = {},
) {
    var setup by rememberSaveable { mutableStateOf(false) }
    var links by rememberSaveable { mutableStateOf(false) }
    // After a cloud destination is set up the folders to back up are asked for, once.
    var askFolders by rememberSaveable { mutableStateOf(false) }
    if (links) {
        ShareLinksPage(onClose = { links = false })
        return
    }
    if (!setup) {
        BackupPage(
            vm, onBack, onOpenDrives, onOpenFreeUp, onOpenCloud = { setup = true }, onOpenCloudLibrary, onOpenLinks = { links = true },
            askFolders = askFolders, onFoldersAsked = { askFolders = false },
        )
        return
    }
    val cloudStore = rememberOpenedStore(CloudStores::config) ?: return
    // What the setup keeps (the choices, the old retry and permission) it keeps inside its own commit (CloudSetupPage), so this only closes the page and asks for the folders.
    CloudSetupPage(
        initial = cloudStore.flow.value,
        onClose = { setup = false },
        onDone = {
            askFolders = true
            setup = false
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupPage(
    vm: LibraryViewModel,
    onBack: () -> Unit,
    onOpenDrives: () -> Unit,
    onOpenFreeUp: () -> Unit,
    onOpenCloud: () -> Unit,
    onOpenCloudLibrary: (LibraryFilter?) -> Unit,
    onOpenLinks: () -> Unit,
    askFolders: Boolean,
    onFoldersAsked: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHaptics.current
    // The two files are read off the main thread the first time (rememberOpenedStore), so nothing here blocks a frame.
    val configState = rememberOpenedStore(BackupStores::config)
    val config = configState.valueOr(BackupConfig())
    val cloudState = rememberOpenedStore(CloudStores::config)
    val cloud = cloudState.valueOr(CloudConfig())
    val isCloud = config.isCloud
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
    // What Stop using says first about the links made on this phone (how many still work), read before its question opens.
    var forgetLinks by rememberSaveable { mutableStateOf("") }
    var allowAsk by rememberSaveable { mutableStateOf(false) }
    // "Back up new items on mobile data" asks before it turns on: that answer is the permission.
    var mobileAsk by rememberSaveable { mutableStateOf(false) }
    var showCode by remember { mutableStateOf(false) }
    // The recovery code's screens: the check of a typed copy, and which ask the screen-lock confirmation in flight is for. Never saved with the screen's state: a rebuilt screen opens nothing.
    var checkCode by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<CodeAccess.Ask?>(null) }
    // "Saved copies" (docs/CLOUD_BACKUP.md 13.9): its sheet, its Clear's question, and a count read again after a change or a return to the screen.
    var savedSheet by remember { mutableStateOf(false) }
    // "How backup works": the long explanations, behind one row.
    var how by rememberSaveable { mutableStateOf(false) }
    var savedClearing by remember { mutableStateOf(false) }
    var savedVersion by remember { mutableIntStateOf(0) }
    val savedReturns = rememberReturns()
    var reload by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        reload++
        // The restore's state as saved: Back up now is off while one goes, and the card shows where it is.
        RestoreScheduler.refreshSoon(context)
        onPauseOrDispose {}
    }

    val tree = config.treeUri
    val targetId = config.cloudTarget ?: tree?.let(BackupTargetIds::saf)
    // The ending of the last run is kept past the app: bring it back for this destination (a different one is not shown).
    LaunchedEffect(targetId) { if (targetId != null) withContext(Dispatchers.IO) { BackupOutcomes.restore(context, targetId) } }
    val finish = shown?.takeIf { targetId != null && it.target == targetId }
    // Null until read: the Cloud library row waits for it (never shown for a key that is not there); the rest reads it as there.
    val keyRead by produceState<Boolean?>(null, isCloud, reload) { value = !isCloud || withContext(Dispatchers.IO) { CloudSession.phoneRepository(context).keyPresence() != KeyPresence.NONE } }
    val hasKey = keyRead ?: true
    val libraryRow = CloudLibraryGate.shown(isCloud, keyRead == true)
    // Read only with a bucket set up (the row is shown with the library's).
    val saved = if (libraryRow) rememberSavedCopies(savedVersion to savedReturns) else null
    // A restore from the bucket shows its card here too (design 1 D). Its queue is built only for a bucket: with a drive nothing of it is read.
    val restore = remember(context, isCloud) { if (isCloud) PhoneRestoreQueue(context) { null } else null }
    val restoreNow by RestoreScheduler.state.collectAsStateWithLifecycle()
    val dest by produceState(Dest(if (!config.hasDestination) DestState.NONE else DestState.CHECKING), tree, isCloud, cloud, hasKey, reload, work.active) {
        value = when {
            isCloud -> Dest(if (hasKey && cloud.allowed) DestState.CONNECTED else DestState.NO_ACCESS)
            tree == null -> Dest(DestState.NONE)
            else -> withContext(Dispatchers.IO) { destinationOf(context, tree) }
        }
    }
    LaunchedEffect(askFolders) {
        if (askFolders) {
            chooseFolders = true
            onFoldersAsked()
        }
    }
    val lock = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val open = CodeAccess.onLockResult(asked, r.resultCode == Activity.RESULT_OK)
        asked = null
        when (open) {
            CodeAccess.Ask.SHOW -> showCode = true
            CodeAccess.Ask.CHECK -> checkCode = true
            null -> Unit
        }
    }
    // Showing the code, and checking a typed copy of it, both start here: the screen lock first. No screen lock: the code stays hidden, and a typed copy may still be checked.
    fun askForCode(ask: CodeAccess.Ask) {
        val prompt = if (ask == CodeAccess.Ask.SHOW) CloudText.LOCK_PROMPT_TEXT else RecoveryText.CHECK_PROMPT_TEXT
        val intent = context.getSystemService(KeyguardManager::class.java)?.takeIf { it.isDeviceSecure }?.createConfirmDeviceCredentialIntent(CloudText.LOCK_PROMPT_TITLE, prompt)
        when (CodeAccess.onAsk(ask, deviceSecure = intent != null)) {
            CodeAccess.Next.ConfirmLock -> intent?.let {
                asked = ask
                lock.launch(it)
            }
            CodeAccess.Next.NeedsLock -> scope.launch { snackbar.showSnackbar(CloudText.NEEDS_LOCK) }
            CodeAccess.Next.Type -> checkCode = true
        }
    }
    val overview by produceState<BackupOverview?>(null, items, config, work.active, cloud.mobileAllowed, cloud.mobileLimitBytes) {
        val list = items
        // The library changes in bursts (a camera roll syncing, a scan): wait for it to settle before planning the whole ledger.
        if (list != null) delay(OVERVIEW_SETTLE_MS)
        // The drive is looked at too (when it is there): a copy deleted on it must count as not backed up.
        value = if (list == null) value else withContext(Dispatchers.IO) { BackupStatus.read(context, config, list, checkDrive = true) ?: value }
    }

    // "Keep backups going": what on this phone holds a backup back, read each time the page comes to the front. Only a bucket's backup runs unattended.
    val mobileOn = isCloud && cloud.autoBackup && cloud.mobileAllowed
    val keepGoingRead by produceState<KeepGoing.Phone?>(null, isCloud, reload) { value = if (isCloud) withContext(Dispatchers.IO) { KeepGoingPhone.read(context) } else null }
    // The card is told by the page, which has the stores open, whether new items may go on mobile data.
    val keepGoing = keepGoingRead?.copy(mobileAllowed = mobileOn)
    // The link as it is when the page comes to the front, read only while new items may go on mobile data: roaming and Data Saver are said in words.
    val mobileLink by produceState<MobileData.Link?>(null, mobileOn, reload) { value = if (mobileOn) withContext(Dispatchers.IO) { MobileRun.link(context) } else null }
    val watch = rememberOpenedStore(BackupWatch::store).valueOr(BackupWatchState())
    // Counted up when Android answers the permission request, so the banner goes as soon as it is allowed.
    var placesAsked by remember { mutableIntStateOf(0) }
    val placesHidden = remember(reload, placesAsked) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED
    }
    // Android asks once or twice and then answers "no" without a dialog: the app's settings are the way then.
    val askPlaces = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        placesAsked++
        if (!granted) KeepGoingPhone.openAppSettings(context)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val chosen = uri.toString()
            val store = configState ?: return@launch
            // A bucket is left only through "Stop using" and its confirmation: it removes the key and the only copy of the recovery code from this phone, and nothing here asks.
            if (store.flow.value.needsStopUsingBeforeADrive) {
                snackbar.showSnackbar(CloudText.STOP_USING_FIRST)
                return@launch
            }
            val ok = withContext(Dispatchers.IO) { SafGrants.take(context, chosen, write = true) && SafGrants.canWrite(context, chosen) }
            if (!ok) {
                snackbar.showSnackbar("${AppInfo.NAME} cannot write to that folder. Choose another one.")
                return@launch
            }
            val name = withContext(Dispatchers.IO) { DriveGrants.nameFor(chosen, DriveSource.rootName(context, chosen)) }
            val before = store.flow.value.treeUri
            // A run going to the old destination ends first: it must not write on while the choice changes under it, and work that waits
            // for the cloud's rules (an unmetered network, the charger) must not be left to start for the drive.
            if (store.flow.value.endsWorkWhenChangedTo(chosen)) withContext(Dispatchers.IO) { BackupScheduler.stopAndWait(context) }
            store.update { it.withDestination(chosen, name) }
            withContext(Dispatchers.IO) { BackupScheduler.cancelRetries(context) }
            if (before != null && before != chosen && DriveGrants.canRelease(before, drives, chosen)) {
                withContext(Dispatchers.IO) { SafGrants.release(context, before) }
            }
            BackupOutcomes.consumed(context)
        }
    }
    val start = rememberStartBackup()
    // The selections that were asked to be backed up and are not finished (docs/BACKUP_SELECTED.md); read off the main thread.
    val selected by produceState(SelectedSet(), context) { withContext(Dispatchers.IO) { SelectedBackups.store(context) }.set.collect { value = it } }

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { PushedTopBar(BackupPageText.TITLE, onBack, scroll) },
    ) { padding ->
        // Until the stores are read (a few milliseconds) only a thin bar is drawn: no flash of "choose a drive" for someone who has one, and no blank page.
        if (configState == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = padding.calculateTopPadding()))
            return@Scaffold
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = Spacing.centredSide(maxWidth)
            LazyColumn(
                // The list scrolls across the whole width; a wide screen (landscape, a tablet) centres the column with padding, not a card and a control stretched across it.
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = side, end = side, top = padding.calculateTopPadding(), bottom = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
            ) {
                item(key = "status") {
                    StatusCard(
                        config = config,
                        cloud = cloud,
                        hasKey = hasKey,
                        dest = dest,
                        overview = overview,
                        work = work,
                        restoring = start.restoring,
                        onChoose = { pick.launch(null) },
                        onChooseCloud = onOpenCloud,
                        onTurnOn = { allowAsk = true },
                        onBackUp = {
                            haptics.perform(HapticFeedbackType.Confirm)
                            start()
                        },
                        onStop = { BackupScheduler.stopOffMain(context) },
                    )
                }
                // Under the card, what needs the user first: a restore that goes, a selection that failed, the last run's ending, then the warnings, then what is only said.
                if (restore != null && restoreNow.status != RestoreStatus.IDLE) {
                    item(key = "restore") {
                        RestoreCard(restore, onShowFailed = { onOpenCloudLibrary(LibraryFilter.NOT_RESTORED) }, onOpenBackup = null)
                    }
                }
                val selectedCard = targetId?.let { SelectedText.card(selected, it, running = work.selectedRunning, queued = work.active && !work.selectedRunning, parked = watch.selectedParked.isNotEmpty()) }
                if (selectedCard != null) {
                    item(key = "selected") {
                        val failed = selectedCard.action == SelectedText.RETRY
                        Banner(
                            text = SelectedText.CARD_TITLE + ". " + selectedCard.line,
                            icon = if (failed) Icons.Outlined.FolderOff else Icons.Outlined.Info,
                            tone = if (failed) BannerTone.WARNING else BannerTone.INFO,
                            // While it runs or waits its turn the main card's Stop is the only button; after a Stop or a failure it is started again, or taken off the list.
                            actions = selectedCard.action?.let { action ->
                                listOf(
                                    if (start.restoring) BannerAction.disabled(action) else BannerAction(action) {
                                        haptics.perform(HapticFeedbackType.Confirm)
                                        scope.launch(Dispatchers.IO) { if (failed) SelectedBackups.retry(context) else SelectedBackups.resume(context) }
                                    },
                                    BannerAction(SelectedText.FORGET) { scope.launch(Dispatchers.IO) { SelectedBackups.forget(context) } },
                                )
                            }.orEmpty(),
                            modifier = Modifier.padding(top = Spacing.s),
                        )
                    }
                }
                item(key = "message") {
                    val message = finish?.let { BackupMessages.finish(it.result, config.destName, cloud = isCloud) }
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
                // Only some photos can be seen: the count above is of those alone, and the page must not read as a complete backup.
                if (overview?.partial == true) {
                    item(key = "partial") {
                        Banner(
                            text = BackupPageText.PARTIAL_ACCESS,
                            icon = Icons.Outlined.Info,
                            tone = BannerTone.WARNING,
                            actions = listOf(BannerAction(BackupPageText.PARTIAL_BUTTON) { KeepGoingPhone.openAppSettings(context) }),
                            modifier = Modifier.padding(top = Spacing.s),
                        )
                    }
                }
                // A cloud whose recovery code was not checked yet: the code is the only way to its photos on a new phone.
                if (CodeAccess.reminderShown(isCloud, keyRead, cloudState != null, cloud)) {
                    item(key = "code-reminder") {
                        RecoveryCodeCard(onCheck = { askForCode(CodeAccess.Ask.CHECK) }, modifier = Modifier.padding(top = Spacing.s))
                    }
                }
                // What the count alone does not say: files that have waited more than a day, and Android's daily limit.
                val truth = if (isCloud) BackupTruth.lines(watch, overview?.pending ?: 0, work.running, System.currentTimeMillis(), bigWaiting = overview?.bigWaiting ?: 0, autoOn = cloud.autoBackup, unrestricted = keepGoing?.unrestricted == true) else emptyList()
                if (truth.isNotEmpty()) {
                    item(key = "truth") {
                        Banner(text = truth.joinToString("\n"), icon = Icons.Outlined.Info, tone = BannerTone.NEUTRAL, modifier = Modifier.padding(top = Spacing.s))
                    }
                }
                // What new items wait for while they may go on mobile data: the limit, roaming, Data Saver.
                val mobileLine = MobileText.line(mobileOn && !work.running, mobileLink, overview?.mobileNew ?: 0, overview?.mobileWaiting ?: 0, MobileData.spent(watch, MobileData.dayOf(System.currentTimeMillis())), cloud.mobileLimitBytes)
                if (mobileLine != null) {
                    item(key = "mobile-line") {
                        Banner(text = mobileLine, icon = Icons.Outlined.Info, tone = BannerTone.NEUTRAL, modifier = Modifier.padding(top = Spacing.s))
                    }
                }
                // A phone that had its cloud before the app backed up by itself, and could not be told by a notice: said here once, until dismissed.
                if (isCloud && BackupTruth.showsAutoOn(watch, cloud.autoBackup)) {
                    item(key = "auto-on") {
                        Banner(
                            text = CloudText.AUTO_ON_BANNER,
                            icon = Icons.Outlined.Info,
                            tone = BannerTone.INFO,
                            actions = listOf(BannerAction(CloudText.AUTO_ON_OK) { BackupScheduler.automaticSeen(context) }),
                            modifier = Modifier.padding(top = Spacing.s),
                        )
                    }
                }
                keepGoing?.let { phone -> keepGoingItems(phone) { KeepGoingPhone.open(context, it) } }
                if (isCloud) {
                    item(key = "when") { GroupLabel(BackupPageText.WHEN_GROUP, Modifier.padding(top = Spacing.sm)) }
                    item(key = "cloud-auto") {
                        RowSurface(
                            segmentShape(0, 2),
                            onClick = {
                                val on = !cloud.autoBackup
                                cloudState?.update { it.copy(autoBackup = on) }
                                // The automatic backup's own work comes or goes with the switch, and a run it started that only waits goes with it.
                                CloudAuto.ensure(context)
                                // Off means off now: a run the app started by itself is stopped too, not left to go on for hours.
                                if (!on) BackupScheduler.cancelAutomatic(context) else BackupScheduler.automaticTurnedOn(context)
                            },
                            role = Role.Switch,
                            semantics = { toggleableState = ToggleableState(cloud.autoBackup) },
                        ) {
                            RowContent(title = CloudText.AUTO_TITLE, supporting = CloudText.autoLine(cloud.autoBackup)) { SettingSwitch(cloud.autoBackup, enabled = true, onChange = null) }
                        }
                    }
                    item(key = "cloud-charging") {
                        RowSurface(
                            segmentShape(1, 2),
                            onClick = {
                                cloudState?.update { it.copy(chargingOnly = !it.chargingOnly) }
                                // Work that is waiting was started under the old rule and is queued again under the new one; a run that is going is stopped only when the new rule is the stricter.
                                BackupScheduler.reapplyRules(context, stricter = !cloud.chargingOnly)
                            },
                            role = Role.Switch,
                            semantics = { toggleableState = ToggleableState(cloud.chargingOnly) },
                        ) {
                            RowContent(title = CloudText.CHARGING_TITLE, supporting = CloudText.chargingLine(cloud.chargingOnly)) { SettingSwitch(cloud.chargingOnly, enabled = true, onChange = null) }
                        }
                    }
                    item(key = "mobile") { GroupLabel(BackupPageText.MOBILE_GROUP, Modifier.padding(top = Spacing.sm)) }
                    item(key = "cloud-mobile") {
                        // Off by default. On only through the question (the permission); off at once, and its run stops with it. Without the automatic backup there is nothing it adds to.
                        val usable = MobileText.enabled(cloud.autoBackup, cloud.mobileAllowed)
                        RowSurface(
                            segmentShape(0, 2),
                            modifier = Modifier.testTag("backup-mobile-data-switch"),
                            enabled = usable,
                            onClick = {
                                if (cloud.mobileAllowed) {
                                    cloudState?.update { it.withMobileData(false, 0) }
                                    CloudAuto.ensure(context)
                                    BackupScheduler.cancelMobile(context)
                                } else {
                                    mobileAsk = true
                                }
                            },
                            role = Role.Switch,
                            semantics = { toggleableState = ToggleableState(cloud.mobileAllowed) },
                        ) {
                            RowContent(title = MobileText.TITLE, supporting = MobileText.rowLine(cloud.autoBackup, cloud.mobileAllowed, cloud.mobileLimitBytes), enabled = usable) {
                                SettingSwitch(cloud.mobileAllowed, enabled = usable, onChange = null)
                            }
                        }
                    }
                    item(key = "cloud-mobile-limit") {
                        // Read by the next look and the next run; what was sent today stays counted whatever is chosen.
                        RowSurface(segmentShape(1, 2)) {
                            Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)) {
                                Text(MobileText.LIMIT_TITLE, style = MaterialTheme.typography.bodyLarge)
                                Text(MobileText.LIMIT_SUMMARY, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SegmentedChoice(
                                    labels = MobileText.limitLabels(),
                                    selected = MobileText.limitIndex(cloud.mobileLimitBytes),
                                    onSelect = { i -> cloudState?.update { it.copy(mobileLimitBytes = MobileData.LIMITS[i]) } },
                                    enabled = mobileOn,
                                    description = MobileText.LIMIT_TITLE,
                                    modifier = Modifier.padding(top = Spacing.s).testTag("backup-mobile-data-limit-choice"),
                                )
                            }
                        }
                    }
                }
                // A drive's one rule. It starts a backup for a drive, so it can be turned on once one is chosen; "Stop using" keeps the choice for the next drive, so it can always be turned off.
                if (!isCloud && (tree != null || config.autoOnOpen)) item(key = "auto-label") { GroupLabel(BackupPageText.WHEN_GROUP, Modifier.padding(top = Spacing.sm)) }
                if (!isCloud && (tree != null || config.autoOnOpen)) item(key = "auto") {
                    val hasDrive = tree != null
                    val autoEnabled = BackupPageText.autoEnabled(hasDrive, config.autoOnOpen)
                    RowSurface(
                        segmentShape(0, 1),
                        enabled = autoEnabled,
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
                            title = BackupPageText.AUTO_TITLE,
                            supporting = BackupPageText.autoSummary(hasDrive, config.autoOnOpen),
                            enabled = autoEnabled,
                        ) { SettingSwitch(config.autoOnOpen, enabled = autoEnabled, onChange = null) }
                    }
                }
                if (config.hasDestination) {
                    item(key = "what") { GroupLabel(BackupPageText.FOLDERS_GROUP, Modifier.padding(top = Spacing.sm)) }
                    item(key = "folders") {
                        val names = remember(config.albums, albums) { chosenNames(config.albums, albums) }
                        NavRow(
                            title = "Folders to back up",
                            summary = BackupPageText.folders(names),
                            shape = segmentShape(0, if (isCloud) 1 else 2),
                            onClick = { chooseFolders = true },
                            icon = Icons.Outlined.PhotoLibrary,
                        )
                    }
                    // A cloud has no folders of its own: each file is filed under an id, so the folder layout is for drives.
                    if (!isCloud) item(key = "layout") {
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
                    // For a drive and for a cloud: without the permission Android blanks the place inside every copy. It is about what a copy holds, so it sits with the folders.
                    if (placesHidden) {
                        item(key = "places") {
                            Banner(
                                text = BackupPageText.placesHidden(isCloud),
                                icon = Icons.Outlined.Info,
                                tone = BannerTone.NEUTRAL,
                                actions = listOf(BannerAction(BackupPageText.PLACES_BUTTON) { askPlaces.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }),
                                modifier = Modifier.padding(top = Spacing.s),
                            )
                        }
                    }
                }
                if (isCloud) {
                    // The cloud itself: its name, what is in it, the switch that allows sending and reading, and the code.
                    val cloudRows = cloudRowCount(libraryRow)
                    val below = if (libraryRow) LIBRARY_ROWS else 0
                    item(key = "cloud") { GroupLabel(BackupPageText.CLOUD_GROUP, Modifier.padding(top = Spacing.sm)) }
                    item(key = "cloud-destination") {
                        NavRow(
                            title = config.destName.ifBlank { "Destination" },
                            summary = MobileText.destination(BackupPageText.cloudDestination(hasKey, cloud.allowed, cloud.chargingOnly), mobileOn, hasKey && cloud.allowed),
                            shape = segmentShape(0, cloudRows),
                            onClick = onOpenCloud,
                            icon = Icons.Outlined.Cloud,
                        )
                    }
                    if (libraryRow) {
                        item(key = "cloud-library") {
                            NavRow(
                                title = CloudLibraryText.TITLE,
                                summary = CloudLibraryText.BACKUP_PAGE_ROW,
                                shape = segmentShape(1, cloudRows),
                                onClick = { onOpenCloudLibrary(null) },
                                icon = Icons.Outlined.CloudDownload,
                            )
                        }
                        item(key = "cloud-saved") {
                            NavRow(
                                title = SavedCopiesText.TITLE,
                                summary = SavedCopiesText.line(saved),
                                shape = segmentShape(2, cloudRows),
                                onClick = { savedSheet = true },
                                icon = Icons.Outlined.SdStorage,
                            )
                        }
                        item(key = "cloud-links") {
                            NavRow(
                                title = ShareLinksText.TITLE,
                                summary = ShareLinksText.ROW_SUMMARY,
                                shape = segmentShape(3, cloudRows),
                                onClick = onOpenLinks,
                                icon = Icons.Outlined.Link,
                            )
                        }
                    }
                    item(key = "cloud-allow") {
                        RowSurface(
                            segmentShape(1 + below, cloudRows),
                            onClick = { if (cloud.allowed) cloudState?.update { it.withConsent(false) } else allowAsk = true },
                            role = Role.Switch,
                            semantics = { toggleableState = ToggleableState(cloud.allowed) },
                        ) {
                            RowContent(title = CloudText.CONSENT_ROW_TITLE, supporting = CloudText.consentRowSummary(cloud.allowed), icon = Icons.Outlined.Lock) { SettingSwitch(cloud.allowed, enabled = true, onChange = null) }
                        }
                    }
                    item(key = "cloud-code") {
                        NavRow(
                            title = CloudText.SHOW_CODE_ROW,
                            summary = CloudText.SHOW_CODE_SUMMARY,
                            shape = segmentShape(2 + below, cloudRows),
                            onClick = { askForCode(CodeAccess.Ask.SHOW) },
                            icon = Icons.Outlined.Key,
                        )
                    }
                }
                if (tree != null) {
                    val onPhone = TreeIds.isPhoneStorage(tree)
                    item(key = "drive") { GroupLabel(BackupPageText.DRIVE_GROUP, Modifier.padding(top = Spacing.sm)) }
                    item(key = "destination") {
                        NavRow(
                            title = config.destName.ifBlank { "Destination" },
                            summary = BackupPageText.destination(dest.state, dest.freeBytes),
                            shape = segmentShape(0, 1),
                            onClick = { pick.launch(null) },
                            icon = if (onPhone) Icons.Outlined.Folder else Icons.Outlined.Usb,
                        )
                    }
                    if (onPhone) {
                        item(key = "phone") {
                            Banner(text = BackupPageText.ON_THIS_PHONE, icon = Icons.Outlined.Info, tone = BannerTone.NEUTRAL, modifier = Modifier.padding(top = Spacing.s))
                        }
                    }
                }
                // The rest: one more rule, the tools next door, and the long explanations behind one row.
                val more = buildList {
                    if (isCloud) add("cloud-duplicates")
                    if (FreeUpRow.shown(config)) add("freeup")
                    add("drives")
                    add("privacy")
                }
                item(key = "more") { GroupLabel(BackupPageText.MORE_GROUP, Modifier.padding(top = Spacing.sm)) }
                if (isCloud) {
                    item(key = "cloud-duplicates") {
                        // Read by the next run: one that is going keeps what it started with.
                        RowSurface(
                            segmentShape(more.indexOf("cloud-duplicates"), more.size),
                            onClick = { cloudState?.update { it.copy(skipDuplicates = !it.skipDuplicates) } },
                            role = Role.Switch,
                            semantics = { toggleableState = ToggleableState(cloud.skipDuplicates) },
                        ) {
                            RowContent(title = CloudText.DUPLICATES_TITLE, supporting = CloudText.duplicatesSummary(cloud.skipDuplicates, placesHidden)) { SettingSwitch(cloud.skipDuplicates, enabled = true, onChange = null) }
                        }
                    }
                }
                // Free up space works with a drive backup or a cloud, and not with a folder on the phone itself or in Android's own folders.
                if (FreeUpRow.shown(config)) {
                    item(key = "freeup") {
                        NavRow(
                            title = FreeUpText.TITLE,
                            summary = FreeUpText.BACKUP_PAGE_ROW,
                            shape = segmentShape(more.indexOf("freeup"), more.size),
                            onClick = onOpenFreeUp,
                            icon = Icons.Outlined.SdStorage,
                        )
                    }
                }
                item(key = "drives") {
                    NavRow(
                        title = "Drives and folders",
                        summary = "Browse and copy from a drive",
                        shape = segmentShape(more.indexOf("drives"), more.size),
                        onClick = onOpenDrives,
                        icon = Icons.Outlined.Folder,
                    )
                }
                item(key = "privacy") {
                    NavRow(
                        title = BackupPageText.HOW_TITLE,
                        summary = BackupPageText.HOW_SUMMARY,
                        shape = segmentShape(more.indexOf("privacy"), more.size),
                        onClick = { how = true },
                        icon = Icons.Outlined.Info,
                    )
                }
                // Leaving the destination is the page's one destructive step: alone at the foot, in the error colour, and it asks first.
                if (isCloud) {
                    item(key = "cloud-forget") {
                        RowSurface(
                            segmentShape(0, 1),
                            modifier = Modifier.padding(top = Spacing.groupGap).testTag("backup-stop-using-cloud-btn"),
                            onClick = {
                                scope.launch {
                                    forgetLinks = ShareLinksText.stopUsingLine(withContext(Dispatchers.IO) { ShareStores.liveLinks(context) })
                                    forget = true
                                }
                            },
                            role = Role.Button,
                        ) { RowContent(title = CloudText.FORGET_TITLE, supporting = CloudText.FORGET_LINE, icon = Icons.AutoMirrored.Outlined.Undo, destructive = true) }
                    }
                }
                if (tree != null) {
                    item(key = "forget") {
                        RowSurface(
                            segmentShape(0, 1),
                            modifier = Modifier.padding(top = Spacing.groupGap).testTag("backup-stop-using-drive-btn"),
                            onClick = { forget = true },
                            role = Role.Button,
                        ) { RowContent(title = BackupPageText.STOP_USING_DRIVE, supporting = BackupPageText.STOP_USING_DRIVE_LINE, icon = Icons.AutoMirrored.Outlined.Undo, destructive = true) }
                    }
                }
            }
        }
    }

    if (how) {
        DetailsSheet(BackupPageText.HOW_TITLE, onDismiss = { how = false }) {
            // The long sentences the rows no longer carry, whole, each under the name of its group on the page.
            BackupPageText.how(config.hasDestination, isCloud, cloud.autoBackup, mobileOn, cloud.mobileAllowed, cloud.mobileLimitBytes, keepGoing?.let(KeepGoing::makerSteps)).forEach { (heading, body) ->
                Text(heading, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
            Text(BackupPageText.LEAVES_GROUP, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text(
                if (isCloud) {
                    MobileText.privacyLead(mobileOn) +
                        "${CloudText.WHAT_GOES_WITH_THEM} ${CloudText.WHAT_READING_SHOWS} Neither backup deletes anything from the phone, and this one deletes from the cloud only what you choose in the Cloud library and confirm. " +
                        "Taking backed-up photos off the phone is a separate step, Utilities > Cleanup > Free up space, which you start yourself and which moves them to Trash first."
                } else {
                    "Backup copies go only to the folder, drive or cloud you choose. Nothing is sent anywhere else. " +
                        "Neither backup deletes anything from the phone. Taking backed-up photos off the phone is a separate step for drive backups, Utilities > Cleanup > Free up space, " +
                        "which you start yourself and which moves them to Trash first."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("The Vault and Trash are never backed up.", style = MaterialTheme.typography.bodyMedium)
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
    if (allowAsk) {
        AlertDialog(
            onDismissRequest = { allowAsk = false },
            title = { Text(CloudText.CONSENT_TITLE) },
            text = { Text(CloudText.consentBody(cloud.host, cloud.bucket)) },
            confirmButton = {
                TextButton(onClick = {
                    allowAsk = false
                    cloudState?.update { it.withConsent(true) }
                }) { Text(CloudText.CONSENT_ALLOW_SHORT) }
            },
            dismissButton = { TextButton(onClick = { allowAsk = false }) { Text(CloudText.CANCEL) } },
        )
    }
    if (mobileAsk) {
        AlertDialog(
            onDismissRequest = { mobileAsk = false },
            title = { Text(MobileText.ASK_TITLE) },
            text = { Text(MobileText.askBody(cloud.mobileLimitBytes)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        mobileAsk = false
                        // The moment it was allowed is kept: only what the library gets from now on goes over mobile data.
                        cloudState?.update { it.withMobileData(true, System.currentTimeMillis()) }
                        CloudAuto.ensure(context)
                    },
                    modifier = Modifier.testTag("backup-mobile-data-allow-btn"),
                ) { Text(MobileText.ALLOW) }
            },
            dismissButton = { TextButton(onClick = { mobileAsk = false }, modifier = Modifier.testTag("backup-mobile-data-not-now-btn")) { Text(MobileText.NOT_NOW) } },
        )
    }
    if (showCode) RecoveryCodeDialog(cloud, onDismiss = { showCode = false })
    if (checkCode) {
        CheckCodeDialog(
            place = cloud.target,
            onRight = {
                checkCode = false
                // Only a destination that is still this one takes it: the page may have been left on another bucket's setup meanwhile.
                cloudState?.update { it.withCodeConfirmedFor(cloud.target) }
                scope.launch { snackbar.showSnackbar(RecoveryText.CARD_CONFIRMED) }
            },
            onDismiss = { checkCode = false },
        )
    }
    if (savedSheet) {
        SavedCopiesSheet(
            // Off while a restore is on its card, as the library's: the restore reads the saved list.
            clearOff = CloudLibraryText.clearSavedOff(restoreNow.status),
            onClear = {
                savedSheet = false
                savedClearing = true
            },
            onDismiss = {
                savedSheet = false
                savedVersion++
            },
        )
    }
    if (savedClearing) {
        AlertDialog(
            onDismissRequest = { savedClearing = false },
            title = { Text(CloudLibraryText.CLEAR_TITLE) },
            text = { Text(CloudLibraryText.CLEAR_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    savedClearing = false
                    // A restore may have begun while the question was open: then nothing is cleared.
                    if (CloudLibraryText.clearSavedOff(RestoreScheduler.state.value.status) == null) {
                        scope.launch {
                            val cleared = withContext(Dispatchers.IO) { SavedCopies.clearAll(context) }
                            savedVersion++
                            if (!cleared) snackbar.showSnackbar(SavedCopiesText.NOT_CLEARED)
                        }
                    }
                }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(dotCase(CloudLibraryText.CLEAR_CONFIRM)) }
            },
            dismissButton = { TextButton(onClick = { savedClearing = false }) { Text(dotCase(CloudLibraryText.CANCEL)) } },
        )
    }
    if (forget) {
        // What stopping leaves undone of "Delete from cloud": read only (the saved requests, the notes, the backup's list), each time the question opens.
        val stopLeaves by produceState<String?>(null, isCloud) {
            value = if (!isCloud) null else withContext(Dispatchers.IO) { CloudDeleteFacts.left(context).let { StopLeavesText.warning(it, known = it != null) } }
        }
        AlertDialog(
            onDismissRequest = { forget = false },
            title = { Text("Stop using ${config.destName.ifBlank { "this destination" }}?") },
            text = {
                Text(
                    if (isCloud) forgetLinks + CloudText.forgetDialog(config.destName.ifBlank { "this cloud" }) + (stopLeaves?.let { "\n\n$it" } ?: "")
                    else "${AppInfo.NAME} forgets where to back up. Nothing is deleted, on the drive or on this phone. Choosing the same drive again goes on from where this one stopped.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    forget = false
                    val old = config.treeUri
                    val oldTarget = targetId
                    val wasCloud = isCloud
                    val cloudTarget = config.cloudTarget
                    scope.launch {
                        // The run ends first, then the choice goes: a run must not be left writing to a forgotten place. A restore from the bucket
                        // stops before the backup: it holds the flag the backup's stop waits for, which would wait out its 30 s for nothing. A restore
                        // that did not stop ends it here: nothing else is stopped or forgotten, and the page says so.
                        val stopped = withContext(Dispatchers.IO) {
                            if (wasCloud && !RestoreScheduler.stopAndWait(context)) {
                                false
                            } else {
                                BackupScheduler.stopAndWait(context)
                                true
                            }
                        }
                        if (!stopped) {
                            launch { snackbar.showSnackbar(CloudText.RESTORE_DID_NOT_STOP) }
                            return@launch
                        }
                        if (wasCloud) {
                            // The key, the code and what belongs to that bucket's keys go from this phone, and so do the ledger's rows for it; the bucket is left as it is.
                            // A phone with no room to clear the ledger forgets nothing at all, and says so: never a bucket whose key is gone and whose rows are not.
                            // Nor does a restore that did not stop meanwhile, with its own words (no room is not why).
                            val end = withContext(Dispatchers.IO) { CloudStores.forgetNow(context, cloudTarget) }
                            val forgotten = end == CloudStores.ForgetEnd.DONE
                            if (!forgotten) {
                                val why = when (end) {
                                    CloudStores.ForgetEnd.RESTORE_RUNNING -> CloudText.RESTORE_DID_NOT_STOP
                                    CloudStores.ForgetEnd.DELETE_RUNNING -> CloudText.DELETE_DID_NOT_STOP
                                    CloudStores.ForgetEnd.UNAVAILABLE -> CloudText.FORGET_UNAVAILABLE
                                    CloudStores.ForgetEnd.KEY_STAYED -> CloudText.KEY_STAYED
                                    else -> CloudText.COULD_NOT_FORGET
                                }
                                launch { snackbar.showSnackbar(why) }
                                return@launch
                            }
                            cloudState?.update { CloudConfig() }
                            // No bucket any more: the automatic backup's own work goes too.
                            CloudAuto.ensure(context)
                        }
                        configState?.update { it.withoutDestination() }
                        withContext(Dispatchers.IO) { BackupScheduler.cancelRetries(context) }
                        // The selections that waited for the destination go with it (a bucket's went with its key, above): a list of file names is not kept for a place that is forgotten.
                        if (oldTarget != null) withContext(Dispatchers.IO) { SelectedBackups.forgetDestination(context, oldTarget) }
                        // A drive that is also in "Drives and folders" keeps its permission.
                        if (old != null && DriveGrants.canRelease(old, drives, null)) withContext(Dispatchers.IO) { SafGrants.release(context, old) }
                        BackupOutcomes.consumed(context)
                    }
                }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), modifier = Modifier.testTag("backup-stop-using-confirm-btn")) { Text(dotCase(BackupPageText.STOP_USING_CONFIRM)) }
            },
            dismissButton = { TextButton(onClick = { forget = false }, modifier = Modifier.testTag("backup-stop-using-cancel-btn")) { Text(dotCase(CloudText.CANCEL)) } },
        )
    }
}

/** The cloud group's own rows: its name, the switch that connects to it, and the recovery code. */
private const val CLOUD_ROWS = 3

/** The Cloud library's rows under the Destination when it is shown: the library, its Saved copies and Share links. */
private const val LIBRARY_ROWS = 3

/** The rows of the bucket's group: its own, and the Cloud library's under the Destination when it is shown. */
private fun cloudRowCount(libraryRow: Boolean) = if (libraryRow) CLOUD_ROWS + LIBRARY_ROWS else CLOUD_ROWS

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
 * The card at the top: one state in one sentence ([BackupTop]), a line under it, the bar while a run goes, and one main button.
 * Before a destination is chosen it is the invitation to choose one. The destination's name is not here: it is in its own row below.
 */
@Composable
private fun StatusCard(
    config: BackupConfig,
    cloud: CloudConfig,
    hasKey: Boolean,
    dest: Dest,
    overview: BackupOverview?,
    work: BackupWorkState,
    restoring: Boolean,
    onChoose: () -> Unit,
    onChooseCloud: () -> Unit,
    onTurnOn: () -> Unit,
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
                Headline(Icons.Outlined.Backup, BackupPageText.CHOOSE_TITLE, BackupPageText.CHOOSE_LINE)
                // At large text a label wraps: it stays centred in its pill, and the two pills keep a 16 dp gap.
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    Button(onClick = onChoose, modifier = Modifier.fillMaxWidth().testTag("backup-choose-drive-btn")) { Text(dotCase("Choose a folder or drive"), textAlign = TextAlign.Center) }
                    FilledTonalButton(onClick = onChooseCloud, modifier = Modifier.fillMaxWidth().testTag("backup-choose-cloud-btn")) { Text(dotCase(CloudText.OPEN_BUTTON), textAlign = TextAlign.Center) }
                }
            } else {
                val icon = when {
                    config.isCloud -> Icons.Outlined.Cloud
                    config.treeUri?.let(TreeIds::isPhoneStorage) == true -> Icons.Outlined.Folder
                    else -> Icons.Outlined.Usb
                }
                val held = overview?.heldByVault == true
                val kind = BackupTop.kind(config.isCloud, hasKey, cloud.allowed, dest.state, work, counted = overview != null, heldByVault = held, pending = overview?.pending ?: 0, notKnown = overview?.notKnown)
                // The retry line counts down in minutes from the clock, which nothing else here changes: it is drawn again at each change and when its time passes.
                val retryAt = work.retryAtMs
                val startsAt = work.startsAtMs
                val nowMs by produceState(System.currentTimeMillis(), retryAt, startsAt) {
                    while (true) {
                        value = System.currentTimeMillis()
                        delay(BackupPageText.cloudQueuedRedrawMs(retryAt, startsAt, value) ?: break)
                    }
                }
                // A long backup runs in turns that each count from 0: what is shown adds them up and never goes back.
                val progress = remember { RunProgress() }
                val shown = progress.show(work)
                if (work.active) {
                    // A cloud run that could not reach the cloud waits out a short delay of its own: it says so, and "Try now" tries at once.
                    val retryLine = if (config.isCloud && work.queued) BackupPageText.cloudRetry(retryAt, nowMs) else null
                    Headline(
                        icon,
                        // The mobile run alone waits for other things than the Wi-Fi backup does.
                        if (config.isCloud && work.queued) MobileText.queuedLine(work.queuedMobile, retryAt, startsAt, nowMs) ?: BackupPageText.cloudQueuedLine(retryAt, startsAt, nowMs, BackupScheduler.needsCharger(work.queuedAuto, cloud.chargingOnly)) else BackupTop.running(shown),
                        if (work.running) BackupTop.runningDetail(shown) else "",
                        // A count that changes with every file is not read out each time: the bar carries it.
                        live = !work.running,
                    )
                    // "Paused: phone is warm", "Slowed: low memory" (perf/ScanBudget): why a run that has begun or is queued is not moving.
                    // After the app's process died the lines are gone but the retry is still queued: what the phone says now is why.
                    LaunchedEffect(Unit) {
                        withContext(Dispatchers.IO) { Perf.pauseNow(BackupPass.job(auto = true))?.let { Perf.status.showIfAbsent(BackupPass.JOB, it) } }
                    }
                    rememberScanCondition(BackupPass.JOB)?.let(BackupPageText::pausedLine)?.let { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    // The bar is for a run that has counted something: work that only waits has none, and a turn that waits for the next keeps where it was.
                    val fraction = progress.fraction(shown)
                    if (work.running || fraction > 0f) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    if (retryLine != null && restoring) RestoringLine()
                    if (retryLine != null) Button(onClick = onBackUp, enabled = !restoring, modifier = Modifier.fillMaxWidth().testTag("backup-try-now-btn")) { Text(dotCase(BackupPageText.TRY_NOW), textAlign = TextAlign.Center) }
                    FilledTonalButton(onClick = onStop, modifier = Modifier.fillMaxWidth().testTag("backup-stop-btn")) { Text(dotCase(BackupPageText.STOP), textAlign = TextAlign.Center) }
                } else {
                    val tooBig = BackupPageText.tooBig(overview?.skipped ?: 0, cloud = config.isCloud)
                    Headline(
                        icon,
                        BackupTop.headline(kind, overview?.pending ?: 0, overview?.partial == true, removed = overview?.removed ?: 0),
                        listOf(BackupTop.removed(kind, overview?.removed ?: 0), BackupTop.detail(kind, overview?.pending ?: 0, BackupText.lastBackup(overview?.lastRun)), tooBig, BackupTop.next(kind, config.isCloud, if (config.isCloud) cloud.autoBackup else config.autoOnOpen)).filter { it.isNotEmpty() }.joinToString("\n"),
                    )
                    // The page still counts: a bar that moves says so, where a blank card would look finished.
                    if (kind == BackupTop.Kind.CHECKING) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (restoring) RestoringLine()
                    if (BackupTop.offersBackUp(kind)) {
                        if (BackupTop.primary(kind)) {
                            Button(onClick = onBackUp, enabled = BackupPageText.backUpNowEnabled(dest.state == DestState.CONNECTED, held, restoring), modifier = Modifier.fillMaxWidth().testTag("backup-now-btn")) { Text(dotCase(BackupPageText.BACK_UP_NOW), textAlign = TextAlign.Center) }
                        } else {
                            FilledTonalButton(onClick = onBackUp, enabled = BackupPageText.backUpNowEnabled(dest.state == DestState.CONNECTED, held, restoring), modifier = Modifier.fillMaxWidth().testTag("backup-now-btn")) { Text(dotCase(BackupPageText.BACK_UP_NOW), textAlign = TextAlign.Center) }
                        }
                    }
                    BackupTop.fix(kind)?.let { fix ->
                        val onFix = when (fix) {
                            BackupTop.Fix.TURN_ON -> onTurnOn
                            BackupTop.Fix.SET_UP -> onChooseCloud
                            BackupTop.Fix.CHOOSE -> onChoose
                        }
                        Button(onClick = onFix, modifier = Modifier.fillMaxWidth().testTag("backup-fix-btn")) { Text(dotCase(fix.label), textAlign = TextAlign.Center) }
                    }
                }
            }
        }
    }
}

/** The card's top: the icon of where copies go, the state as a heading that TalkBack reads when it changes, and the line under it. */
@Composable
private fun Headline(icon: ImageVector, title: String, detail: String, live: Boolean = true) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        IconWell(icon)
        Column(Modifier.weight(1f).padding(top = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics {
                    heading()
                    if (live) liveRegion = LiveRegionMode.Polite
                },
            )
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Why "Back up now" is off while a restore from the bucket goes (polite: it comes and goes with the restore). */
@Composable
private fun RestoringLine() {
    Text(
        BackupPageText.RESTORING,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * "Back up now" as Back up photos and Free up space use it. [invoke] starts a backup, or, while a restore from the bucket goes ([restoring]),
 * starts nothing and says why ([refuse]): the two never run together, and a backup started then would end at once having done nothing.
 */
class StartBackup internal constructor(private val restoringNow: () -> Boolean, private val start: () -> Unit, private val refuse: () -> Unit) {
    /** Read in composition, so a page that shows Back up now draws it again when a restore begins or ends. */
    val restoring: Boolean get() = restoringNow()

    operator fun invoke() {
        if (restoringNow()) refuse() else start()
    }
}

/**
 * "Back up now" asks once for permission to show the progress notification (Android 13 and later), then starts the
 * run whatever the answer is: the run does not need the notification, it only hides it. While a restore goes it starts nothing and says so.
 */
@Composable
internal fun rememberStartBackup(): StartBackup {
    val context = LocalContext.current
    // The restore's flow says nothing until its queue is read once (after a restart of the app's process too).
    LaunchedEffect(context) { RestoreScheduler.refreshSoon(context) }
    val restore = RestoreScheduler.state.collectAsStateWithLifecycle()
    val refuse = remember(context) { { Toast.makeText(context, BackupPageText.RESTORING, Toast.LENGTH_LONG).show() } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // The answer comes after the dialog: a restore that began meanwhile still wins.
        if (BackupPageText.restoring(restore.value)) refuse() else BackupScheduler.start(context)
    }
    return remember(context, ask, restore, refuse) {
        StartBackup(
            restoringNow = { BackupPageText.restoring(restore.value) },
            start = {
                val needs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (needs) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else BackupScheduler.start(context)
            },
            refuse = refuse,
        )
    }
}
