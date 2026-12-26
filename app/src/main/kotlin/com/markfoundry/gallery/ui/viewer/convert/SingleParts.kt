package com.markfoundry.gallery.ui.viewer.convert

import com.markfoundry.gallery.AppInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.markfoundry.gallery.convert.CompressPlan
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.Switch
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing

/** The words of the single-photo sheets. */
internal object SingleSheetText {
    const val CONVERT_MENU = "Convert to HEIC..."
    const val COMPRESS_MENU = "Compress..."
    const val CONVERT_TITLE = "Convert to HEIC"
    const val COMPRESS_TITLE = "Compress"
    const val CANCEL = "Cancel"
    const val CONVERT = "Convert"
    const val SAVE = "Save"
    const val QUALITY = "Quality"
    const val HIGH = "High"
    const val SMALLER = "Smaller"
    const val SIZE = "Size"
    const val RESIZE = "Resize"
    const val GOOD_TO_KNOW = "Good to know"
    const val TICK_TO_GO_ON = "Tick to go on"
    const val JPG_FATE = "What happens to the JPG"
    const val KEEP_JPG = "Keep the JPG"
    const val KEEP_JPG_LINE = "The HEIC is saved next to it with the same name."
    const val TRASH_JPG = "Move the JPG to Trash"
    const val TRASH_JPG_LINE = "Trash keeps it for 30 days and Undo brings it back. Albums, tags and dates move to the HEIC."
    const val MAKING = "Making the HEIC to see its size"
    const val MEASURING = "Measuring the new size"
    const val NO_HEIC = "This phone can't make HEIC. The JPG stays as it is."
    const val NO_MEMORY = "This picture is too large for this phone's memory at this size. Pick a smaller size."
    const val PHOTO_GONE = "This photo is no longer there, or ${AppInfo.NAME} can no longer open it."
    const val NO_SIZE = "Could not measure the new size. Try another size, or try again."
    const val NOT_COMPRESSIBLE = "${AppInfo.NAME} can't compress this file."
    const val NOTHING_TO_SHRINK = "This file has no quality setting and is already smaller than every size here."
    const val REMOVE_LOCATION = "Remove location"
    const val SAVE_COPY = "Save a copy"
    const val REPLACE = "Replace the original"
    const val COPIES_ONLY = "A selection is always saved as copies next to the originals."
    const val COPY_MODE = "Saved as a copy next to the original (as set in Settings, When saving an edit)."

    fun copyLine(name: String, stripLocation: Boolean, canReadLocation: Boolean) = CompressPlan.copyLine(name, stripLocation, canReadLocation)

    fun replaceLine(stripLocation: Boolean) = CompressPlan.replaceLine(stripLocation)
    fun smaller(percent: Int) = "$percent% smaller"

    /** One line of the sheet for [count] of the selected photos: "1 photo: ...", "3 photos: ...". */
    fun counted(count: Int, text: String) = "$count ${if (count == 1) "photo" else "photos"}: $text"
}

/** The sheet around both tools: Dot heading and mono line, a scrolling column with the sheet's margins. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SingleSheet(title: String, subtitle: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin).padding(bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Column {
                DotHeading(title, style = MaterialTheme.typography.titleLarge)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

/** A labelled block: a small heading, then its content. */
@Composable
internal fun Section(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(dotCase(label), style = MaterialTheme.typography.labelLarge.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** The size line: a spinner and what is being measured, or the numbers. Read out when it changes. */
@Composable
internal fun EstimateRow(working: String?, line: String?, detail: String? = null, error: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (working != null) {
            CircularProgressIndicator(Modifier.size(Spacing.icon), strokeWidth = Spacing.xs / 2)
            Text(working, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (line != null) {
            Column {
                Text(line, style = MaterialTheme.typography.titleMedium, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A tick row for a warning the owner must accept: 48 dp to touch, its state read out. */
@Composable
internal fun AcceptRow(checked: Boolean, onChange: (Boolean) -> Unit, text: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .semantics { stateDescription = if (checked) "Accepted" else "Not accepted" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        com.markfoundry.gallery.ui.components.dot.Checkbox(checked = checked, onCheckedChange = null)
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** A switch row: the label on the left, the switch on the right, the whole row toggles. */
@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun Note(text: String, error: Boolean = false) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Cancel and the main button; while a run is going, one Cancel and its progress. */
@Composable
internal fun SheetButtons(label: String, enabled: Boolean, onCancel: () -> Unit, onGo: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onCancel) { Text(dotCase(SingleSheetText.CANCEL)) }
        Button(onClick = onGo, enabled = enabled) { Text(dotCase(label)) }
    }
}

@Composable
internal fun RunProgress(text: String, done: Int, total: Int, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (total > 1) LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextButton(onClick = onCancel) { Text(dotCase(SingleSheetText.CANCEL)) } }
    }
}
