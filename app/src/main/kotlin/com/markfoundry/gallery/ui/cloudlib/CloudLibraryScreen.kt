package com.markfoundry.gallery.ui.cloudlib

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.BackHandler
import coil3.ImageLoader
import coil3.request.CachePolicy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudLibrary
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.gallery.backup.cloud.removal.CloudDeletes
import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.BANNER_INLINE_MAX
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.LocalBarClearance
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.TileSource
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.FilterChip
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.theme.HeaderSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.vault.android.VaultSecureWindow

/** From this text scale up, the top bar keeps its title and Select moves into the menu. */
private const val LARGE_TEXT = 1.5f

/** What the library screen can open besides itself. The shell fills them in; a harness fills them with what it shows. */
class CloudLibraryNav(
    val openBackup: () -> Unit = {},
    /** The viewer over the list on screen (the chip chosen): the object ids in order, and the one tapped. */
    val openViewer: (ids: List<String>, index: Int) -> Unit = { _, _ -> },
    /** The Stop of "A backup is going" in the restore sheet (the backup's own stop). */
    val stopBackup: () -> Unit = {},
    /** The Vault's lock screen, for revealing a covered preview when the Vault has only a PIN; null when it cannot be opened from here. */
    val openVault: (() -> Unit)? = null,
)

/**
 * The Cloud library (design 1 A, route `cloud-library`): the bucket's list as the date-grouped grid the Vault uses, its thumbnails opened as tiles
 * scroll into view, a banner for the one thing that matters most (reading, offline, mobile data, a part of the list that cannot be read), and the
 * chips and selection that lead to Restore and Share link. It reads while it is on screen (start and stop of the lifecycle); the one thing it writes
 * is a share link's manifest, when one is made ([ShareSheet]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudLibraryScreen(
    library: CloudLibrary,
    restore: RestoreQueue,
    nav: CloudLibraryNav,
    onBack: () -> Unit,
    settings: AppSettings,
    host: String? = null,
    // The chip to open on (the Back up page's "Show them" opens Not restored), used once: [onStartFilterUsed] says it was.
    startFilter: LibraryFilter? = null,
    onStartFilterUsed: () -> Unit = {},
    // "Use mobile data this time" was tapped earlier in this visit (the library screen is made again after the viewer).
    meteredAllowed: Boolean = false,
    // The tiles and the chip this visit showed last, for the first frame after the viewer.
    lastTiles: LastTiles? = null,
    // The visit's loader of the tiles, kept across the viewer with their pictures; null: one of this screen's own.
    tileLoader: KeptLoader<Any, ImageLoader>? = null,
    // Share link (sealed-bucket/spec/WEB_SHARING.md section 7) over the selection; null where links cannot be made.
    sharing: ShareSheetParts? = null,
    // What was removed from Photos, and how to show it there again: the "Hidden from Photos" chip and its one action. Null: no such chip.
    hidden: HiddenFromPhotos? = null,
    // Delete from cloud (docs/CLOUD_BACKUP.md section 14) over the selection, its card and the list of deleted items; null where nothing can be deleted.
    deletes: CloudDeletes? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostNow = rememberUpdatedState(host)
    val controller = remember(library, restore) {
        CloudLibraryController(
            library, restore, scope, host = { hostNow.value }, allowedBefore = meteredAllowed, last = lastTiles ?: LastTiles(),
            hidden = hidden?.ids ?: MutableStateFlow(emptySet()),
        )
    }
    LaunchedEffect(controller, startFilter) {
        if (startFilter != null) {
            controller.choose(startFilter)
            onStartFilterUsed()
        }
    }
    LifecycleStartEffect(controller) {
        controller.start()
        onStopOrDispose { controller.stop() }
    }
    val page by controller.page.collectAsStateWithLifecycle()
    val tiles by controller.tiles.collectAsStateWithLifecycle()
    val filter by controller.filter.collectAsStateWithLifecycle()
    val chips by controller.chips.collectAsStateWithLifecycle()
    val allowMetered by controller.allowMetered.collectAsStateWithLifecycle()

    val selection = rememberSelectionState()
    var selectMode by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    // "Saved copies": the counts, the cap and Clear (docs/CLOUD_BACKUP.md 13.9).
    var savedSheet by remember { mutableStateOf(false) }
    // The ids a restore was asked for (the sheet of design 1 C reads them): from the bar, or from a tile's TalkBack action.
    var asking by remember { mutableStateOf<List<String>?>(null) }
    // The item whose Info a tile's TalkBack action opened, and whether it was private then.
    var info by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    // The ids a link is being made of (the share sheet reads them).
    var sharingIds by remember { mutableStateOf<List<String>?>(null) }
    // What Send was asked for (docs/CLOUD_SEND.md): the chosen tiles when it was tapped.
    var sending by remember { mutableStateOf<SendChoice?>(null) }
    // The items a delete is being confirmed for (the confirm sheet reads them), as their rows showed them when Delete was tapped.
    var deleting by remember { mutableStateOf<List<DeleteItem>?>(null) }
    // "Deleted from cloud": the grid of what waits out its hold, in place of the library's own.
    var heldOpen by rememberSaveable { mutableStateOf(false) }
    val restoreState by restore.state.collectAsStateWithLifecycle()
    val cardShown = restoreState.status != RestoreStatus.IDLE
    val locale = LocalConfiguration.current.locales[0]
    val cardWarns = remember(restoreState.status, restoreState.failedCount) { RestoreCardPage.of(restoreState, locale)?.tone == BannerTone.WARNING }
    val card: @Composable () -> Unit = {
        RestoreCard(restore, onShowFailed = { controller.choose(LibraryFilter.NOT_RESTORED) }, onOpenBackup = nav.openBackup)
    }
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    LaunchedEffect(selecting) { if (!selecting) selectMode = false }
    // A list read again (the screen came back after a while) keeps what was chosen that it still has: while it is read Restore is off, not the
    // choice. A tile chosen or let go meanwhile stays as the user left it.
    LaunchedEffect(page.rows) {
        if (!selection.active) return@LaunchedEffect
        val asked = selection.ids
        val kept = withContext(Dispatchers.Default) { CloudTiles.stillThere(asked, page.rows) }
        selection.set(selection.ids.filterTo(HashSet()) { it in kept || it !in asked })
    }
    BackHandler(enabled = selectMode && !selecting) { selectMode = false }

    val epoch by controller.epoch.collectAsStateWithLifecycle()
    val wake = rememberReturns()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val loader = rememberCloudImageLoader(library.thumbs, allowMetered, epoch, tileLoader) { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
    val scheme = MaterialTheme.colorScheme
    val paper = scheme.surfaceContainerHigh.toArgb()
    val ink = scheme.onSurfaceVariant.toArgb()
    val source = remember(tiles, loader, paper, ink, wake, page.selectEnabled, settings.blurInViewer) {
        tileSource(
            tiles, loader, paper, ink, wake, page.selectEnabled, settings.blurInViewer,
            onRestore = { asking = listOf(it) },
            onInfo = { id, wasPrivate -> info = id to wasPrivate },
        )
    }
    val gridSettings = remember(settings) { settings.copy(sortKey = SortKey.TAKEN) }
    val clearance = LocalBarClearance.current
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val largeText = LocalDensity.current.fontScale >= LARGE_TEXT
    val motion = LocalMotion.current

    val restoreKey = remember { Any() }
    BarToolbar(restoreKey, visible = selecting && !heldOpen) {
        val chosen = selection.ids
        val count = tiles.restorable(chosen).size
        if (filter == LibraryFilter.HIDDEN && hidden != null) {
            // Under this chip the one thing to do is to bring them back to Photos; Restore is under every other chip.
            SelectionToolbar(
                primary = ToolbarAction(CloudLibraryText.SHOW_IN_PHOTOS, Icons.Outlined.Visibility, {
                    hidden.show(tiles.idsOf(selection.ids))
                    selection.clear()
                }),
                actions = emptyList(),
            )
            return@BarToolbar
        }
        SelectionToolbar(
            primary = ToolbarAction(
                CloudLibraryText.restoreButton(count, tiles.restorableBytes(chosen)), Icons.Outlined.Download,
                { asking = tiles.restorable(selection.ids) },
                enabled = page.selectEnabled && count > 0,
            ),
            // Only items in the bucket have a link: the same ones Restore takes (a row the last check found missing is left out).
            actions = listOfNotNull(
                // The files themselves to another app: every chosen tile is asked of the list, which leaves out the private and the missing ones.
                ToolbarAction(CloudSendText.SEND, Icons.Outlined.Share, { sending = SendChoice.ofRows(tiles.rows, selection.ids.mapNotNull(tiles::idOf)) }, enabled = page.selectEnabled && count > 0),
                sharing?.let { ToolbarAction(ShareWords.TITLE, Icons.Outlined.Link, { sharingIds = tiles.restorable(selection.ids) }, enabled = page.selectEnabled && count > 0) },
                // Opens the confirm sheet only: nothing is deleted by this tap. Off until the list of this visit is complete and the phone was
                // looked at (the sheet says which of them stay on this phone).
                // While it is off its label says why (read by TalkBack and shown on a long press).
                deletes?.let {
                    val off = CloudLibraryPage.binOff(page, tiles.rows)
                    ToolbarAction(CloudLibraryPage.deleteLabel(off), Icons.Outlined.Delete, { deleting = CloudTiles.deleteItems(tiles.rows, tiles.idsOf(selection.ids)) }, enabled = CloudLibraryPage.binOn(page, tiles.rows, selection.ids.isNotEmpty()), destructive = true)
                },
            ),
        )
    }

    if (heldOpen && deletes != null) {
        DeletedScreen(deletes, loader, page.rows, gridSettings, nav.openVault, onClose = { heldOpen = false })
    } else Column(Modifier.fillMaxSize()) {
        BarOrSelection(selection, tiles.items) {
            PushedTopBar(
                title = CloudLibraryText.TITLE,
                onBack = onBack,
                scroll = scroll,
                actions = {
                    val canSelect = page.selectEnabled && tiles.items.isNotEmpty()
                    // At large text the title would be cut by a second word in the bar, so Select moves into the menu.
                    if (page.kind == PageKind.GRID && !largeText) {
                        // The same place leaves select mode again while nothing is chosen yet (a chosen tile brings the selection bar, with its own close).
                        if (selectMode) {
                            TextButton(onClick = { selectMode = false }) { Text(dotCase(CloudLibraryText.CANCEL)) }
                        } else {
                            TextButton(onClick = { selectMode = true }, enabled = canSelect) { Text(dotCase(CloudLibraryText.SELECT)) }
                        }
                    }
                    Box {
                        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { menu = true }))
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (page.kind == PageKind.GRID && largeText) {
                                DropdownMenuItem(
                                    text = { Text(if (selectMode) CloudLibraryText.CANCEL_SELECT else CloudLibraryText.SELECT) },
                                    enabled = selectMode || canSelect,
                                    onClick = {
                                        menu = false
                                        selectMode = !selectMode
                                    },
                                )
                            }
                            if (deletes != null) {
                                DropdownMenuItem(
                                    text = { Text(DeleteText.HELD_TITLE) },
                                    onClick = {
                                        menu = false
                                        heldOpen = true
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(SavedCopiesText.TITLE) },
                                onClick = {
                                    menu = false
                                    savedSheet = true
                                },
                            )
                        }
                    }
                },
            )
        }
        // What is on screen, in one line, before anything else is said about it.
        AnimatedVisibility(page.kind == PageKind.GRID && page.status != null, enter = fadeIn(motion.effects()) + expandVertically(motion.spatial(IntSize.VisibilityThreshold)), exit = fadeOut(motion.effectsFast()) + shrinkVertically(motion.spatial(IntSize.VisibilityThreshold))) {
            page.status?.let { status -> StateLine(status, page.progress) { a -> controller.act(a, nav.openBackup) } }
        }
        // The card stays at the top, over every page: a restore goes on while the list is scrolled, and a message does not hide it.
        if (cardShown) Box(Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s)) { card() }
        // What waits to be deleted, or what the last run did: said here until it is done or read.
        if (deletes != null) DeleteCard(deletes, onShow = { heldOpen = true }, modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s))
        if (page.showChips) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin, vertical = Spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                for (chip in chips) {
                    FilterChip(selected = chip == filter, onClick = { controller.choose(chip) }, label = { Text(dotCase(chip.label)) })
                }
            }
        }
        AnimatedVisibility(selectMode && !selecting, enter = fadeIn(motion.effects()) + expandVertically(motion.spatial(IntSize.VisibilityThreshold)), exit = fadeOut(motion.effectsFast()) + shrinkVertically(motion.spatial(IntSize.VisibilityThreshold))) {
            Text(
                CloudLibraryText.SELECT_HINT,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        // The loader, a message and the tiles fade into each other; reduced motion makes it a cut.
        Crossfade(page.kind, animationSpec = motion.effects(), label = "cloudLibraryPage", modifier = Modifier.weight(1f).fillMaxWidth()) { kind ->
            when (kind) {
                PageKind.WORKING -> EmptyState(
                    Icons.Outlined.CloudDownload,
                    // The old page is drawn while it fades out: it keeps words then too.
                    page.message?.title ?: CloudLibraryText.WORKING_TITLE,
                    tone = EmptyTone.WORKING,
                ) {
                    val progress = page.progress
                    if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.padding(top = Spacing.m).widthIn(max = HeaderSizes.emptyBodyMaxWidth).fillMaxWidth())
                }
                PageKind.MESSAGE -> {
                    val m = page.message
                    if (m != null) {
                        EmptyState(
                            icon = when {
                                m.title == CloudLibraryText.OFFLINE_TITLE -> Icons.Outlined.WifiOff
                                m.title == CloudLibraryText.METERED_TITLE -> Icons.Outlined.SignalCellularAlt
                                m.error -> Icons.Outlined.CloudOff
                                else -> Icons.Outlined.CloudDownload
                            },
                            title = m.title,
                            body = m.body,
                            actionLabel = m.action?.label,
                            onAction = m.action?.let { a -> { controller.act(a, nav.openBackup) } },
                            tone = if (m.error) EmptyTone.ERROR else EmptyTone.NEUTRAL,
                        )
                    }
                }
                // The tiles not made yet (a moment, off the main thread) draw nothing; "Nothing here" is for a chip with no tile.
                PageKind.GRID -> if (tiles.nothingHere) {
                    EmptyState(
                        Icons.Outlined.CloudDownload,
                        if (tiles.phoneNotKnown) CloudLibraryText.PHONE_NOT_KNOWN_TITLE else CloudLibraryText.FILTER_EMPTY_TITLE,
                        body = if (tiles.phoneNotKnown) CloudLibraryText.PHONE_NOT_KNOWN_BODY else CloudLibraryText.FILTER_EMPTY_BODY,
                        actionLabel = PageAction.SHOW_ALL.label, onAction = { controller.choose(LibraryFilter.ALL) },
                    )
                } else if (tiles.items.isNotEmpty()) {
                    val banner = page.banner
                    // The tiles this grid is drawn from: a tap's index is of this list, whatever the tiles have become when it lands.
                    val drawn = tiles
                    MediaGrid(
                        items = drawn.items,
                        settings = gridSettings,
                        onOpen = { i ->
                            val tile = drawn.tapped(i) ?: return@MediaGrid
                            if (selectMode) selection.toggle(tile.id) else nav.openViewer(drawn.ids, i)
                        },
                        selection = selection,
                        contentPadding = PaddingValues(),
                        showFavoriteBadge = false,
                        topContent = if (banner != null) {
                            {
                                Column(Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                                    Banner(
                                        banner.text,
                                        tone = CloudLibraryPage.bannerTone(banner.tone, cardWarns),
                                        actions = listOfNotNull(banner.action?.let { a -> BannerAction(a.label) { controller.act(a, nav.openBackup) } }),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        // Until the list of this visit is complete nothing starts a selection by itself, and Restore is off.
                        onLongPress = if (page.selectEnabled) null else { _ -> },
                        tileSource = source,
                        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
                    )
                }
            }
        }
        // The tiles end over the selection bar, not under it.
        Spacer(Modifier.height(clearance))
    }

    info?.let { (id, wasPrivate) ->
        // The name and folder of a private item: no screenshot and a blank Recents card while they show, as under the viewer's page; the sheet is
        // a window of its own, so it is made secure too (its own policy, not what the app's window had when it opened).
        val secure = TileActions.infoSecure(wasPrivate, tiles.rows, id)
        if (secure) VaultSecureWindow()
        ModalBottomSheet(
            onDismissRequest = { info = null },
            properties = ModalBottomSheetProperties(securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit),
        ) {
            CloudInfoSheet(
                library, id,
                onRestore = if (page.selectEnabled) {
                    { copy ->
                        info = null
                        asking = listOf(copy)
                    }
                } else {
                    null
                },
            )
        }
    }
    asking?.let { ids ->
        RestoreSheet(
            restore, ids,
            onDismiss = { asking = null },
            onStopBackup = nav.stopBackup,
            onStarted = {
                asking = null
                selection.clear()
                selectMode = false
            },
        )
    }
    if (deletes != null) {
        // A run applied a delete or a put back: the list is read again, so what was deleted leaves the tiles and what was put back returns.
        val deleteState by deletes.state.collectAsStateWithLifecycle()
        var resultSeen by remember { mutableStateOf(deleteState.result) }
        LaunchedEffect(deleteState.result) {
            if (deleteState.result != resultSeen) {
                resultSeen = deleteState.result
                if (deleteState.result != null) controller.tryAgain()
            }
        }
        deleting?.let { items ->
            DeleteSheet(
                deletes, items, librarySize = page.rows.size,
                onDismiss = { deleting = null },
                onAsked = {
                    deleting = null
                    selection.clear()
                    selectMode = false
                },
            )
        }
    }
    sharingIds?.let { ids ->
        if (sharing != null) {
            ShareSheet(
                sharing, ids,
                onDismiss = {
                    sharingIds = null
                    selection.clear()
                    selectMode = false
                },
                onOpenBackup = nav.openBackup,
            )
        }
    }
    sending?.let { choice ->
        CloudSendSheet(
            library, choice, settings.stripLocationOnShare,
            onDismiss = { sending = null },
            onSent = {
                selection.clear()
                selectMode = false
            },
        )
    }
    if (savedSheet) {
        SavedCopiesSheet(
            clearOff = CloudLibraryText.clearSavedOff(restoreState.status),
            // Clear asks first, in the library's own words.
            onClear = {
                savedSheet = false
                clearing = true
            },
            onDismiss = { savedSheet = false },
        )
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text(CloudLibraryText.CLEAR_TITLE) },
            text = { Text(CloudLibraryText.CLEAR_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    clearing = false
                    // A restore may have begun while the question was open: then nothing is cleared.
                    if (CloudLibraryText.clearSavedOff(restore.state.value.status) == null) {
                        scope.launch {
                            if (!library.clearSaved()) Toast.makeText(context, SavedCopiesText.NOT_CLEARED, Toast.LENGTH_LONG).show()
                            controller.tryAgain()
                        }
                    }
                }) { Text(dotCase(CloudLibraryText.CLEAR_CONFIRM)) }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text(dotCase(CloudLibraryText.CANCEL)) } },
        )
    }
}

/**
 * The state line: one sentence that says what is on screen, with at most one button. A short label sits beside the words, a long one under them
 * (the rule of [Banner]), so at a large font neither is squeezed. While [status] is live the bar under it shows how far the read is.
 */
@Composable
private fun StateLine(status: PageStatus, progress: Float?, onAction: (PageAction) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val action = status.action
    val inline = action != null && action.label.length <= BANNER_INLINE_MAX
    Column(Modifier.fillMaxWidth().padding(start = Spacing.screenMargin, end = if (inline) Spacing.xs else Spacing.screenMargin)) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (inline) Spacing.touchTarget else Spacing.xl), verticalAlignment = Alignment.CenterVertically) {
            Text(
                status.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (status.warn) scheme.error else scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(vertical = Spacing.xs).semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (action != null && inline) StateAction(action, onAction)
        }
        if (action != null && !inline) Box(Modifier.align(Alignment.End)) { StateAction(action, onAction) }
        if (status.live) {
            val bar = Modifier.fillMaxWidth().padding(bottom = Spacing.xs).clearAndSetSemantics {}
            if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = bar) else LinearProgressIndicator(modifier = bar)
        }
    }
}

@Composable
private fun StateAction(action: PageAction, onAction: (PageAction) -> Unit) {
    TextButton(onClick = { onAction(action) }, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(dotCase(action.label)) }
}

/**
 * The tiles' pictures and words: each tile is a [CloudThumb] for the cloud loader (no name or folder in it), and TalkBack says the date and what the
 * tile's marks say, with the actions of [TileActions] (Restore, and Info in a sheet here).
 */
private fun tileSource(
    tiles: CloudTiles,
    loader: coil3.ImageLoader,
    paper: Int,
    ink: Int,
    wake: Int,
    selectEnabled: Boolean,
    blurInViewer: Boolean,
    onRestore: (String) -> Unit,
    onInfo: (id: String, wasPrivate: Boolean) -> Unit,
): TileSource {
    val rows: LibraryRows = tiles.rows
    return TileSource(
        image = { item, px ->
            val row = tiles.rowOf(item.id)
            if (row < 0) {
                data(null)
            } else {
                val thumb = CloudThumb(
                    rows.id(row), px, rows.isPrivate(row), rows.isVideo(row), rows.hasThumb(row), paper, ink,
                    marks = CloudThumbs.marksOf(rows.onPhone(row), rows.lost(row)), older = rows.olderCount(row), wake = wake, phone = CloudThumbs.phoneOf(rows, row),
                )
                data(thumb).memoryCacheKey(thumb.cacheKey).diskCachePolicy(CachePolicy.DISABLED)
            }
        },
        describe = { item ->
            val row = tiles.rowOf(item.id)
            if (row < 0) {
                ""
            } else {
                CloudLibraryText.tileLabel(rows.isVideo(row), rows.takenMs(row), rows.onPhone(row), rows.isPrivate(row), rows.lost(row), rows.olderCount(row))
            }
        },
        loader = loader,
        actions = { item ->
            val row = tiles.rowOf(item.id)
            if (row < 0) {
                emptyList()
            } else {
                TileActions.of(rows.lost(row), rows.isPrivate(row), selectEnabled, blurInViewer).map { action ->
                    when (action) {
                        TileAction.RESTORE -> CustomAccessibilityAction(CloudLibraryText.ACTION_RESTORE) { onRestore(rows.id(row)); true }
                        TileAction.INFO -> CustomAccessibilityAction(CloudLibraryText.ACTION_INFO) { onInfo(rows.id(row), rows.isPrivate(row)); true }
                    }
                }
            }
        },
    )
}
