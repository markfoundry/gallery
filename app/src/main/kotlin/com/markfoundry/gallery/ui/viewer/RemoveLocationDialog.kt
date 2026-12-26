package com.markfoundry.gallery.ui.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.markfoundry.gallery.actions.BackupPlan
import com.markfoundry.gallery.actions.DateSaveMode
import com.markfoundry.gallery.actions.LocationOutcome
import com.markfoundry.gallery.actions.OriginalWrites
import com.markfoundry.gallery.actions.ReplaceOutcome
import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.icon.IconSwitchHold
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.ui.dates.SaveChoiceRows
import com.markfoundry.gallery.ui.dates.SaveOption
import com.markfoundry.gallery.ui.editor.EditorCopy
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing

/** The copy of "Remove location" (owner request 12-25), free of Android so it can be tested. */
internal object RemoveLocationText {
    const val ACTION = "Remove"
    const val ACTION_LABEL = "Remove location"
    const val TITLE = "Remove location"
    const val FROM_FILE = "Remove from the file"
    const val FROM_FILE_LINE = "Where it was taken is blanked in the file itself, everything else kept. Undo works for an hour."
    const val FROM_FILE_CHAIN_LINE = "Where it was taken is blanked in the file itself, everything else kept. Undo works for an hour, and it also takes back your earlier edit of this photo."
    const val FROM_FILE_NO_UNDO_LINE = "Where it was taken is blanked in the file itself, everything else kept. Undo for this step is not available: the photo changed after your last edit. Your earlier original, with its location, stays kept until its hour ends."
    const val FROM_FILE_UNSURE_LINE = "Where it was taken is blanked in the file itself, everything else kept. Undo is offered afterwards when it is available."
    const val COPY = "Save a copy without it"
    const val COPY_LINE = "A new copy next to the original has no location. The original keeps it."
    const val SAVE_COPY = "Save copy"
    const val CANCEL = "Cancel"
    const val UNDO = "Undo"
    const val PUT_BACK = "Location put back"
    const val PUT_BACK_PAST_EDIT = "Original from before your edit is back, with its location"
    const val COPY_TRASHED = "Copy moved to Trash"

    fun result(o: LocationOutcome): String = when (o) {
        is LocationOutcome.Removed -> "Location removed from the file"
        is LocationOutcome.Copied -> "Saved a copy without the location"
        LocationOutcome.NoneFound -> "No location found in the file. Nothing changed"
        LocationOutcome.Unsupported -> "The location in this file cannot be removed here. Nothing changed"
        LocationOutcome.Declined -> EditorCopy.REPLACE_DECLINED
        is LocationOutcome.Failed -> when (o.problem) {
            null, ReplaceProblem.BAD_OUTPUT, ReplaceProblem.BACKUP, ReplaceProblem.RESTORED -> "Could not remove the location. Nothing changed"
            else -> EditorCopy.replaceFailed(o.problem)
        }
    }

    /** What Undo of "Remove from the file" did (the same words as the editor's Undo of a replace when it fails). */
    fun undone(o: ReplaceOutcome): String = when (o) {
        is ReplaceOutcome.Replaced -> if (o.pastEarlierReplace) PUT_BACK_PAST_EDIT else PUT_BACK
        is ReplaceOutcome.Failed -> if (o.problem == ReplaceProblem.GONE) EditorCopy.UNDO_GONE else EditorCopy.replaceFailed(o.problem)
        ReplaceOutcome.Declined, ReplaceOutcome.NeedsAccess -> EditorCopy.REPLACE_DECLINED
    }

    /**
     * [plan]: what the removal does about the photo's backup ([BackupPlan]): its own Undo, an Undo that also goes back past an earlier edit
     * ([ReplaceOutcome.Replaced.pastEarlierReplace]), none (the photo changed after the backup was made), or not known yet.
     */
    fun options(plan: BackupPlan = BackupPlan.NEW): List<SaveOption<DateSaveMode>> = listOf(
        SaveOption(
            DateSaveMode.WRITE_FILE, FROM_FILE,
            when (plan) {
                BackupPlan.NEW -> FROM_FILE_LINE
                BackupPlan.CHAINED -> FROM_FILE_CHAIN_LINE
                BackupPlan.NONE -> FROM_FILE_NO_UNDO_LINE
                BackupPlan.UNKNOWN -> FROM_FILE_UNSURE_LINE
            },
        ),
        SaveOption(DateSaveMode.COPY, COPY, COPY_LINE),
    )
}

/** The first choice for Settings, "When saving an edit": the file only when the user always replaces, else a copy. */
internal fun SaveEditMode.locationStart(): DateSaveMode = if (this == SaveEditMode.REPLACE) DateSaveMode.WRITE_FILE else DateSaveMode.COPY

/**
 * "Remove location" from the info sheet's location row (owner request 12-25): blank it in the file (in place, by the
 * replace protocol, Undo for an hour) or save a copy without it. "In Photos only" is not offered: Photos would have to
 * hide the place everywhere it reads it (map, trips, search, share) for one file.
 */
@Composable
internal fun RemoveLocationDialog(preferred: SaveEditMode, plan: BackupPlan, onDismiss: () -> Unit, onPick: (DateSaveMode) -> Unit) {
    var mode by rememberSaveable { mutableStateOf(preferred.locationStart()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = GalleryShape.xl,
        title = { Text(RemoveLocationText.TITLE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                SaveChoiceRows(RemoveLocationText.options(plan), mode, onSelect = { mode = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(mode) }) { Text(if (mode == DateSaveMode.COPY) RemoveLocationText.SAVE_COPY else RemoveLocationText.ACTION) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(RemoveLocationText.CANCEL) } },
    )
}

/**
 * Runs the removal and says how it went in the viewer's snackbar, with Undo: the old file back, or the copy to Trash. This runs in the
 * viewer's own scope, which dies with the activity, so each write holds the launcher icon switch while it runs (docs/ICON.md); the
 * snackbar, which can stay for many seconds, does not.
 */
internal suspend fun removeLocationAndSay(item: MediaItem, mode: DateSaveMode, writes: OriginalWrites, snackbars: SnackbarHostState) {
    val r = IconSwitchHold.during("remove location") { writes.removeLocation(item, mode) }
    val undo: (suspend () -> String)? = when (r) {
        is LocationOutcome.Removed -> if (r.undoable) ({ RemoveLocationText.undone(IconSwitchHold.during("undo remove location") { writes.undoReplace(item) }) }) else null
        is LocationOutcome.Copied -> ({
            IconSwitchHold.during("undo remove location") { writes.trashCopies(listOf(r.copy)) }
            RemoveLocationText.COPY_TRASHED
        })
        else -> null
    }
    snackbars.currentSnackbarData?.dismiss()
    val shown = snackbars.showSnackbar(
        RemoveLocationText.result(r),
        actionLabel = undo?.let { RemoveLocationText.UNDO },
        duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
    )
    if (shown == SnackbarResult.ActionPerformed && undo != null) snackbars.showSnackbar(undo())
}
