package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing

/** The options sheet's "Merge into another album" row (the test tag of it). */
internal const val MERGE_ENTRY_TAG = "album-options-merge-btn"

/** The merge confirm's Merge and Cancel buttons, and a row of the merge picker. */
internal const val MERGE_CONFIRM_TAG = "album-merge-confirm-btn"
internal const val MERGE_CANCEL_TAG = "album-merge-cancel-btn"
internal const val MERGE_TARGET_TAG = "album-merge-target-row"

/**
 * The picker of "Merge into another album" (b46): [choices] (albums of [source]'s kind, see [MergeTargets]) with their
 * cover, name and count, as the "Move to folder" picker shows folders; hidden ones say so. One that goes while the sheet
 * is up leaves its row; with none left, a line says so.
 */
@Composable
internal fun MergePickSheet(source: Album, choices: List<Album>, prefs: AlbumPrefs, onPick: (Album) -> Unit, onDismiss: () -> Unit) {
    val px = thumbPx(OrganizeSizes.listThumb)
    PickerSheet(onDismiss, tall = choices.size > SHORT_LIST) {
        item(key = "title") { SheetTitle(AlbumText.MERGE, source.count) }
        if (choices.isEmpty()) {
            item(key = "none") {
                Text(
                    AlbumText.NO_MERGE_TARGET,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.xs),
                )
            }
        }
        itemsIndexed(choices, key = { _, a -> a.key }) { i, album ->
            ThumbRow(
                headline = prefs.nameOf(album),
                supporting = AlbumText.mergeRow(album, prefs.isHidden(album.key)),
                shape = segmentShape(i, choices.size),
                onClick = { onPick(album) },
                leading = { AlbumThumb(album.cover, px, ListThumbShape) },
                modifier = itemMotion().testTag(MERGE_TARGET_TAG),
            )
        }
    }
}

/** The merge confirm (b46): the counts in [title], then [lines] one paragraph each ([AlbumText.mergeLines]). */
@Composable
internal fun MergeConfirmDialog(title: String, lines: List<String>, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    shape = GalleryShape.xl,
    title = { Text(title) },
    text = {
        // Long names at a large text size still fit: the lines scroll.
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            for (line in lines) Text(line)
        }
    },
    confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag(MERGE_CONFIRM_TAG)) { Text(dotCase("Merge")) } },
    dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag(MERGE_CANCEL_TAG)) { Text(dotCase("Cancel")) } },
)
