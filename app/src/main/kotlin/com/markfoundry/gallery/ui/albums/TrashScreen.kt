package com.markfoundry.gallery.ui.albums

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Trash
import com.markfoundry.gallery.freeup.DeleteNote
import com.markfoundry.gallery.freeup.FreeUp
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.DOT_PILL_ALPHA
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.MediaBadge
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotPickSpec
import com.markfoundry.gallery.ui.components.dot.dotTileLayer
import com.markfoundry.gallery.ui.components.dot.drawDotSelection
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.theme.BadgeSizes
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Trash tiles are bigger than the timeline's so the days-left pill fits (design 5.20). */
private const val TRASH_COLUMNS = 3

/** Long enough for the system's own confirmation when the app has no media management access. */
private const val CONFIRM_TIMEOUT_MS = 60_000L

/**
 * The trash (design 5.20): a banner with the retention, a 3-column grid newest deletion first with a days-left pill on
 * every tile (the last three days in the error container), and a floating toolbar with Restore all and Empty trash.
 * While selecting: Restore and Delete permanently. Permanent deletes happen only here, after a confirm: Empty trash
 * always asks; deleting a selection asks when `confirmPermanentDelete` is on and the app can delete by itself
 * (otherwise the system's own dialog is the confirmation, design 5.46).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
    onOpenRoute: (route: String) -> Unit = {},
) {
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val library by vm.items.collectAsStateWithLifecycle()
    val canManage by vm.canManageMedia.collectAsStateWithLifecycle()
    val shown = remember(trashed) { Trash.order(trashed) }
    val now = remember(trashed) { System.currentTimeMillis() }
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = LocalHaptics.current
    var confirm by remember { mutableStateOf<List<MediaItem>?>(null) }
    // Items Free up space moved here: the confirm says when their copies were checked (design 4.4).
    val context = LocalContext.current
    val freeUp = remember(context) { FreeUp.engine(context) }
    var confirmNote by remember { mutableStateOf<DeleteNote?>(null) }
    var noting by remember { mutableStateOf(false) }

    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val key = remember { Any() }

    /** Waits until [items] have left the trash (the system dialog may be cancelled: then nothing is said). */
    fun afterLeaving(items: List<MediaItem>, then: suspend () -> Unit) {
        val ids = items.mapTo(HashSet()) { it.id }
        scope.launch {
            // trashed is a StateFlow (not Compose state), so wait on the flow itself.
            withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { vm.trashed.first { list -> list.none { it.id in ids } } } ?: return@launch
            then()
        }
    }

    fun restore(items: List<MediaItem>) {
        if (items.isEmpty()) return
        actions.restore(items)
        selection.clear()
        afterLeaving(items) {
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar(Trash.restoredMessage(items.size), actionLabel = "View", duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) {
                val ids = items.mapTo(HashSet()) { it.id }
                val back = library.orEmpty().filter { it.id in ids }
                if (back.isNotEmpty()) onOpen(back, 0)
            }
        }
    }

    fun deleteNow(items: List<MediaItem>) {
        if (items.isEmpty()) return
        // What really goes is known once the engine has looked at the Trash (a Restore all that is still running keeps its photos).
        var deleting: Int? = null
        // The engine says "Deleted X of Y" itself when some were left out (restored meanwhile) or it stopped: no count of its own then.
        var told = false
        val job = actions.deletePermanently(items, onlyStillTrashed = true, onStopped = { told = true }) { going -> deleting = going.size }
        selection.clear()
        afterLeaving(items) {
            // The engine's end (and onStopped) comes when its job ends; during a long delete the list can refresh before that.
            job?.join()
            val count = deleting
            if (told || count == null || count == 0) return@afterLeaving // all of them were restored: no deletion to report
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(Trash.deletedMessage(count))
        }
    }

    /**
     * Asks before a permanent delete of [items] (Empty trash always asks: [always]), with Free up space's line. The confirm opens as
     * soon as MediaStore and the store answered; the drive's listing fills the line in later, so a sleeping drive never holds it.
     * A tap while a note is being made does nothing.
     */
    fun confirmDelete(items: List<MediaItem>, always: Boolean) {
        if (noting) return
        noting = true
        scope.launch {
            val ids = items.map { it.id }
            val note = try {
                DeleteNote.of(freeUp, ids)
            } finally {
                noting = false
            }
            if (!always && !DeleteNote.ask(note, settings.confirmPermanentDelete && canManage)) {
                deleteNow(items)
                return@launch
            }
            val looks = DeleteNote.looks(note)
            confirmNote = note.copy(looking = looks)
            confirm = items
            if (looks) {
                val looked = DeleteNote.of(freeUp, ids, look = true)
                if (confirm === items) confirmNote = DeleteNote.after(note, looked)
            }
        }
    }

    fun askToDelete(items: List<MediaItem>) = confirmDelete(items, always = true)

    // Items Free up space moved (or cannot tell about) always get the confirm, with when their copies were checked.
    fun deleteSelection(items: List<MediaItem>) = confirmDelete(items, always = false)

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            BarOrSelection(selection, shown) {
                PushedTopBar("Trash", onBack, scroll, actions = {
                    TrashMenu(
                        canSelect = shown.isNotEmpty(),
                        onSelect = { shown.firstOrNull()?.let { selection.add(it.id) } },
                        onSettings = { onOpenRoute(TRASH_SETTINGS_ROUTE) },
                    )
                })
            }
        },
    ) { padding ->
        if (shown.isEmpty()) {
            EmptyState(
                Icons.Outlined.DeleteOutline,
                "Trash is empty",
                Modifier.padding(padding).appear(),
                body = "Deleted photos and videos wait here for ${Trash.RETENTION_DAYS} days.",
            )
            return@Scaffold
        }
        val tokens = LocalLookTokens.current
        val tilePx = thumbPx(LocalConfiguration.current.screenWidthDp.dp / TRASH_COLUMNS)
        LazyVerticalGrid(
            columns = GridCells.Fixed(TRASH_COLUMNS),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = tokens.gridEdge,
                end = tokens.gridEdge,
                top = padding.calculateTopPadding(),
                bottom = barClearance() + Spacing.m,
            ),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
            horizontalArrangement = Arrangement.spacedBy(tokens.gap),
        ) {
            item(key = "banner", span = { GridItemSpan(maxLineSpan) }, contentType = "banner") {
                Banner(
                    "Items are removed for good ${Trash.RETENTION_DAYS} days after you delete them.",
                    icon = Icons.Outlined.Schedule,
                    tone = BannerTone.NEUTRAL,
                    modifier = Modifier.padding(start = Spacing.screenMargin - tokens.gridEdge, end = Spacing.screenMargin - tokens.gridEdge, bottom = Spacing.s),
                )
            }
            itemsIndexed(shown, key = { _, it -> it.id }, contentType = { _, _ -> "tile" }) { index, item ->
                val selected by remember(selection, item.id) { derivedStateOf { selection.contains(item.id) } }
                TrashTile(
                    item = item,
                    sizePx = tilePx,
                    daysLeft = Trash.daysLeft(item.expiresSec, now),
                    description = remember(item, now) { Trash.describe(item, now) },
                    selected = selected,
                    selecting = selecting,
                    onClick = { if (selecting) selection.toggle(item.id) else onOpen(shown, index) },
                    onLongClick = {
                        if (!selecting) haptics.perform(HapticFeedbackType.LongPress)
                        selection.toggle(item.id)
                    },
                    modifier = itemMotion(),
                )
            }
        }
    }

    BarToolbar(key, visible = shown.isNotEmpty()) {
        if (selecting) {
            SelectionToolbar(
                primary = ToolbarAction("Restore", Icons.Outlined.RestoreFromTrash, { restore(selection.selected(shown)) }),
                actions = listOf(ToolbarAction("Delete permanently", Icons.Outlined.DeleteForever, { deleteSelection(selection.selected(shown)) }, destructive = true)),
            )
        } else {
            TrashToolbar(onRestoreAll = { restore(shown) }, onEmpty = { askToDelete(shown) })
        }
    }

    confirm?.let { items ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            icon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(Trash.deleteTitle(items.size)) },
            text = {
                Column {
                    Text(Trash.deleteBody(items.size))
                    confirmNote?.line()?.let { Text(it, Modifier.padding(top = Spacing.s)) }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = null
                        deleteNow(items)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text(dotCase("Delete permanently")) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(dotCase("Cancel")) } },
        )
    }
}

/** "Trash settings" (design 5.20) opens the Delete and share page of Settings. */
internal const val TRASH_SETTINGS_ROUTE = "settings/delete"

@Composable
private fun TrashMenu(canSelect: Boolean, onSelect: () -> Unit, onSettings: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (canSelect) DropdownMenuItem(text = { Text("Select") }, onClick = { open = false; onSelect() })
            DropdownMenuItem(text = { Text("Trash settings") }, onClick = { open = false; onSettings() })
        }
    }
}

/**
 * The Trash toolbar (design 5.20): `surfaceContainerHigh`, a tonal "Restore all" and "Empty Trash" in the error
 * colour. Restore all is one tap with no confirm (nothing is lost by it), so it is not the page's loudest button: tonal for the
 * way back, red for the way out. The foundation's `ScreenToolbar` draws text buttons only, so this one is built here on the same Material
 * toolbar with the same shadow and pure-black border rule. Dot: the surface colour with the container outline and no
 * shadow, mono capital labels.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrashToolbar(onRestoreAll: () -> Unit, onEmpty: () -> Unit) {
    val amoled = LocalThemeFlags.current.amoled
    val dot = LocalUiStyle.current.isDot
    val container = if (dot) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainerHigh
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = container),
        shape = GalleryShape.full,
        expandedShadowElevation = if (amoled || dot) Corners.none else OrganizeSizes.toolbarShadow,
        modifier = if (amoled || dot) Modifier.border(OrganizeSizes.hairline, MaterialTheme.colorScheme.outlineVariant, GalleryShape.full) else Modifier,
    ) {
        FilledTonalButton(onClick = onRestoreAll, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(Icons.Outlined.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Text(dotCase("Restore all"), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
        TextButton(onClick = onEmpty, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(dotCase("Empty Trash")) }
    }
}

/** Above this font scale "12 days left" no longer fits a tile of three columns on one line, so the pill says "12 days". */
private const val PILL_LEFT_MAX_FONT_SCALE = 1.5f

/**
 * The pill's words: "12 days left", so the number is not read as the photo's age, and "Last day" on the day it goes. At a very large
 * font the short form ([Trash.label]) is kept: a pill is one line and must not be cut.
 */
internal fun pillLabel(daysLeft: Int?, fontScale: Float): String? {
    val short = Trash.label(daysLeft) ?: return null
    return when {
        daysLeft == null || fontScale > PILL_LEFT_MAX_FONT_SCALE -> short
        daysLeft <= 0 -> "Last day"
        else -> "$short left"
    }
}

/** A trash tile: the photo, the days-left pill bottom start, a play glyph for videos, and the selection look of 2.9. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashTile(
    item: MediaItem,
    sizePx: Int,
    daysLeft: Int?,
    description: String,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalUiStyle.current.isDot) {
        DotTrashTile(item, sizePx, daysLeft, description, selected, selecting, onClick, onLongClick, modifier)
        return
    }
    val tokens = LocalLookTokens.current
    val motion = LocalMotion.current
    val scale by animateFloatAsState(if (selected) SELECTED_SCALE else 1f, motion.spatialFast(), label = "tileScale")
    val corner by animateDpAsState(if (selected) Corners.m else tokens.tileCorner, motion.spatialFast(), label = "tileCorner")
    val shape = RoundedCornerShape(corner)
    val label = pillLabel(daysLeft, LocalDensity.current.fontScale)
    val urgent = Trash.urgent(daysLeft)
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .aspectRatio(1f)
            .pressScale(interaction)
            .combinedClickable(interaction, ripple(), onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .semantics {
                contentDescription = description
                if (selecting) this.selected = selected
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .then(if (selected) Modifier.border(OrganizeSizes.ringWidth, MaterialTheme.colorScheme.primary, RoundedCornerShape(corner + OrganizeSizes.ringWidth)).padding(OrganizeSizes.ringWidth) else Modifier)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            AsyncImage(
                model = MediaThumb.of(item, sizePx),
                contentDescription = null,
                contentScale = if (tokens.tileFit) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (label != null) {
                Pill(
                    label,
                    Modifier.align(Alignment.BottomStart).padding(OrganizeSizes.pillInset),
                    container = if (urgent) MaterialTheme.colorScheme.errorContainer else Color.Black.copy(alpha = 0.55f),
                    content = if (urgent) MaterialTheme.colorScheme.onErrorContainer else Color.White,
                )
            }
            if (item.isVideo && tokens.showVideoBadge) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(OrganizeSizes.pillInset)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                        .padding(Spacing.xs / 2)
                        .size(Spacing.badgeIcon + Spacing.xs),
                )
            }
        }
        if (selecting) CheckMark(selected, Modifier.align(Alignment.TopStart).padding(Spacing.s))
    }
}

/**
 * [TrashTile] under Dot (DESIGN-DOT 5, "Tile selection" and "Badges"): square, no scale, the photo steps inward inside
 * a 2 dp frame with a 20 dp check at the top start, and in selection mode an 18 dp dotted ring on the tiles that are
 * not selected; the pills are black 70% mono capsules (3 days or less: the signal fill). The selection is drawn by the
 * grid's own parts, from one progress value read while drawing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DotTrashTile(
    item: MediaItem,
    sizePx: Int,
    daysLeft: Int?,
    description: String,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalLookTokens.current
    val motion = LocalMotion.current
    val scheme = MaterialTheme.colorScheme
    val picked = animateFloatAsState(if (selected) 1f else 0f, dotPickSpec(motion.reduced), label = "dotPick")
    val checks = animateFloatAsState(if (selecting) 1f else 0f, motion.effectsFast(), label = "dotChecks")
    val tick = rememberVectorPainter(Icons.Outlined.Check)
    val ink = scheme.onSurface
    val paper = scheme.surface
    val label = pillLabel(daysLeft, LocalDensity.current.fontScale)
    val urgent = Trash.urgent(daysLeft)
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .aspectRatio(1f)
            .pressScale(interaction)
            .combinedClickable(interaction, ripple(), onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .semantics {
                contentDescription = description
                if (selecting) this.selected = selected
            }
            .drawWithContent {
                drawContent()
                drawDotSelection(picked.value, checks.value, ink, paper, tick)
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { dotTileLayer(picked.value, 1f, Corners.none) }
                .background(scheme.surfaceContainer),
        ) {
            AsyncImage(
                model = MediaThumb.of(item, sizePx),
                contentDescription = null,
                contentScale = if (tokens.tileFit) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (label != null) {
                MediaBadge(label, Modifier.align(Alignment.BottomStart).padding(OrganizeSizes.pillInset), warning = urgent)
            }
            if (item.isVideo && tokens.showVideoBadge) {
                // The glyph alone (the tile's no-duration badge): a duration beside the days-left pill would not fit 3 columns.
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(OrganizeSizes.pillInset)
                        .background(Color.Black.copy(alpha = DOT_PILL_ALPHA), CircleShape)
                        .padding(Spacing.xs / 2)
                        .size(BadgeSizes.dotPlayGlyph),
                )
            }
        }
    }
}

/** The 22 dp filled check of a selected tile, or the 20 dp white ring of an unselected one (design 2.9). */
@Composable
private fun CheckMark(selected: Boolean, modifier: Modifier = Modifier) {
    if (selected) {
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            // Pops in from half size each time the tile is chosen (design 7.5).
            modifier = modifier.appear(CHECK_FROM_SCALE, small = true).size(OrganizeSizes.checkSize).background(MaterialTheme.colorScheme.onPrimary, CircleShape),
        )
    } else {
        Box(
            modifier
                .size(OrganizeSizes.ringSize)
                .border(OrganizeSizes.hairline, Color.Black.copy(alpha = 0.25f), CircleShape)
                .border(OrganizeSizes.ringStroke, Color.White, CircleShape),
        )
    }
}

/** A selected tile shrinks to this (design 2.9). */
private const val SELECTED_SCALE = 0.84f
