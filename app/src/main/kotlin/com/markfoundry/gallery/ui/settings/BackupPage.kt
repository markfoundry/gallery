package com.markfoundry.gallery.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.settings.SettingsBackup
import com.markfoundry.gallery.ui.theme.Spacing

/** The explanation and the two file buttons (design 5.45). */
@Composable
fun BackupButtons(flash: Boolean, onSave: () -> Unit, onRestore: () -> Unit) {
    RowSurface(com.markfoundry.gallery.ui.theme.GalleryShape.l, highlight = flash) {
        Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(
                "Saves how the app is set up: look, theme, grid, viewer and delete options. It does not contain photos, " +
                    "the Vault, PINs or face data.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Spacing.s),
            )
            FilledTonalButton(onClick = onSave, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) {
                Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.padding(end = ButtonDefaults.IconSpacing))
                Text("Save settings file")
            }
            OutlinedButton(onClick = onRestore, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) {
                Icon(Icons.Outlined.FileDownload, contentDescription = null, modifier = Modifier.padding(end = ButtonDefaults.IconSpacing))
                Text("Restore from file")
            }
        }
    }
}

/** "Reset all settings", in the error colour (design 5.45). */
@Composable
fun ResetAllButton(flash: Boolean, onReset: () -> Unit) {
    RowSurface(com.markfoundry.gallery.ui.theme.GalleryShape.l, highlight = flash) {
        TextButton(
            onClick = onReset,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.s),
        ) { Text("Reset all settings") }
    }
}

/**
 * The restore preview (design 5.45): every setting the file would change, old to new, before anything is applied.
 * [newer]: the file came from a newer version; [notes]: values that were adjusted or skipped.
 */
@Composable
fun RestorePreviewDialog(
    changes: List<SettingsBackup.Change>,
    newer: Boolean,
    notes: List<String>,
    onCancel: () -> Unit,
    onRestore: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Restore will change ${SettingsBackup.plural(changes.size, "setting")}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                if (newer) Text(SettingsBackup.NEWER, style = MaterialTheme.typography.bodyMedium)
                for (ch in changes) {
                    Row(
                        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "${ch.title}, ${ch.from} to ${ch.to}" },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    ) {
                        Text(ch.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(ch.from, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(ch.to, style = MaterialTheme.typography.labelLarge)
                    }
                }
                if (notes.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    for (n in notes) Text(n, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { Button(onClick = onRestore) { Text("Restore") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** Reset all asks first; the confirm repeats the verb and is the filled error button (design 6.6). */
@Composable
fun ResetAllDialog(onCancel: () -> Unit, onReset: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Reset all settings?") },
        text = { Text("Every setting goes back to how the app came. Photos, the Vault and face data are not touched. You can undo this right after.") },
        confirmButton = {
            Button(
                onClick = onReset,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text("Reset all settings") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** A refused file or a failed write, in plain words. */
@Composable
fun ProblemDialog(title: String, message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
