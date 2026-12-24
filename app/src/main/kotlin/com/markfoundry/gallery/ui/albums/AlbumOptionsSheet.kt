package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Trash
import com.markfoundry.gallery.settings.Look
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/**
 * What the options sheet can do to an album of the user's own: rename it (in its own store, [nameProblem] says why a
 * name will not do), go back to the newest photo as cover ([autoCover], null while none was chosen), delete it (never
 * its photos). [createdMs] goes in its details.
 */
internal class OwnAlbumOptions(
    val createdMs: Long,
    val nameProblem: (String) -> String?,
    val rename: (String) -> Unit,
    val autoCover: (() -> Unit)?,
    val delete: () -> Unit,
)

/**
 * Album options (design 5.18): a sheet with the cover, name, count and size, then Pin to top, Show in Collections
 * row, Hide album, Rename (a name inside the app only; the folder keeps its own), App look for this album (Advanced
 * settings only), Move to Vault ([onMoveToVault], after a confirm with the counts; the Vault opens to finish it),
 * Folder details, and Move album to Trash (every item goes to Trash, with Undo; nothing is deleted for good from here).
 * [onHidden] gets the prefs from before the hide so the caller can offer Undo; [onTrashAll] null leaves that action out.
 * With [own] (an album the user made) Rename changes its own name, "Album details" replaces "Folder details", and
 * "Delete album" (the photos stay) replaces "Move album to Trash", which would trash photos that live in other folders.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumOptionsSheet(
    album: Album,
    prefs: AlbumPrefs,
    advanced: Boolean,
    onDismiss: () -> Unit,
    onChange: ((AlbumPrefs) -> AlbumPrefs) -> Unit,
    onHidden: (before: AlbumPrefs) -> Unit,
    onTrashAll: (() -> Unit)?,
    onMoveToVault: (() -> Unit)? = null,
    own: OwnAlbumOptions? = null,
) {
    val state = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<OptionsDialog?>(null) }
    val name = prefs.nameOf(album)
    val pinned = prefs.isPinned(album.key)
    val inRow = prefs.isInRow(album.key)

    fun close(then: () -> Unit = {}) {
        scope.launch { state.hide() }.invokeOnCompletion {
            onDismiss()
            then()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Spacing.l)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.l, vertical = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                if (album.cover != null || !album.virtual) {
                    CoverThumb(album.cover, thumbPx(OrganizeSizes.sheetCover), ListThumbShape, Modifier.size(OrganizeSizes.sheetCover))
                } else {
                    AlbumThumb(null, thumbPx(OrganizeSizes.sheetCover), ListThumbShape)
                }
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    Text(
                        "${SizeFormat.items(album.count)}, ${SizeFormat.bytes(album.totalBytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SheetAction(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (pinned) "Unpin" else "Pin to top") {
                onChange { if (pinned) it.unpin(album.key) else it.pin(album.key) }
                close()
            }
            SheetAction(Icons.Outlined.ViewCarousel, if (inRow) "Remove from Collections row" else "Show in Collections row") {
                onChange { if (inRow) it.removeFromRow(album.key) else it.showInRow(album.key) }
                close()
            }
            SheetAction(Icons.Outlined.VisibilityOff, "Hide album") {
                val before = prefs
                onChange { it.hide(album.key) }
                close { onHidden(before) }
            }
            SheetAction(Icons.Outlined.DriveFileRenameOutline, "Rename") { dialog = OptionsDialog.RENAME }
            if (advanced) SheetAction(Icons.Outlined.Palette, "App look for this album") { dialog = OptionsDialog.LOOK }
            own?.autoCover?.let { auto ->
                SheetAction(Icons.Outlined.Image, "Use the newest photo as cover") {
                    auto()
                    close()
                }
            }
            // albums3: the whole album into the Vault, after a confirm with the counts.
            if (onMoveToVault != null && album.count > 0) SheetAction(Icons.Outlined.Lock, "Move to Vault") { close(onMoveToVault) }
            SheetAction(Icons.Outlined.Info, if (own != null) "Album details" else "Folder details") { dialog = OptionsDialog.DETAILS }
            when {
                own != null -> SheetAction(Icons.Outlined.DeleteOutline, "Delete album", supporting = "The photos stay in Photos") { dialog = OptionsDialog.DELETE }
                onTrashAll != null -> SheetAction(Icons.Outlined.Delete, "Move album to Trash") { dialog = OptionsDialog.TRASH }
            }
        }
    }

    when (dialog) {
        OptionsDialog.DETAILS -> FolderDetailsDialog(album, name, createdMs = own?.createdMs) { dialog = null }
        OptionsDialog.RENAME -> if (own != null) {
            NameDialog(
                title = "Rename album",
                label = "Album name",
                initial = name,
                problem = own.nameProblem,
                confirm = "Rename",
                onDismiss = { dialog = null },
                onConfirm = { newName ->
                    own.rename(newName)
                    dialog = null
                    close()
                },
            )
        } else {
            RenameDialog(album, name, onDismiss = { dialog = null }) { newName ->
                onChange { it.rename(album, newName) }
                dialog = null
                close()
            }
        }
        OptionsDialog.DELETE -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Delete “$name”?") },
            text = { Text("The album goes. Its ${SizeFormat.items(album.count)} stay in Photos and in their folders.") },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    close { own?.delete?.invoke() }
                }) { Text("Delete album") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        OptionsDialog.LOOK -> LookDialog(prefs.viewOf(album.key).look, onDismiss = { dialog = null }) { look ->
            onChange { it.withView(album.key, it.viewOf(album.key).copy(look = look)) }
            dialog = null
            close()
        }
        OptionsDialog.TRASH -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Move ${SizeFormat.items(album.count)} to Trash?") },
            text = { Text("Everything in $name goes to Trash for ${Trash.RETENTION_DAYS} days. You can restore it from there.") },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    close { onTrashAll?.invoke() }
                }) { Text("Move to Trash") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        null -> Unit
    }
}

private enum class OptionsDialog { DETAILS, RENAME, LOOK, TRASH, DELETE }

@Composable
private fun SheetAction(icon: ImageVector, label: String, supporting: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val alpha = if (enabled) 1f else DISABLED
    ListItem(
        onClick = onClick,
        enabled = enabled,
        supportingContent = supporting?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)) } },
        leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent, disabledContainerColor = Color.Transparent),
        modifier = Modifier.padding(horizontal = Spacing.s),
    ) { Text(label, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)) }
}

private const val DISABLED = 0.38f

/**
 * Path, item count, size, newest and oldest item (design 5.18). An album of the user's own has no path: it says when
 * it was made ([createdMs]) instead.
 */
@Composable
internal fun FolderDetailsDialog(album: Album, name: String, createdMs: Long? = null, onDismiss: () -> Unit) {
    val span = remember(album) { Albums.dateSpan(album.items) }
    val format = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault()) }
    fun date(ms: Long) = format.format(Instant.ofEpochMilli(ms))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column {
                for ((label, value) in listOfNotNull(
                    if (album.virtual) null else "Folder" to album.path.trimEnd('/').ifEmpty { album.name },
                    createdMs?.takeIf { it > 0 }?.let { "Made" to date(it) },
                    "Items" to SizeFormat.count(album.count),
                    "Size" to SizeFormat.bytes(album.totalBytes),
                    span?.let { "Newest" to date(it.second) },
                    span?.let { "Oldest" to date(it.first) },
                )) {
                    Column(Modifier.padding(vertical = Spacing.xs)) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun RenameDialog(album: Album, current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename album") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("Name") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onRename(text) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Only Photos shows this name. The folder on your phone stays “${album.name}”.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.s),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onRename(text) }) { Text("Rename") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One choice from a short list, as radio rows in a dialog (sort, grouping, look). */
@Composable
internal fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.selectableGroup()) {
                for ((value, label) in options) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = value == selected, role = Role.RadioButton, onClick = { onPick(value) })
                            .padding(vertical = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = Spacing.m))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "Same as the app" or one of the named Looks, for this album only. */
@Composable
internal fun LookDialog(current: Look?, onDismiss: () -> Unit, onPick: (Look?) -> Unit) {
    val options: List<Pair<Look?, String>> = listOf<Pair<Look?, String>>(null to "Same as the app") + LookPresets.all.map { it.look to it.title }
    ChoiceDialog("App look for this album", options, current, onDismiss, onPick)
}
