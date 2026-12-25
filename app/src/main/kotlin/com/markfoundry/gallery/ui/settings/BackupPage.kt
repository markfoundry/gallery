package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.settings.SettingsBackup
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.DotDivider
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** What the settings file is doing: being written or read, or just finished (shown for [FileWork.DONE_MS]). */
enum class FileWork {
    SAVING, READING, SAVED, RESTORED;

    val busy: Boolean get() = this == SAVING || this == READING

    companion object {
        const val DONE_MS = 2_000L
    }
}

/**
 * The explanation and the two file buttons (design 5.45). While a file is written or read its button shows a spinner
 * and both are disabled; when it is done the button turns to a check and "Saved" or "Restored" for a moment.
 */
@Composable
fun BackupButtons(flash: Boolean, work: FileWork?, onSave: () -> Unit, onRestore: () -> Unit) {
    RowSurface(com.markfoundry.gallery.ui.theme.GalleryShape.l, highlight = flash) {
        Column(Modifier.padding(Spacing.cardPadding), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(
                "Saves how the app is set up: look, theme, grid, viewer and delete options. It does not contain photos, " +
                    "the Vault, PINs or face data.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Spacing.s),
            )
            val idle = work?.busy != true
            val save = when (work) {
                FileWork.SAVING -> FileWork.SAVING
                FileWork.SAVED -> FileWork.SAVED
                else -> null
            }
            val restore = when (work) {
                FileWork.READING -> FileWork.READING
                FileWork.RESTORED -> FileWork.RESTORED
                else -> null
            }
            FilledTonalButton(onClick = onSave, enabled = idle, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) {
                FileButtonContent(save, Icons.Outlined.FileUpload, "Save settings file")
            }
            OutlinedButton(onClick = onRestore, enabled = idle, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) {
                FileButtonContent(restore, Icons.Outlined.FileDownload, "Restore from file")
            }
        }
    }
}

/** The icon and label of a file button: idle, a spinner while working, a check when done; each fades into the next. */
@Composable
private fun FileButtonContent(work: FileWork?, icon: ImageVector, label: String) {
    val motion = LocalMotion.current
    AnimatedContent(
        work,
        transitionSpec = {
            val enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = 0.8f)
            (enter togetherWith fadeOut(motion.effects())).using(sizeTransform(motion))
        },
        label = "fileButton",
    ) { state ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            val gap = Modifier.padding(end = ButtonDefaults.IconSpacing)
            when (state) {
                FileWork.SAVING, FileWork.READING -> CircularProgressIndicator(
                    strokeWidth = SettingsDimens.ring,
                    modifier = gap.size(ButtonDefaults.IconSize),
                )
                FileWork.SAVED, FileWork.RESTORED -> Icon(Icons.Outlined.Check, contentDescription = null, modifier = gap)
                null -> Icon(icon, contentDescription = null, modifier = gap)
            }
            Text(
                dotCase(
                    when (state) {
                        FileWork.SAVING -> "Saving"
                        FileWork.READING -> "Reading file"
                        FileWork.SAVED -> "Saved"
                        FileWork.RESTORED -> "Restored"
                        null -> label
                    },
                ),
            )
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
        ) { Text(dotCase("Reset all settings")) }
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
                    if (LocalUiStyle.current.isDot) DotDivider() else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
