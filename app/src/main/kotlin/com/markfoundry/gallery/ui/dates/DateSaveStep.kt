package com.markfoundry.gallery.ui.dates

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogProperties
import com.markfoundry.gallery.actions.ActionStatus
import com.markfoundry.gallery.actions.DateFileRules
import com.markfoundry.gallery.actions.DateSaveMode
import com.markfoundry.gallery.actions.DateWriteResult
import com.markfoundry.gallery.actions.DateWriteWay
import com.markfoundry.gallery.actions.OriginalWrites
import com.markfoundry.gallery.actions.ShellActions
import com.markfoundry.gallery.data.DateChange
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.DateEdits
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The three places a new date can go (owner request 12-25), and what each says for these items. Free of Android. */
internal object DateSaveChoices {
    fun options(items: List<MediaItem>, canReadLocation: Boolean): List<SaveOption<DateSaveMode>> = listOf(
        SaveOption(DateSaveMode.PHOTOS_ONLY, DateEditText.PHOTOS_ONLY, DateEditText.PHOTOS_ONLY_LINE),
        SaveOption(
            DateSaveMode.WRITE_FILE,
            DateEditText.WRITE_FILE,
            DateEditText.WRITE_FILE_LINE,
            reason = writeBlock(items, canReadLocation),
            note = DateEditText.libraryOnly(items.count { DateFileRules.way(it) == DateWriteWay.LIBRARY_ONLY }, items.size),
        ),
        SaveOption(DateSaveMode.COPY, DateEditText.COPY, DateEditText.COPY_LINE),
    )

    /**
     * Why "Write to the file" is off: a file with EXIF here is read without its location when Photos may not read
     * locations, and writing that copy back would lose it. Items whose library row only changes need nothing.
     */
    fun writeBlock(items: List<MediaItem>, canReadLocation: Boolean): String? =
        DateEditText.WRITE_NEEDS_LOCATION.takeIf { !canReadLocation && items.any { DateFileRules.way(it) == DateWriteWay.EXIF } }

    /** The first choice for the Settings value ([dateStart]); one that cannot be picked here falls back to Photos only. */
    fun start(preferred: SaveEditMode, items: List<MediaItem>, canReadLocation: Boolean): DateSaveMode {
        val mode = preferred.dateStart()
        return if (mode == DateSaveMode.WRITE_FILE && writeBlock(items, canReadLocation) != null) DateSaveMode.PHOTOS_ONLY else mode
    }

    /**
     * [plan] split into what is written ([DateSaveMode.WRITE_FILE] or [DateSaveMode.COPY]) and what stays in Photos
     * only: a date shifted from an estimate ([DateEdits.Plan.estimated]) is still a guess and never goes into a file.
     */
    fun split(plan: DateEdits.Plan): Pair<List<Pair<MediaItem, Long>>, List<Pair<MediaItem, Long>>> =
        plan.dates.partition { (item, _) -> item.id !in plan.estimated }
}

/** The three choices as rows; [mode] is the one picked. */
@Composable
internal fun DateModeRows(items: List<MediaItem>, mode: DateSaveMode, canReadLocation: Boolean, onMode: (DateSaveMode) -> Unit) {
    val options = remember(items, canReadLocation) { DateSaveChoices.options(items, canReadLocation) }
    SaveChoiceRows(options, mode, onMode)
}

/** One item's last step: the new date ([newDate]) and where it goes. */
@Composable
internal fun WhereStep(
    newDate: String?,
    rows: @Composable () -> Unit,
    reading: String?,
    onSave: () -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = GalleryShape.xl,
        title = { Text(DateEditText.WHERE) },
        text = {
            // System Back is the Back button: one step, to the time (core-17).
            BackHandler(onBack = onBack)
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                if (newDate != null) Text(newDate, style = MaterialTheme.typography.bodyLarge)
                rows()
                if (reading != null) ReadingLine(reading)
            }
        },
        confirmButton = { TextButton(enabled = reading == null, onClick = onSave) { Text(DateEditText.SAVE) } },
        dismissButton = { TextButton(onClick = onBack) { Text(DateEditText.BACK) } },
    )
}

/** While dates are written or copied: progress per item and Cancel (between items: what is done stays, with Undo). */
@Composable
internal fun WritingStep(mode: DateSaveMode, done: Int, total: Int, stopping: Boolean, onStop: () -> Unit) {
    AlertDialog(
        // Only Cancel stops it: the writes need this screen until they finish.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        shape = GalleryShape.xl,
        title = { Text(DateEditText.writingTitle(mode)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                Text(
                    DateEditText.writing(done, total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        },
        confirmButton = { TextButton(enabled = !stopping, onClick = onStop) { Text(DateEditText.CANCEL) } },
    )
}

/** "Reading dates, 120 of 900" with a bar, while the camera's dates are read first. */
@Composable
internal fun ReadingLine(reading: String) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            reading,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * Undo of a date write, tapped after the dialog is gone: on a scope of its own, through the shell's actions (their
 * system dialog outlives every screen), then said in the shell's snackbar.
 */
internal object DateWriteUndo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun run(app: Context, result: DateWriteResult, photos: DateChange, zone: ZoneId, fallback: OriginalWrites) {
        scope.launch {
            DateOverrideStore.get(app).undo(photos)
            val back = (ShellActions.current?.originals ?: fallback).undoDates(result, zone)
            val text = DateEditText.undone(back)
            ActionStatus.shared?.message(text) ?: Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
        }
    }
}
