package com.markfoundry.gallery.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.EditCalendar
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import com.markfoundry.gallery.ui.components.dot.DotCounter
import com.markfoundry.gallery.ui.components.dot.DotGap
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.domain.mediaSummary
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.LocalAlbumHub
import com.markfoundry.gallery.ui.dates.DateEditDialog
import com.markfoundry.gallery.ui.dates.DateEditText
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.tabular
import com.markfoundry.gallery.ui.viewer.ViewerIntents
import java.text.NumberFormat

/**
 * Replaces the screen's top bar while photos are selected, with the actions in the bar. [items] is the list the
 * selection was made in. [onTrashed] gets what was just moved to the trash (for an Undo snackbar, see [rememberTrashUndo]).
 * Screens moving to the design's selection mode use [SelectionTopBar] and [SelectionChrome] instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBar(
    selection: SelectionState,
    items: List<MediaItem>,
    settings: AppSettings,
    actions: MediaActions,
    modifier: Modifier = Modifier,
    onTrashed: (List<MediaItem>) -> Unit = {},
) {
    TopAppBar(
        modifier = modifier,
        title = { SelectionCount(selection) },
        navigationIcon = { ClearSelectionButton(selection) },
        actions = { SelectionActions(selection, items, settings, actions, onTrashed) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

@Composable
fun ClearSelectionButton(selection: SelectionState) {
    ToolbarIconButton(ToolbarAction("Clear selection", Icons.Outlined.Close, selection::clear))
}

/**
 * "1,204 selected", every digit rolling up or down on its own as the count changes (design 5.6 and 7.8). Dot: the
 * count in dot type (dot.title) swapping column by column (7.D2), then a mono "SELECTED".
 */
@Composable
fun SelectionCount(selection: SelectionState, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.titleLarge
    val n = selection.count
    // Entering selection says so; every later change says the new count (design 5.6).
    val entered = remember { mutableStateOf(true) }
    LaunchedEffect(n) { if (n != 1) entered.value = false }
    val spoken = if (n == 1 && entered.value) "Selection mode, 1 selected" else "$n selected"
    Row(
        modifier.clearAndSetSemantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (LocalUiStyle.current.isDot) {
            val format = remember { NumberFormat.getIntegerInstance() }
            DotCounter(format.format(n), DotType.title, fallback = style)
            Text("SELECTED", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = DotGap))
        } else {
            RollingNumber(n, style)
            Text(" selected", style = style)
        }
    }
}

/** A number whose digits roll independently: the one that changed slides by half a line and fades (design 7.8). */
@Composable
fun RollingNumber(value: Int, style: TextStyle, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val format = remember { NumberFormat.getIntegerInstance() }
    val text = format.format(value)
    val previous = remember { intArrayOf(value) }
    val up = value >= previous[0]
    LaunchedEffect(value) { previous[0] = value }
    Row(modifier) {
        text.forEachIndexed { i, ch ->
            // Keyed from the right, so the ones digit stays the ones digit when the count gains a digit.
            key(text.length - i) {
                AnimatedContent(
                    targetState = ch,
                    transitionSpec = {
                        (slideInVertically(motion.spatialFast()) { if (up) it / 2 else -it / 2 } + fadeIn(motion.effects()))
                            .togetherWith(slideOutVertically(motion.spatialFast()) { if (up) -it / 2 else it / 2 } + fadeOut(motion.effectsFast()))
                            .using(SizeTransform(clip = false))
                    },
                    label = "digit",
                ) { c -> Text(c.toString(), style = style.tabular) }
            }
        }
    }
}

/**
 * Share, favourite (filled when every selected item already is one; tapping removes it then), trash, and an
 * overflow with select all / deselect all. Emits icon buttons into the caller's row.
 */
@Composable
fun SelectionActions(
    selection: SelectionState,
    items: List<MediaItem>,
    settings: AppSettings,
    actions: MediaActions,
    onTrashed: (List<MediaItem>) -> Unit = {},
) {
    val allFavorite by rememberAllFavorite(selection, items)
    val allSelected by rememberAllSelected(selection, items)
    var menu by remember { mutableStateOf(false) }

    ToolbarIconButton(ToolbarAction("Share", Icons.Outlined.Share, { actions.share(selection.selected(items), settings.stripLocationOnShare) }))
    IconButton(onClick = { actions.setFavorite(selection.selected(items), favorite = !allFavorite) }) {
        Crossfade(allFavorite, animationSpec = LocalMotion.current.effects(), label = "favorite", modifier = Modifier.popOnChange(allFavorite)) { fav ->
            Icon(
                if (fav) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = if (fav) "Remove from Favorites" else "Add to Favorites",
            )
        }
    }
    ToolbarIconButton(
        ToolbarAction("Move to Trash", Icons.Outlined.DeleteOutline, { onTrashed(trashSelected(selection, items, actions)) }),
    )
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { menu = true }))
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(dotCase(if (allSelected) "Select none" else "Select all")) },
                leadingIcon = { Icon(if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll, contentDescription = null) },
                onClick = {
                    menu = false
                    if (allSelected) selection.clear() else selection.selectAll(items)
                },
            )
        }
    }
}

/**
 * The contextual top bar of selection mode (design 5.6 and 6.1): close, "{n} selected" with rolling digits, and
 * "Select all" (or "Select none" once everything is). On `surfaceContainer`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionTopBar(
    selection: SelectionState,
    items: List<MediaItem>,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
) {
    val allSelected by rememberAllSelected(selection, items)
    TopAppBar(
        modifier = modifier,
        windowInsets = windowInsets,
        title = { SelectionCount(selection) },
        navigationIcon = { ClearSelectionButton(selection) },
        actions = {
            TextButton(onClick = { if (allSelected) selection.clear() else selection.selectAll(items) }) {
                Text(dotCase(if (allSelected) "Select none" else "Select all"))
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

/** Sharing more than this many items asks first (design 5.6). */
private const val SHARE_WARN_COUNT = 100

/**
 * Selection mode's bottom half (design 5.6): while anything is selected, the floating navigation bar becomes the
 * selection toolbar (through [BarToolbar], so the shell runs the morph). Share (filled), Add to album, favourite, Move
 * to Trash and More. More holds Move to Vault, Move to folder, Copy to folder, Edit date and time, "Set as..." and
 * "Open with..." for one item, [extraMore] (a screen's own), and Details. Call once per screen; the dialogs live in the screen's composition.
 * [snackbars] (when given) confirms trash with Undo and favourites, [onTrashed] instead takes the trashed items;
 * [onMessage] reports an action that failed. Add to album and the folder moves come from the shell's album hub.
 */
@Composable
fun SelectionChrome(
    selection: SelectionState,
    items: List<MediaItem>,
    settings: AppSettings,
    actions: MediaActions,
    snackbars: TrashUndo? = null,
    onMessage: (String) -> Unit = {},
    onTrashed: ((List<MediaItem>) -> Unit)? = null,
    extraMore: List<ToolbarAction> = emptyList(),
) {
    val context = LocalContext.current
    val haptics = LocalHaptics.current
    // albums3: Add to album, Move to folder and Copy to folder (null in previews: left out).
    val albums = LocalAlbumHub.current
    val key = remember { Any() }
    val active by remember(selection) { derivedStateOf { selection.active } }
    val allFavorite by rememberAllFavorite(selection, items)
    var menu by remember { mutableStateOf(false) }
    var confirmShare by remember { mutableStateOf<List<MediaItem>?>(null) }
    var details by remember { mutableStateOf<List<MediaItem>?>(null) }
    // dates4: the items whose date is being changed, by id (a rotation keeps the dialog, up to a size the bundle takes).
    var dateEdit by rememberSaveable(stateSaver = DateEditIdsSaver) { mutableStateOf<LongArray?>(null) }
    LaunchedEffect(active) { if (!active) menu = false }

    fun share(chosen: List<MediaItem>) = actions.share(chosen, settings.stripLocationOnShare)

    BarToolbar(key, visible = active) {
        Box {
            SelectionToolbar(
                primary = ToolbarAction("Share", Icons.Outlined.Share, {
                    val chosen = selection.selected(items)
                    if (chosen.size > SHARE_WARN_COUNT) confirmShare = chosen else share(chosen)
                }),
                actions = listOfNotNull(
                    albums?.let { hub ->
                        ToolbarAction("Add to album", Icons.Outlined.LibraryAdd, { hub.addToAlbum(selection.selected(items), onDone = selection::clear) })
                    },
                    ToolbarAction(
                        if (allFavorite) "Remove from Favorites" else "Add to Favorites",
                        if (allFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        {
                            val chosen = selection.selected(items)
                            val favorite = !allFavorite
                            actions.setFavorite(chosen, favorite)
                            haptics.perform(if (favorite) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                            snackbars?.onFavorite(chosen, favorite)
                        },
                    ),
                    ToolbarAction("Move to Trash", Icons.Outlined.DeleteOutline, {
                        trashSelected(selection, items, actions).let { if (onTrashed != null) onTrashed(it) else snackbars?.onTrashed(it) }
                    }),
                    ToolbarAction("More options", Icons.Outlined.MoreVert, { menu = true }),
                ),
            )
            // The menu opens from the More button at the toolbar's end.
            Box(Modifier.align(Alignment.TopEnd).padding(end = Spacing.s).size(Spacing.touchTarget)) {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    // vault3: Move to Vault hands the selection to the vault, which opens to finish it.
                    MenuAction("Move to Vault", Icons.Outlined.Lock) {
                        menu = false
                        actions.moveToVault(selection.selected(items))
                        selection.clear()
                    }
                    // albums3: a device folder to pick or make; moves skip Download and Documents.
                    if (albums != null) {
                        MenuAction("Move to folder...", Icons.Outlined.DriveFileMove) {
                            menu = false
                            albums.moveToFolder(selection.selected(items), onDone = selection::clear)
                        }
                        MenuAction("Copy to folder...", Icons.Outlined.ContentCopy) {
                            menu = false
                            albums.copyToFolder(selection.selected(items), onDone = selection::clear)
                        }
                    }
                    // dates4: kept by Photos only, never written to the files.
                    MenuAction(DateEditText.MENU, Icons.Outlined.EditCalendar) {
                        menu = false
                        dateEdit = selection.selected(items).let { chosen -> LongArray(chosen.size) { chosen[it].id } }
                    }
                    if (selection.count == 1) {
                        val one = selection.selected(items).firstOrNull()
                        MenuAction("Set as...", Icons.Outlined.Wallpaper) {
                            menu = false
                            if (one != null && !ViewerIntents.setAs(context, one)) onMessage(NO_APP)
                        }
                        MenuAction("Open with...", Icons.AutoMirrored.Outlined.OpenInNew) {
                            menu = false
                            if (one != null && !ViewerIntents.openWith(context, one)) onMessage(NO_APP)
                        }
                    }
                    for (extra in extraMore) {
                        MenuAction(extra.label, extra.icon) {
                            menu = false
                            extra.onClick()
                        }
                    }
                    MenuAction("Details", Icons.Outlined.Info) {
                        menu = false
                        details = selection.selected(items)
                    }
                }
            }
        }
    }

    confirmShare?.let { chosen ->
        AlertDialog(
            onDismissRequest = { confirmShare = null },
            title = { Text("Share ${chosen.size} items?") },
            text = { Text("Some apps cannot receive this many at once.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmShare = null
                    share(chosen)
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { confirmShare = null }) { Text("Cancel") } },
        )
    }
    dateEdit?.let { ids ->
        val chosen = remember(ids, items) { ids.toHashSet().let { wanted -> items.filter { it.id in wanted } } }
        DateEditDialog(
            chosen,
            onDismiss = { dateEdit = null },
            onDone = { result ->
                dateEdit = null
                selection.clear()
                val undo = result.undo
                if (albums != null) albums.notify(result.message, undo?.let { DateEditText.UNDO }) { undo?.invoke() } else onMessage(result.message)
            },
        )
    }
    details?.let { chosen ->
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text(if (chosen.size == 1) "1 item" else "${NumberFormat.getIntegerInstance().format(chosen.size)} items") },
            text = { Text(selectionDetails(chosen)) },
            confirmButton = { TextButton(onClick = { details = null }) { Text("Done") } },
        )
    }
}

private const val NO_APP = "Could not open it. No app on this phone takes this file."

/** The saved-state bundle has a hard size limit: a larger selection's date dialog is not kept across a rotation. */
private const val MAX_SAVED_DATE_IDS = 10_000

private val DateEditIdsSaver = Saver<LongArray?, LongArray>(save = { ids -> ids?.takeIf { it.size <= MAX_SAVED_DATE_IDS } }, restore = { it })

/** "3 photos, 2 videos. 34.2 MB in total." */
internal fun selectionDetails(items: List<MediaItem>): String {
    val videos = items.count { it.isVideo }
    return "${mediaSummary(items.size - videos, videos)}. ${MediaFormat.fileSize(items.sumOf { it.sizeBytes })} in total."
}

@Composable
private fun MenuAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, contentDescription = null) }, onClick = onClick)
}

/** Moves the selected items to the trash and ends the selection; returns what was moved (for the Undo snackbar). */
private fun trashSelected(selection: SelectionState, items: List<MediaItem>, actions: MediaActions): List<MediaItem> {
    val chosen = selection.selected(items)
    actions.trash(chosen)
    selection.clear()
    return chosen
}

@Composable
private fun rememberAllSelected(selection: SelectionState, items: List<MediaItem>): State<Boolean> =
    remember(items, selection) { derivedStateOf { selection.isAllSelected(items) } }

/**
 * True when every selected item is already a favourite (the heart is filled and tapping it removes them). Checks the
 * selection against the list's favourites, so a drag-select step costs the selection's size, not the list's.
 */
@Composable
private fun rememberAllFavorite(selection: SelectionState, items: List<MediaItem>): State<Boolean> {
    val favorites = remember(items) { items.filter { it.favorite }.mapTo(HashSet()) { it.id } }
    return remember(favorites, selection) {
        derivedStateOf {
            val s = selection.ids
            s.isNotEmpty() && favorites.containsAll(s)
        }
    }
}

/** Scales 1 to [HEART_PEAK] to 1 each time [key] changes after the first composition (design 7.8); none when reduced. */
@Composable
private fun Modifier.popOnChange(key: Boolean): Modifier {
    val motion = LocalMotion.current
    val scale = remember { Animatable(1f) }
    val last = remember { mutableStateOf(key) }
    LaunchedEffect(key) {
        if (last.value == key) return@LaunchedEffect
        last.value = key
        if (motion.reduced) return@LaunchedEffect
        scale.animateTo(HEART_PEAK, motion.spatialFast())
        scale.animateTo(1f, motion.spatialFast())
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
