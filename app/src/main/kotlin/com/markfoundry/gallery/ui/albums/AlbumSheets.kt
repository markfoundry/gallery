package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumAdd
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.Holds
import com.markfoundry.gallery.domain.PickerRow
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.drives.rememberOpenedStore
import com.markfoundry.gallery.ui.drives.valueOr
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/**
 * The sheets and dialogs of [AlbumHub] (design 5.6, 5.7, 5.10, 5.18): the "Add to album" picker (most recently used
 * albums first, "New album" on top), the new album name, the folder picker for Move and Copy (pick a folder or make
 * one), the Move to Vault confirm, and the picker and confirm of "Merge into another album" (b46). Placed once, by the
 * shell.
 */
@Composable
fun AlbumHubSheets(hub: AlbumHub, vm: LibraryViewModel) {
    val ask = hub.ask ?: return
    val haptics = LocalHaptics.current
    val albums by hub.store.flow.collectAsStateWithLifecycle()
    val prefs by hub.prefs.flow.collectAsStateWithLifecycle()
    val folders by vm.albums.collectAsStateWithLifecycle()

    fun added(name: String, onDone: () -> Unit, make: () -> AlbumAdd) {
        hub.ask = null
        val change = make()
        haptics.perform(HapticFeedbackType.Confirm)
        hub.announceAdd(change, name)
        onDone()
    }

    fun transfer(items: List<MediaItem>, path: String, name: String, move: Boolean, onDone: () -> Unit) {
        hub.ask = null
        hub.transfer(items, path, name, move)
        onDone()
    }

    when (ask) {
        is AlbumAsk.Pick -> {
            val ids = remember(ask) { ask.items.map { it.id } }
            AddToAlbumSheet(
                rows = remember(albums, hub.mine, ids) { albums.pickerRows(hub.mine.orEmpty(), ids) },
                count = ask.items.size,
                onNew = { hub.ask = AlbumAsk.NewAlbum(ask.items, ask.onDone) },
                onPick = { row -> added(row.name, ask.onDone) { hub.add(row.key, ask.items) } },
                onDismiss = { hub.ask = null },
            )
        }
        is AlbumAsk.NewAlbum -> NameDialog(
            title = AlbumText.NEW_ALBUM,
            label = "Album name",
            initial = remember(ask) { AlbumText.suggestName(ask.items, albums) },
            problem = { VirtualAlbums.nameProblem(it, albums) },
            supporting = { "Photos from anywhere. Nothing is moved or copied." },
            confirm = "Create",
            onDismiss = { hub.ask = null },
            onConfirm = { name -> added(VirtualAlbums.cleanName(name), ask.onDone) { hub.create(name, ask.items) } },
        )
        is AlbumAsk.Folder -> FolderPickSheet(
            title = if (ask.move) "Move to folder" else "Copy to folder",
            count = ask.items.size,
            choices = remember(folders, prefs.hidden, ask) { FolderTargets.choices(folders, ask.items, ask.move, prefs.hidden) },
            nameOf = prefs::nameOf,
            note = if (ask.move && FolderTargets.leftOutForMove(folders, prefs.hidden)) "Download and Documents take copies only." else null,
            onNew = { hub.ask = AlbumAsk.NewFolder(ask.items, ask.move, ask.onDone) },
            onPick = { folder -> transfer(ask.items, folder.path, prefs.nameOf(folder), ask.move, ask.onDone) },
            onDismiss = { hub.ask = null },
        )
        is AlbumAsk.NewFolder -> NameDialog(
            title = "New folder",
            label = "Folder name",
            initial = "",
            problem = FolderNames::problem,
            supporting = { name -> "Saved in ${FolderNames.pathFor(name).trimEnd('/')}" },
            confirm = if (ask.move) "Move here" else "Copy here",
            onDismiss = { hub.ask = null },
            onConfirm = { name -> transfer(ask.items, FolderNames.pathFor(name), FolderNames.clean(name), ask.move, ask.onDone) },
        )
        is AlbumAsk.Vault -> AlertDialog(
            onDismissRequest = { hub.ask = null },
            shape = GalleryShape.xl,
            title = { Text(AlbumText.vaultTitle(ask.items.size)) },
            text = { Text(AlbumText.vaultBody(ask.items, ask.from, ask.virtual)) },
            confirmButton = {
                Button(onClick = {
                    hub.ask = null
                    hub.confirmVault(ask.items)
                }) { Text(dotCase("Move to Vault")) }
            },
            dismissButton = { TextButton(onClick = { hub.ask = null }) { Text(dotCase("Cancel")) } },
        )
        is AlbumAsk.MergePick -> {
            // The user's albums most recently used first, as "Add to album" lists them; folders as the Library has them.
            val all = remember(folders, hub.mine, albums) {
                val shown = hub.mine.orEmpty().associateBy { it.key }
                folders + albums.recentFirst().mapNotNull { shown[it.key] }
            }
            val source = all.firstOrNull { it.key == ask.source }
            if (source == null) {
                LaunchedEffect(ask) { hub.ask = null }
                return
            }
            MergePickSheet(
                source = source,
                choices = remember(source, all) { MergeTargets.choices(source, all) },
                prefs = prefs,
                onPick = { target -> hub.ask = AlbumAsk.MergeConfirm(source, target) },
                onDismiss = { hub.ask = null },
            )
        }
        is AlbumAsk.MergeConfirm -> {
            val trashed by vm.trashed.collectAsStateWithLifecycle()
            val backup = rememberOpenedStore(BackupStores::config).valueOr(BackupConfig())
            // Counted as they are now (a photo taken while the confirm is up moves too); as picked once one has gone.
            val now = folders + hub.mine.orEmpty()
            val source = now.firstOrNull { it.key == ask.source.key } ?: ask.source
            val target = now.firstOrNull { it.key == ask.target.key } ?: ask.target
            val facts = MergeFacts.of(source, target, prefs, PrivateBlur.current, trashed, albums, backup)
            MergeConfirmDialog(
                title = AlbumText.mergeTitle(facts.joining, facts.from, facts.into),
                lines = AlbumText.mergeLines(facts),
                onDismiss = { hub.ask = null },
                onConfirm = {
                    hub.ask = null
                    hub.confirmMerge(ask.source, ask.target, folders)
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PickerSheet(onDismiss: () -> Unit, tall: Boolean, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = !tall),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
            content = content,
        )
    }
}

@Composable
internal fun SheetTitle(title: String, count: Int) {
    Column(Modifier.padding(start = Spacing.xs, end = Spacing.xs, bottom = Spacing.sm)) {
        if (LocalUiStyle.current.isDot) {
            DotHeading(title)
        } else {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        }
        Text(SizeFormat.items(count), style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Rows a sheet shows before it opens tall. */
internal const val SHORT_LIST = 5

@Composable
private fun AddToAlbumSheet(rows: List<PickerRow>, count: Int, onNew: () -> Unit, onPick: (PickerRow) -> Unit, onDismiss: () -> Unit) {
    val px = thumbPx(OrganizeSizes.listThumb)
    PickerSheet(onDismiss, tall = rows.size > SHORT_LIST) {
        item(key = "title") { SheetTitle("Add to album", count) }
        item(key = "new") {
            SegmentedListItem(
                headline = "New album",
                shape = segmentShape(0, rows.size + 1),
                supporting = if (rows.isEmpty()) "Photos from anywhere. Nothing is moved or copied." else null,
                icon = Icons.Outlined.Add,
                onClick = onNew,
            )
        }
        itemsIndexed(rows, key = { _, r -> r.key }) { i, row ->
            val all = row.holds == Holds.ALL
            ThumbRow(
                headline = row.name,
                supporting = when (row.holds) {
                    Holds.ALL -> "Already in this album"
                    Holds.SOME -> "${SizeFormat.items(row.count)}, some already here"
                    Holds.NONE -> SizeFormat.items(row.count)
                },
                shape = segmentShape(i + 1, rows.size + 1),
                onClick = { onPick(row) },
                enabled = !all,
                leading = { AlbumThumb(row.cover, px, ListThumbShape) },
                trailing = if (all) {
                    {
                        // Dot never fills an icon for "on" (DESIGN-DOT 3.4).
                        val icon = if (LocalUiStyle.current.isDot) Icons.Outlined.CheckCircle else Icons.Filled.CheckCircle
                        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.appear(CHECK_FROM_SCALE, small = true))
                    }
                } else {
                    null
                },
                modifier = itemMotion(),
            )
        }
    }
}

@Composable
private fun FolderPickSheet(
    title: String,
    count: Int,
    choices: List<Album>,
    nameOf: (Album) -> String,
    note: String?,
    onNew: () -> Unit,
    onPick: (Album) -> Unit,
    onDismiss: () -> Unit,
) {
    val px = thumbPx(OrganizeSizes.listThumb)
    PickerSheet(onDismiss, tall = choices.size > SHORT_LIST) {
        item(key = "title") { SheetTitle(title, count) }
        item(key = "new") {
            SegmentedListItem(
                headline = "New folder",
                shape = segmentShape(0, choices.size + 1),
                supporting = "In ${FolderNames.BASE.trimEnd('/')}",
                icon = Icons.Outlined.CreateNewFolder,
                onClick = onNew,
            )
        }
        itemsIndexed(choices, key = { _, a -> a.key }) { i, folder ->
            ThumbRow(
                headline = nameOf(folder),
                supporting = "${folder.path.trimEnd('/')}, ${SizeFormat.count(folder.count)}",
                shape = segmentShape(i + 1, choices.size + 1),
                onClick = { onPick(folder) },
                leading = { AlbumThumb(folder.cover, px, ListThumbShape) },
                modifier = itemMotion(),
            )
        }
        if (note != null) {
            item(key = "note") {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Spacing.xs, end = Spacing.xs, top = Spacing.sm),
                )
            }
        }
    }
}

/** A list thumbnail of an album's cover; an album of the user's own with nothing in it shows the album icon. */
@Composable
internal fun AlbumThumb(cover: MediaItem?, px: Int, shape: Shape) =
    CoverThumb(cover, px, shape, Modifier.size(OrganizeSizes.listThumb), empty = Icons.Outlined.PhotoAlbum)

/** Renaming an album of the user's own, from its options sheet or its own screen. */
@Composable
internal fun RenameOwnAlbumDialog(initial: String, problem: (String) -> String?, onDismiss: () -> Unit, onConfirm: (String) -> Unit) =
    NameDialog(title = "Rename album", label = "Album name", initial = initial, problem = problem, confirm = "Rename", onDismiss = onDismiss, onConfirm = onConfirm)

/** The confirm before deleting an album of the user's own: the album goes, its [count] items stay. */
@Composable
internal fun DeleteOwnAlbumDialog(name: String, count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Delete “$name”?") },
    text = { Text(AlbumText.deleteBody(count)) },
    confirmButton = { TextButton(onClick = onConfirm) { Text(dotCase("Delete album")) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase("Cancel")) } },
)

/**
 * A name in a dialog (new album, rename, new folder): the field starts selected, [problem] keeps the confirm off and
 * says why once the user has typed, [supporting] explains the rest.
 */
@Composable
internal fun NameDialog(
    title: String,
    label: String,
    initial: String,
    problem: (String) -> String?,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    supporting: ((String) -> String?)? = null,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    var typed by remember { mutableStateOf(false) }
    val error = problem(value.text)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = GalleryShape.xl,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = {
                    if (it.text != value.text) typed = true
                    value = it
                },
                singleLine = true,
                label = { Text(label) },
                isError = typed && error != null,
                supportingText = {
                    val line = (if (typed) error else null) ?: supporting?.invoke(value.text)
                    if (line != null) Text(line, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (error == null) onConfirm(value.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(value.text) }, enabled = error == null) { Text(dotCase(confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase("Cancel")) } },
    )
}
