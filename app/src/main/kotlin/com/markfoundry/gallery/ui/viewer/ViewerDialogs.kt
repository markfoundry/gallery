package com.markfoundry.gallery.ui.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot

/** Design 6.6: the question as title, the consequence as body, a filled error button that repeats the verb. */
@Composable
internal fun DeletePermanentlyDialog(isVideo: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit, freedUp: String? = null) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = GalleryShape.xl,
        title = { Text("Delete permanently?") },
        text = {
            Column {
                Text("${if (isVideo) "This video" else "This photo"} will be removed from this phone. This cannot be undone.")
                // Free up space moved it here: when and against which drive its copy was checked (design 4.4).
                freedUp?.let { Text(it, Modifier.padding(top = Spacing.s)) }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError)) {
                Text(dotCase("Delete permanently"))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase("Cancel")) } },
    )
}

/**
 * "Remove from library" (design 5.46) deletes the library entry for good, so it asks first, even though it is only
 * offered after the file itself was found missing (review P2). [onConfirm] checks again before deleting.
 */
@Composable
internal fun RemoveMissingDialog(isVideo: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = GalleryShape.xl,
        title = { Text(MissingFile.TITLE) },
        text = { Text(MissingFile.body(isVideo)) },
        confirmButton = {
            Button(onClick = onConfirm, colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError)) {
                Text(dotCase(MissingFile.REMOVE))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase("Cancel")) } },
    )
}

/** When the viewer may offer "Remove from library": only when opening the file says it does not exist, and the app sees the whole library. */
internal object MissingFile {
    const val TITLE = "Remove from library?"
    const val REMOVE = "Remove"
    const val CAME_BACK = "The file is back. Nothing was removed."

    fun body(isVideo: Boolean) =
        "${if (isVideo) "This video" else "This photo"}'s file is no longer on this phone. Its entry will be removed from your library. This cannot be undone."

    /**
     * True only when [open] fails with FileNotFoundException; any other error (no permission, busy) is not "missing". And
     * only with [access] to the whole library: with access to chosen photos, the system answers a photo the user stopped
     * sharing exactly like a deleted one, and Remove would then delete a file that is still there. [open] is not tried then.
     */
    fun isMissing(access: Access, open: () -> Unit): Boolean = access == Access.FULL && try {
        open()
        false
    } catch (e: java.io.FileNotFoundException) {
        true
    } catch (_: Exception) {
        false
    }
}

/** Picks a device folder for "Copy to folder..." or "Move to folder...". The item's own folder is left out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderPickerSheet(title: String, albums: List<Album>, currentKey: String, onPick: (Album) -> Unit, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
        sheetMaxWidth = SHEET_MAX_WIDTH,
    ) {
        val dot = LocalUiStyle.current.isDot
        Column(Modifier.navigationBarsPadding()) {
            val titlePadding = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s)
            if (dot) {
                DotHeading(title, titlePadding)
            } else {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = titlePadding.semantics { heading() })
            }
            val choices = albums.filter { it.key != currentKey }
            if (choices.isEmpty()) {
                Text(
                    "There is no other folder with photos yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(Spacing.l),
                )
            }
            // Dot: the folders are one outlined group, rows split by dotted dividers (the 3 dp gap carries them).
            LazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = if (dot) PaddingValues(horizontal = Spacing.screenMargin) else PaddingValues(0.dp),
                verticalArrangement = if (dot) Arrangement.spacedBy(Spacing.groupItemGap) else Arrangement.Top,
            ) {
                itemsIndexed(choices, key = { _, album -> album.key }) { i, album ->
                    if (dot) {
                        DotFolderRow(album, segmentShape(i, choices.size)) { onPick(album) }
                        return@itemsIndexed
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = Spacing.touchTarget + Spacing.s)
                            .clickable(role = Role.Button) { onPick(album) }
                            .padding(horizontal = Spacing.l, vertical = Spacing.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(Spacing.icon))
                        Spacer(Modifier.width(Spacing.m))
                        Column(Modifier.weight(1f)) {
                            Text(album.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(album.path.trimEnd('/'), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** One folder of the Dot picker: a row of the outlined group, its icon in a well, the path under the name in mono. */
@Composable
private fun DotFolderRow(album: Album, shape: Shape, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = shape.forDot(),
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth().dotSegmentOutline(shape).semantics { role = Role.Button },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            IconWell(Icons.Outlined.Folder)
            Column(Modifier.weight(1f)) {
                Text(album.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    album.path.trimEnd('/'),
                    style = MaterialTheme.typography.bodySmall.monoIfDot(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val SHEET_MAX_WIDTH = ViewerSizes.sheetMaxWidth
