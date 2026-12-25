package com.markfoundry.gallery.ui.components.dot

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DatePickerColors
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.DateRangePickerDefaults
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TimeInputColors
import androidx.compose.material3.TimeInputDefaults
import androidx.compose.material3.TimePickerColors
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.TimePickerDialogDefaults
import androidx.compose.material3.TimePickerState
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import androidx.compose.material3.DatePicker as M3DatePicker
import androidx.compose.material3.DatePickerDialog as M3DatePickerDialog
import androidx.compose.material3.DateRangePicker as M3DateRangePicker
import androidx.compose.material3.TimeInput as M3TimeInput
import androidx.compose.material3.TimePicker as M3TimePicker
import androidx.compose.material3.TimePickerDialog as M3TimePickerDialog

/*
 * Drop-in Dot forms of Material's date and time pickers (DESIGN-DOT 5: "date pickers" are tokens plus the outlined
 * container). Same names, parameters and Material defaults; Standard calls Material with what it was given. Under Dot:
 * every digit and label of the picker in system mono (the headline, weekday letters, days, years, the clock face, the
 * time fields), sentences left in sans; the container is the surface with a 1 dp outline and no tonal elevation; the
 * selected day, year, time field and hand are white on black (inverted, never a tonal fill); today is ringed in
 * `outline`. A caller's own colours still win.
 */

/** The type a Dot picker draws with: the roles Material's pickers use for digits and labels, in mono. */
internal fun Typography.forDotPicker(): Typography = copy(
    displayLarge = displayLarge.mono(),
    displayMedium = displayMedium.mono(),
    headlineLarge = headlineLarge.mono(),
    titleLarge = titleLarge.mono(),
    titleMedium = titleMedium.mono(),
    titleSmall = titleSmall.mono(),
    bodyLarge = bodyLarge.mono(),
)

/**
 * Under Dot, [content] sees [forDotPicker] type and no tonal tint (the time dialog lifts its surface by a fixed tonal
 * elevation it has no parameter for; with the tint set to the surface itself the surface stays plain). Standard: as is.
 */
@Composable
private fun DotPickerType(content: @Composable () -> Unit) {
    if (!LocalUiStyle.current.isDot) return content()
    val type = MaterialTheme.typography
    val picker = remember(type) { type.forDotPicker() }
    val scheme = MaterialTheme.colorScheme
    val flat = remember(scheme) { scheme.copy(surfaceTint = scheme.surface) }
    MaterialTheme(colorScheme = flat, typography = picker, shapes = MaterialTheme.shapes, content = content)
}

/** The Dot date picker colours (DESIGN-DOT 3.1): surface, white-on-black selection, `outline` ring on today. */
@Composable
fun dotDatePickerColors(): DatePickerColors {
    val s = MaterialTheme.colorScheme
    return DatePickerDefaults.colors(
        containerColor = s.surface,
        titleContentColor = s.onSurfaceVariant,
        headlineContentColor = s.onSurface,
        weekdayContentColor = s.onSurfaceVariant,
        subheadContentColor = s.onSurfaceVariant,
        navigationContentColor = s.onSurface,
        yearContentColor = s.onSurface,
        currentYearContentColor = s.onSurface,
        selectedYearContentColor = s.onPrimary,
        selectedYearContainerColor = s.primary,
        dayContentColor = s.onSurface,
        selectedDayContentColor = s.onPrimary,
        selectedDayContainerColor = s.primary,
        todayContentColor = s.onSurface,
        todayDateBorderColor = s.outline,
        dayInSelectionRangeContentColor = s.onSurface,
        dayInSelectionRangeContainerColor = s.surfaceContainerHigh,
        dividerColor = s.outlineVariant,
    )
}

@Composable
private fun datePickerColors(colors: DatePickerColors?): DatePickerColors =
    colors ?: if (LocalUiStyle.current.isDot) dotDatePickerColors() else DatePickerDefaults.colors()

/**
 * The Dot time picker colours: the clock face drawn without a fill (its numbers and the white hand carry it), the
 * selected hour or minute field inverted, the other on `surfaceContainerHigh` (the keypad-key role), AM / PM outlined.
 */
@Composable
fun dotTimePickerColors(): TimePickerColors {
    val s = MaterialTheme.colorScheme
    return TimePickerDefaults.colors(
        clockDialColor = Color.Transparent,
        clockDialSelectedContentColor = s.onPrimary,
        clockDialContentColor = s.onSurface,
        selectorColor = s.primary,
        containerColor = s.surface,
        periodSelectorBorderColor = s.outline,
        periodSelectorSelectedContainerColor = s.primary,
        periodSelectorContainerColor = Color.Transparent,
        periodSelectorSelectedContentColor = s.onPrimary,
        periodSelectorContentColor = s.onSurfaceVariant,
        timeSelectorSelectedContainerColor = s.primary,
        timeSelectorContainerColor = s.surfaceContainerHigh,
        timeSelectorSelectedContentColor = s.onPrimary,
        timeSelectorContentColor = s.onSurface,
    )
}

/** Material's DatePickerDialog; under Dot outlined on the surface, its content in [forDotPicker] type. */
@Composable
fun DatePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    shape: Shape = DatePickerDefaults.shape,
    tonalElevation: Dp = DatePickerDefaults.TonalElevation,
    colors: DatePickerColors? = null,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    content: @Composable ColumnScope.() -> Unit,
) {
    val dot = LocalUiStyle.current.isDot
    val c = datePickerColors(colors)
    DotPickerType {
        M3DatePickerDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = confirmButton,
            modifier = if (dot) modifier.dotOutline(shape) else modifier,
            dismissButton = dismissButton,
            shape = shape,
            tonalElevation = if (dot) 0.dp else tonalElevation,
            colors = c,
            properties = properties,
            content = content,
        )
    }
}

/**
 * Material's DatePicker; under Dot with [dotDatePickerColors] and mono digits. [title] is required here: Material's
 * default title is padded by an internal value this wrapper cannot repeat exactly.
 */
@Composable
fun DatePicker(
    state: DatePickerState,
    title: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    dateFormatter: DatePickerFormatter = remember { DatePickerDefaults.dateFormatter() },
    colors: DatePickerColors? = null,
    showModeToggle: Boolean = true,
) {
    val c = datePickerColors(colors)
    DotPickerType { M3DatePicker(state, modifier, dateFormatter, c, title = title, showModeToggle = showModeToggle) }
}

/** Material's DateRangePicker; under Dot with [dotDatePickerColors] and mono digits. */
@Composable
fun DateRangePicker(
    state: DateRangePickerState,
    modifier: Modifier = Modifier,
    dateFormatter: DatePickerFormatter = remember { DatePickerDefaults.dateFormatter() },
    colors: DatePickerColors? = null,
    showModeToggle: Boolean = true,
) {
    val c = datePickerColors(colors)
    DotPickerType { M3DateRangePicker(state, modifier, dateFormatter, c, showModeToggle = showModeToggle) }
}

/** Material's TimePickerDialog; under Dot outlined on the surface, its content in [forDotPicker] type. */
@Composable
fun TimePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    modeToggleButton: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null,
    shape: Shape = TimePickerDialogDefaults.shape,
    containerColor: Color = TimePickerDialogDefaults.containerColor,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dot = LocalUiStyle.current.isDot
    DotPickerType {
        M3TimePickerDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = confirmButton,
            title = title,
            modifier = if (dot) modifier.dotOutline(shape) else modifier,
            properties = properties,
            modeToggleButton = modeToggleButton,
            dismissButton = dismissButton,
            shape = shape,
            containerColor = if (dot) MaterialTheme.colorScheme.surface else containerColor,
            content = content,
        )
    }
}

/** Material's dial TimePicker; under Dot with [dotTimePickerColors] and mono digits. */
@Composable
fun TimePicker(state: TimePickerState, modifier: Modifier = Modifier, colors: TimePickerColors? = null) {
    val c = colors ?: if (LocalUiStyle.current.isDot) dotTimePickerColors() else TimePickerDefaults.colors()
    DotPickerType { M3TimePicker(state, modifier, c) }
}

/** Material's keyboard TimeInput; under Dot with the time fields' Dot colours and mono digits. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeInput(state: TimePickerState, modifier: Modifier = Modifier, colors: TimeInputColors? = null) {
    val s = MaterialTheme.colorScheme
    val c = colors ?: if (LocalUiStyle.current.isDot) {
        TimeInputDefaults.colors(
            containerColor = s.surface,
            periodSelectorBorderColor = s.outline,
            periodSelectorSelectedContainerColor = s.primary,
            periodSelectorContainerColor = Color.Transparent,
            periodSelectorSelectedContentColor = s.onPrimary,
            periodSelectorContentColor = s.onSurfaceVariant,
        )
    } else {
        TimeInputDefaults.colors()
    }
    DotPickerType { M3TimeInput(state, modifier, c) }
}

/** Keeps [DateRangePickerDefaults] reachable for callers that build their own title from it. */
@Suppress("unused")
private val rangeDefaults = DateRangePickerDefaults
