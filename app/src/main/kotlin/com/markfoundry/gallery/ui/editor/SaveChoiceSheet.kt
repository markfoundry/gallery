package com.markfoundry.gallery.ui.editor

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.actions.ActionStatus
import com.markfoundry.gallery.actions.OriginalWrites
import com.markfoundry.gallery.actions.ReplaceOutcome
import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.actions.ShellActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.ReplaceBlock
import com.markfoundry.gallery.icon.IconSwitchHold
import com.markfoundry.gallery.ui.dates.RememberChoiceRow
import com.markfoundry.gallery.ui.dates.SaveChoiceRows
import com.markfoundry.gallery.ui.dates.SaveOption
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The editor's two ways to save (owner request 12-25). */
internal enum class SaveChoice { COPY, REPLACE }

/**
 * "Save edit" (owner request 12-25): Save as copy (picked first: the safe default, the original stays) or Replace
 * original (the edit written over the photo, same row, name and folder, with Undo for an hour). Replace is disabled
 * with its one-line reason ([block]) for photos it would damage. "Always do this" shows when the choice can be kept
 * ([canRemember]: the shell passed `onSettings`); it sets Settings, Viewer, "When saving an edit". The sheet closes
 * before [onSave] runs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SaveChoiceSheet(block: ReplaceBlock?, canRemember: Boolean, onDismiss: () -> Unit, onSave: (SaveChoice, always: Boolean) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var choice by rememberSaveable { mutableStateOf(SaveChoice.COPY) }
    var always by rememberSaveable { mutableStateOf(false) }
    val options = listOf(
        SaveOption(SaveChoice.COPY, EditorCopy.SAVE_AS_COPY, EditorCopy.SAVE_AS_COPY_LINE),
        SaveOption(SaveChoice.REPLACE, EditorCopy.REPLACE, EditorCopy.REPLACE_LINE, reason = block?.text),
    )
    fun closeThen(then: () -> Unit) {
        scope.launch { sheet.hide() }.invokeOnCompletion { then() }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        shape = GalleryShape.sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.l)
                .padding(bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Text(EditorCopy.SAVE_TITLE, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            SaveChoiceRows(options, choice, onSelect = { choice = it })
            if (canRemember) {
                Column {
                    RememberChoiceRow(always, { always = it }, EditorCopy.ALWAYS)
                    Text(EditorCopy.ALWAYS_LINE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s, androidx.compose.ui.Alignment.End)) {
                TextButton(onClick = { closeThen(onDismiss) }, modifier = Modifier.heightIn(min = Spacing.touchTarget)) { Text(EditorCopy.CANCEL) }
                Button(onClick = { closeThen { onSave(choice, always) } }, modifier = Modifier.heightIn(min = Spacing.touchTarget)) {
                    Text(if (choice == SaveChoice.REPLACE) EditorCopy.REPLACE else EditorCopy.SAVE_AS_COPY)
                }
            }
        }
    }
}

/**
 * What Save did, said after the editor closed, in the shell's snackbar (over the viewer): "Replaced original" with
 * Undo while the old bytes are kept. Undo runs on a scope of its own, through the shell's actions, so it works after the
 * editor is gone.
 */
internal object ReplaceMessages {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun replaced(app: Context, item: MediaItem, undoable: Boolean, fallback: OriginalWrites) {
        val status = ActionStatus.shared
        if (status == null || !undoable) return say(app, EditorCopy.REPLACED)
        status.message(EditorCopy.REPLACED, ActionStatus.UNDO) {
            scope.launch {
                val writes = ShellActions.current?.originals ?: fallback
                // The editor's own hold ends with the editor, so the Undo that follows holds the icon switch itself.
                val text = when (val r = IconSwitchHold.during("undo replace") { writes.undoReplace(item) }) {
                    is ReplaceOutcome.Replaced -> if (r.pastEarlierReplace) EditorCopy.ORIGINAL_BACK_ALL else EditorCopy.ORIGINAL_BACK
                    is ReplaceOutcome.Failed -> if (r.problem == ReplaceProblem.GONE) EditorCopy.UNDO_GONE else EditorCopy.replaceFailed(r.problem)
                    ReplaceOutcome.Declined, ReplaceOutcome.NeedsAccess -> EditorCopy.REPLACE_DECLINED
                }
                say(app, text)
            }
        }
    }

    fun say(app: Context, text: String) {
        ActionStatus.shared?.message(text) ?: Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
    }
}
