package com.markfoundry.gallery.ui.dates

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import com.markfoundry.gallery.ui.components.dot.Checkbox
import androidx.compose.material3.MaterialTheme
import com.markfoundry.gallery.ui.components.dot.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.markfoundry.gallery.actions.DateSaveMode
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** One option of a save choice, and why it cannot be picked ([reason], null when it can). */
internal class SaveOption<T>(val value: T, val title: String, val line: String, val reason: String? = null, val note: String? = null)

/**
 * The options of a save choice (owner request 12-25: the editor's Save and the date and location changes) as one
 * segmented group of radio rows, the look every list in the app has (Dot outlines included). A disabled option says
 * why in its own row; [SaveOption.note] adds a line about what it does for some of the items.
 */
@Composable
internal fun <T> SaveChoiceRows(options: List<SaveOption<T>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        options.forEachIndexed { i, o ->
            ChoiceRow(o, selected = o.value == selected, shape = segmentShape(i, options.size), onSelect = { onSelect(o.value) })
        }
    }
}

@Composable
private fun <T> ChoiceRow(option: SaveOption<T>, selected: Boolean, shape: Shape, onSelect: () -> Unit) {
    val dot = LocalUiStyle.current.isDot
    val enabled = option.reason == null
    val motion = LocalMotion.current
    Surface(
        shape = if (dot) shape.forDot() else shape,
        color = if (dot) Color.Transparent else if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (selected && !dot) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (dot) Modifier.dotSegmentOutline(shape) else Modifier)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
    ) {
        Row(
            Modifier
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)
                .animateContentSize(motion.spatialFast()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Column(Modifier.weight(1f).alpha(if (enabled) 1f else DISABLED)) {
                Text(option.title, style = MaterialTheme.typography.bodyLarge)
                Text(option.reason ?: option.line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                option.note?.takeIf { enabled }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

/** "Always do this": a checkbox row with a 48 dp target; its state is read out. */
@Composable
internal fun RememberChoiceRow(checked: Boolean, onChange: (Boolean) -> Unit, text: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Spacing.touchTarget)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .semantics { stateDescription = if (checked) "On" else "Off" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The date dialog's first choice for a Settings value: Photos only unless the user always copies or always replaces. */
internal fun SaveEditMode.dateStart(): DateSaveMode = when (this) {
    SaveEditMode.ASK -> DateSaveMode.PHOTOS_ONLY
    SaveEditMode.COPY -> DateSaveMode.COPY
    SaveEditMode.REPLACE -> DateSaveMode.WRITE_FILE
}

private const val DISABLED = 0.6f
