package com.markfoundry.gallery.ui.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ui.components.dot.Checkbox
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.theme.Spacing

/**
 * "Folders to back up": every folder on the phone with a tick, the Camera folder first. The choice is saved as it is
 * made. The Vault is not in the list (its files are not in the library) and the Trash is skipped whatever is ticked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FoldersSheet(albums: List<Album>, chosen: Set<String>, onToggle: (String) -> Unit, onDismiss: () -> Unit) {
    val ticked = remember(chosen) { chosen.mapTo(HashSet(), BackupSelection::normal) }
    val ordered = remember(albums) {
        albums.sortedWith(compareBy({ BackupSelection.normal(it.key) !in BackupSelection.DEFAULT_ALBUMS.map(BackupSelection::normal) }, { it.name.lowercase() }))
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            "Folders to back up",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
        )
        Text(
            "New photos and videos in the ticked folders are copied. The Vault and Trash are never backed up.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.screenMargin),
        )
        LazyColumn(Modifier.navigationBarsPadding().padding(top = Spacing.s)) {
            items(ordered, key = { it.key }) { album ->
                val on = BackupSelection.normal(album.key) in ticked
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = Spacing.touchTarget)
                        .toggleable(value = on, role = Role.Checkbox, onValueChange = { onToggle(album.key) })
                        // The name and the count are one phrase with its unit ("Camera, 10 items"), not two bare nodes.
                        .semantics { contentDescription = BackupPageText.folderSpoken(album.name, album.count) }
                        .padding(horizontal = Spacing.screenMargin),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Checkbox(checked = on, onCheckedChange = null)
                    Text(album.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).clearAndSetSemantics {}, maxLines = 1)
                    Text(SizeFormat.count(album.count), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics {})
                }
            }
        }
    }
}
