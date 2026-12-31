package com.markfoundry.gallery.ui.vault

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.R
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalBarClearance
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.TileSource
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.vault.ImportCandidate
import com.markfoundry.gallery.vault.OriginalsTrasher
import com.markfoundry.gallery.vault.Vault
import com.markfoundry.gallery.vault.VaultConfig
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultController.Task
import com.markfoundry.gallery.vault.VaultInbox
import com.markfoundry.gallery.vault.VaultItem
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.VaultStore
import com.markfoundry.gallery.vault.android.LibraryLeftovers
import com.markfoundry.gallery.vault.android.MediaStoreImportSource
import com.markfoundry.gallery.vault.android.MediaStoreWriter
import com.markfoundry.gallery.vault.android.VaultImages.vaultImage
import com.markfoundry.gallery.vault.android.VaultKeepScreenOn
import com.markfoundry.gallery.vault.android.VaultSpace
import com.markfoundry.gallery.vault.android.rememberVaultTrasher
import kotlinx.coroutines.launch

/** Pages inside the open vault, on the vault's own back stack. */
internal sealed interface VaultPage {
    data object Grid : VaultPage

    data class Viewer(val uuid: String) : VaultPage

    data object Pick : VaultPage

    data class Export(val importFile: Boolean = false) : VaultPage

    data object Settings : VaultPage

    /** The progress and result page of a long task (import, export, reading an export file). */
    data object Task : VaultPage
}

/** A long task with its own page; moving items out shows a thin bar and a message instead. */
private fun Task.hasPage(): Boolean = when (this) {
    is Task.Importing, is Task.Exporting, is Task.Exported, is Task.ReadingFile, is Task.FileImported -> true
    is Task.Imported -> result.notEnoughSpace == null
    Task.Idle, is Task.MovingOut, is Task.MovedOut -> false
}

/**
 * The open vault: the grid (5.31) and the pages reached from it, the viewer, Add (the picker), Export (5.33), Vault
 * settings and the task page (5.32). Back walks the vault's own stack; back on the grid leaves (and locks) the vault.
 */
@Composable
internal fun VaultHome(
    controller: VaultController,
    open: VaultState.Open,
    library: List<MediaItem>,
    settings: AppSettings,
    session: VaultSession,
    onClose: () -> Unit,
    onOpenTrash: (() -> Unit)?,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val store = open.store
    val items by store.items.collectAsStateWithLifecycle()
    val task by controller.task.collectAsStateWithLifecycle()
    val config by controller.config.collectAsStateWithLifecycle()
    val pages = remember { PageStack<VaultPage>(VaultPage.Grid) }
    val exportForm = remember { ExportForm() }
    val source = remember { MediaStoreImportSource(context) }
    val space = remember { VaultSpace(context) }
    val writer = remember { MediaStoreWriter(context) }
    val mediaTrasher = rememberVaultTrasher()
    val libraryNow by rememberUpdatedState(library)
    // Originals confirmed in Trash also leave the app's own plain copies and indexes (cache, People, places).
    val trasher = remember(mediaTrasher) {
        OriginalsTrasher { picked -> mediaTrasher.trash(picked).also { LibraryLeftovers.purge(context, it, libraryNow) } }
    }

    /** True when [start] began a task; when another one still runs, says so instead (nothing is thrown). */
    fun started(start: VaultController.Start, busy: String = VaultCopy.BUSY): Boolean {
        if (start == VaultController.Start.BUSY) scope.launch { session.say(busy) }
        return start == VaultController.Start.STARTED
    }

    /** For actions that are not tasks but must not overlap one (delete, "Leave them"): false, with the message, while one runs. */
    fun idle(): Boolean {
        val busy = controller.isBusy
        if (busy) scope.launch { session.say(VaultCopy.BUSY) }
        return !busy
    }

    /** Deletes for good (the strong dialog was confirmed); false when a task runs. */
    fun delete(doomed: List<VaultItem>): Boolean = idle().also { ok ->
        if (ok) {
            scope.launch {
                // False: the Vault locked on the way (Home during a large delete). It stops there and says nothing.
                if (controller.delete(doomed)) session.say(VaultCopy.deleted(doomed.size))
            }
        }
    }

    fun startImport(picked: List<ImportCandidate>) {
        if (picked.isEmpty()) return
        when {
            controller.isBusy -> scope.launch { session.say(VaultCopy.BUSY_ADD) }
            controller.vault.pendingImport() != null -> scope.launch { session.say("Finish or leave the earlier import first") }
            else -> started(controller.import(picked, source, trasher, space), VaultCopy.BUSY_ADD)
        }
    }

    // A new recovery code was shown or saved and the Vault locked before the person was told (Home, a call, the app was killed):
    // told now, in a dialog that stays until OK, and forgotten only then.
    var codeNote by remember { mutableStateOf<Vault.CodeNote?>(null) }
    LaunchedEffect(Unit) { codeNote = controller.pendingCodeNote() }
    codeNote?.let { note ->
        val told = {
            codeNote = null
            scope.launch { controller.clearCodeNote(note) }
            Unit
        }
        AlertDialog(
            onDismissRequest = told,
            text = { Text(VaultCopy.codeNote(note)) },
            confirmButton = { TextButton(onClick = told) { Text("OK") } },
        )
    }
    // Items handed over by "Move to Vault" start as soon as the vault is open.
    LaunchedEffect(Unit) { startImport(VaultInbox.shared.take()) }
    // Fingerprint unlock asked for during setup, or turned off because fingerprints changed: offer it once.
    LaunchedEffect(Unit) {
        if (session.enrollBiometric || open.biometricInvalidated) {
            session.enrollBiometric = false
            turnOnBiometric(activity, controller.vault, "Not now") { on -> if (on) scope.launch { session.say("Fingerprint unlock is on") } }
        }
    }
    // Moving out and exporting copies report with a message, not a page. The message runs in [scope]: dismissing
    // changes [task], which would cancel this effect (and the snackbar with it) if it waited here.
    LaunchedEffect(task) {
        val t = task
        if (t is Task.MovedOut) {
            val message = if (t.keepInVault) VaultCopy.copiedOut(t.result) else VaultCopy.moveOutMessage(t.result)
            scope.launch { session.say(message) }
            controller.dismissResult()
        }
    }

    VaultKeepScreenOn(VaultLogic.keepsScreenOn(task))
    val taskPage = task.hasPage()
    BackHandler(enabled = pages.depth > 1 && !taskPage) { pages.pop() }
    val shown = if (taskPage) VaultPage.Task else pages.top
    AnimatedContent(shown, transitionSpec = { motion.pushPage() }, label = "vaultPage", contentKey = { it::class }) { page ->
        when (page) {
            VaultPage.Grid -> VaultGridPage(
                controller, store, items, config, settings, session,
                busyFraction = (task as? Task.MovingOut)?.let(VaultLogic::fraction),
                onOpenItem = { pages.push(VaultPage.Viewer(it.uuid)) },
                onAdd = { pages.push(VaultPage.Pick) },
                onPage = { page ->
                    if (page is VaultPage.Export) exportForm.reset(page.importFile)
                    pages.push(page)
                },
                onClose = onClose,
                onResume = { started(controller.resumeImport(source, trasher, space)) },
                onLeave = {
                    if (idle()) {
                        scope.launch {
                            val r = controller.abandonImport(source, trasher, space)
                            session.say(VaultCopy.importSummary(r).firstOrNull() ?: "Left them in your library")
                        }
                    }
                },
                onMoveOut = { started(controller.moveOut(it, writer)) },
                onCopyOut = { started(controller.copyOut(it, writer)) },
                onDelete = ::delete,
            )
            is VaultPage.Viewer -> VaultViewer(
                store, items, page.uuid, session,
                movingOut = task is Task.MovingOut,
                doubleTapPercent = settings.doubleTapZoomPercent,
                onClose = { pages.pop() },
                onMoveOut = { started(controller.moveOut(listOf(it), writer)) },
                onCopyOut = { started(controller.copyOut(listOf(it), writer)) },
                onDelete = { delete(listOf(it)) },
            )
            VaultPage.Pick -> VaultPicker(library, settings, onBack = { pages.pop() }) { picked ->
                pages.pop()
                startImport(picked.map(ImportCandidate::from))
            }
            is VaultPage.Export -> VaultExportPage(
                controller, items, config, session, exportForm,
                onBack = {
                    exportForm.reset(false)
                    pages.pop()
                },
            )
            VaultPage.Settings -> VaultSettingsPage(controller, config, session, onBack = { pages.pop() })
            VaultPage.Task -> VaultTaskPage(
                controller, task, session,
                onOpenTrash = onOpenTrash,
                onDone = {
                    controller.dismissResult()
                    exportForm.reset(false)
                    pages.reset()
                },
                // Back to the export page as it was: the same file (with the refusal shown) or the same settings.
                onTryAgain = {
                    val refused = (task as? Task.FileImported)?.result?.let(VaultCopy::fileImportMessage)
                    controller.dismissResult()
                    exportForm.secret = ""
                    if (refused != null) exportForm.secretError = refused
                    if (pages.top !is VaultPage.Export) pages.push(VaultPage.Export())
                },
            )
        }
    }

    // Checked before anything is copied (5.32): nothing started, so a plain notice is enough.
    val imported = task as? Task.Imported
    if (imported?.result?.notEnoughSpace != null) {
        AlertDialog(
            onDismissRequest = controller::dismissResult,
            text = { Text(VaultCopy.importSummary(imported.result).first()) },
            confirmButton = { TextButton(onClick = controller::dismissResult) { Text("OK") } },
        )
    }
}

/**
 * The grid page (design 5.31): "Vault" with count and size, Lock now and More; the reminder and resume banners; the
 * photos on the shared grid with decrypted thumbnails; Add at the bottom end. Selecting turns the bottom slot into
 * Move out, Export a copy and Delete (permanent, with the strong dialog).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultGridPage(
    controller: VaultController,
    store: VaultStore,
    items: List<VaultItem>,
    config: VaultConfig,
    settings: AppSettings,
    session: VaultSession,
    busyFraction: Float?,
    onOpenItem: (VaultItem) -> Unit,
    onAdd: () -> Unit,
    onPage: (VaultPage) -> Unit,
    onClose: () -> Unit,
    onResume: () -> Unit,
    onLeave: () -> Unit,
    /** Each returns false when it did not start (another task runs); the selection is kept then. */
    onMoveOut: (List<VaultItem>) -> Boolean,
    onCopyOut: (List<VaultItem>) -> Boolean,
    onDelete: (List<VaultItem>) -> Boolean,
) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)
    val clearance = LocalBarClearance.current
    val selection = rememberSelectionState()
    var selectMode by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<List<VaultItem>?>(null) }
    var tip by remember { mutableStateOf(session.justCreated) }
    val tiles = remember(items) { items.map(VaultLogic::asTile) }
    val byId = remember(items) { items.associateBy { VaultLogic.tileId(it.uuid) } }
    val lookup = rememberUpdatedState(byId)
    val tileSource = remember(store) {
        TileSource(
            image = { tile, px ->
                val item = lookup.value[tile.id]
                if (item != null) vaultImage(context, store, item, px) else data(null)
            },
            describe = { tile -> VaultCopy.tileLabel(tile.isVideo, tile.takenMs) },
        )
    }
    val gridSettings = remember(settings) { settings.copy(sortKey = SortKey.TAKEN) }
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val pending = remember(items, busyFraction) { controller.vault.pendingImport() }
    val reminder = config.exportReminderDue(items)
    val added = if (config.lastExportMs > 0) items.count { it.importedMs > config.lastExportMs } else items.size
    // Leaving select mode once the last item is deselected.
    LaunchedEffect(selecting) { if (!selecting) selectMode = false }
    SideEffect { session.snackbarLift = if (selecting) AboveToolbar else if (items.isNotEmpty()) AboveButton else Spacing.m }
    BackHandler(enabled = selectMode && !selecting) { selectMode = false }

    fun chosen(): List<VaultItem> = selection.selected(tiles).mapNotNull { byId[it.id] }

    if (!store.isOpen) return // locking: the lock page fades in over a blank page, never an empty grid

    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize()) {
        BarOrSelection(selection, tiles) {
            PushedTopBar(
                title = "Vault",
                onBack = onClose,
                scroll = scroll,
                subtitle = VaultCopy.countAndSize(items.size, items.sumOf { it.sizeBytes }),
                actions = {
                    ToolbarIconButton(ToolbarAction("Lock now", Icons.Outlined.Lock, controller::lock))
                    Box {
                        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { menu = true }))
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            MenuRow("Select", Icons.Outlined.CheckCircle, enabled = items.isNotEmpty()) {
                                menu = false
                                selectMode = true
                            }
                            MenuRow("Export...", Icons.Outlined.Inventory2) {
                                menu = false
                                onPage(VaultPage.Export())
                            }
                            MenuRow(VaultCopy.IMPORT_FILE + "...", Icons.Outlined.FileOpen) {
                                menu = false
                                onPage(VaultPage.Export(importFile = true))
                            }
                            MenuRow("Vault settings", Icons.Outlined.Settings) {
                                menu = false
                                onPage(VaultPage.Settings)
                            }
                        }
                    }
                },
            )
        }
        AnimatedVisibility(busyFraction != null, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
            LinearProgressIndicator(progress = { busyFraction ?: 0f }, modifier = Modifier.fillMaxWidth())
        }
        AnimatedVisibility(selectMode && !selecting, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
            Text(
                "Tap photos to select them",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
            )
        }

        val banners: @Composable () -> Unit = {
            Column(Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                if (pending != null) {
                    Banner(
                        VaultCopy.pendingImport(pending.toCopy + pending.toTrash),
                        icon = Icons.Outlined.Restore,
                        tone = BannerTone.NEUTRAL,
                        actions = listOf(BannerAction("Resume", onResume), BannerAction("Leave them", onLeave)),
                    )
                }
                if (reminder) {
                    Banner(
                        VaultCopy.exportReminder(appName, added, config.lastExportMs > 0),
                        icon = Icons.Outlined.WarningAmber,
                        tone = BannerTone.WARNING,
                        actions = listOf(BannerAction("Export now") { onPage(VaultPage.Export()) }),
                    )
                }
                if (tip) {
                    Banner(VaultCopy.TIP, icon = Icons.Outlined.Lightbulb, tone = BannerTone.INFO, actions = listOf(BannerAction("Got it") { tip = false; session.justCreated = false }))
                }
            }
        }
        val hasBanners = pending != null || reminder || tip

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (items.isEmpty()) {
                Column(Modifier.fillMaxSize()) {
                    if (hasBanners) banners()
                    val dot = LocalUiStyle.current.isDot
                    EmptyState(
                        Icons.Outlined.Lock,
                        VaultCopy.EMPTY_TITLE,
                        body = VaultCopy.EMPTY_BODY,
                        // Dot keeps the empty state's outlined capsule; Classic gets a filled button, the screen's one action.
                        actionLabel = if (dot) "Add photos" else null,
                        onAction = if (dot) onAdd else null,
                        modifier = Modifier.weight(1f).windowInsetsPadding(WindowInsets.navigationBars),
                    ) {
                        if (!dot) FilledTonalButton(onClick = onAdd, modifier = Modifier.padding(top = Spacing.m)) { Text("Add photos") }
                    }
                }
            } else {
                val bottom = if (selecting) clearance else clearance + VaultSizes.button + Spacing.m * 2
                MediaGrid(
                    items = tiles,
                    settings = gridSettings,
                    onOpen = { i ->
                        val tile = tiles[i]
                        if (selectMode) selection.toggle(tile.id) else byId[tile.id]?.let(onOpenItem)
                    },
                    selection = selection,
                    contentPadding = PaddingValues(bottom = bottom),
                    showFavoriteBadge = false,
                    topContent = if (hasBanners) banners else null,
                    tileSource = tileSource,
                    modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = !selecting,
                    enter = fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = 0.8f),
                    exit = fadeOut(motion.effectsFast()) + scaleOut(motion.spatial(), targetScale = 0.8f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(Spacing.m),
                ) {
                    if (LocalUiStyle.current.isDot) {
                        // Dot: a capsule with no shadow (DESIGN-DOT 3.3 and 5).
                        ExtendedFloatingActionButton(
                            onClick = onAdd,
                            icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                            text = { Text(dotCase("Add")) },
                            shape = CircleShape,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                        )
                    } else {
                        ExtendedFloatingActionButton(
                            onClick = onAdd,
                            icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                            text = { Text("Add") },
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }
    }

    // While items move out, the toolbar waits for that task (one at a time); the callers refuse a late tap too.
    val idle = busyFraction == null
    val toolbarKey = remember { Any() }
    BarToolbar(toolbarKey, visible = selecting) {
        SelectionToolbar(
            primary = ToolbarAction("Move out of Vault", Icons.Outlined.LockOpen, { if (onMoveOut(chosen())) selection.clear() }, enabled = idle),
            actions = listOf(
                ToolbarAction("Export a copy", Icons.Outlined.SaveAlt, { if (onCopyOut(chosen())) selection.clear() }, enabled = idle),
                ToolbarAction("Delete", Icons.Outlined.DeleteForever, { confirmDelete = chosen() }, enabled = idle, destructive = true),
            ),
        )
    }

    confirmDelete?.let { doomed ->
        DeleteForeverDialog(
            count = doomed.size,
            onDismiss = { confirmDelete = null },
            onConfirm = {
                confirmDelete = null
                if (onDelete(doomed)) selection.clear()
            },
        )
    }
}

@Composable
private fun MenuRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = Spacing.xs),
    )
}

/** Deleting in the vault is permanent and says so (5.31): there is no Trash for vault items. */
@Composable
internal fun DeleteForeverDialog(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null) },
        title = { Text(VaultCopy.deleteTitle(count)) },
        text = { Text(VaultCopy.DELETE_BODY) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text("Delete permanently") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
