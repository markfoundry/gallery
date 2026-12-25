package com.markfoundry.gallery.ui.dates

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import com.markfoundry.gallery.data.DateChange
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.DateResolver
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.ExifDateReader
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.capturedDates
import com.markfoundry.gallery.data.isSet
import com.markfoundry.gallery.domain.DateEdits
import com.markfoundry.gallery.ui.components.dot.DatePicker
import com.markfoundry.gallery.ui.components.dot.DatePickerDialog
import com.markfoundry.gallery.ui.components.dot.TimeInput
import com.markfoundry.gallery.ui.components.dot.TimePicker
import com.markfoundry.gallery.ui.components.dot.TimePickerDialog
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a finished change said, and how to take it back (null when nothing changed). The host shows it with Undo. */
class DateEditResult(val message: String, val undo: (() -> Unit)?)

private enum class Step { CHOOSE, DATE, TIME }

/**
 * "Change date and time" (design 5.10 and the selection's "Edit date and time..."): the date picker, then the time
 * picker. For several items a first step chooses between setting them all to one date and time and shifting them by
 * days and hours. Only the app's own store changes ([DateOverrideStore], owner decision 7): no permission is asked and
 * the files are never written. "Reset to original" shows when an item has a date set in Photos. [onDone] gets the
 * message for an Undo snackbar; the library regroups by itself.
 *
 * Photos whose date is only an estimate (the file name, its last change or when it was added) get their EXIF date
 * read first, off the main thread and with progress, so a change never starts from a guess when the camera recorded
 * the time (review 1225b, P2 5). One still without a real date is shifted from the date shown and stays shown as an
 * estimate.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateEditDialog(items: List<MediaItem>, onDismiss: () -> Unit, onDone: (DateEditResult) -> Unit) {
    if (items.isEmpty()) return
    val context = LocalContext.current
    val store = remember { DateOverrideStore.get(context) }
    val zone = remember { ZoneId.systemDefault() }
    val nowMs = remember { System.currentTimeMillis() }
    val many = items.size > 1
    var step by rememberSaveable { mutableStateOf(if (many) Step.CHOOSE else Step.DATE) }
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val canReset = items.any { it.dateSource.isSet }
    // The pickers start at the first item's date (the newest of a selection), or today when it has none.
    val startMs = items.first().takenMs.takeIf { DateResolver.settable(it, nowMs) } ?: nowMs
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf<String?>(null) }
    var readJob by remember { mutableStateOf<Job?>(null) }

    fun finish(message: String, change: DateChange) {
        onDone(DateEditResult(message, if (change.count > 0) ({ store.undo(change) }) else null))
    }

    /** The EXIF dates of the photos that need them ([DateEdits.needsRealDate]), then [then] on the main thread. */
    fun withRealDates(then: (Map<Long, Long>) -> Unit) {
        if (readJob?.isActive == true) return
        val need = items.filter(DateEdits::needsRealDate)
        if (need.isEmpty()) return then(emptyMap())
        readJob = scope.launch {
            reading = DateEditText.reading(0, need.size)
            val real = try {
                ExifDateReader.capturedDates(context, need, zone, System.currentTimeMillis()) { n ->
                    if (n % READ_PROGRESS_EVERY == 0) reading = DateEditText.reading(n, need.size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nothing read: the change starts from the dates shown, as before.
                emptyMap()
            }
            reading = null
            then(real)
        }
    }

    fun reset() {
        val change = store.reset(items)
        finish(DateEditText.reset(change.count), change)
    }

    when (step) {
        Step.CHOOSE -> ChooseStep(
            items = items,
            zone = zone,
            nowMs = nowMs,
            canReset = canReset,
            reading = reading,
            onSetAll = { step = Step.DATE },
            onShift = { days, hours ->
                withRealDates { real ->
                    val plan = DateEdits.shiftAll(items, days, hours, System.currentTimeMillis(), zone, real)
                    val change = store.set(plan.dates, plan.estimated)
                    finish(DateEditText.changed(change.count, plan.skipped), change)
                }
            },
            onReset = ::reset,
            onDismiss = onDismiss,
        )
        Step.DATE -> {
            val years = remember(nowMs, zone) { DateEdits.years(nowMs, zone) }
            val selectable = remember(nowMs, zone) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) = DateEdits.isSelectableDay(utcTimeMillis, nowMs, zone)

                    override fun isSelectableYear(year: Int) = year in years
                }
            }
            val state = rememberDatePickerState(
                initialSelectedDateMillis = pickedDay ?: DateEdits.pickerDay(startMs, zone),
                yearRange = years,
                selectableDates = selectable,
            )
            DatePickerDialog(
                onDismissRequest = onDismiss,
                shape = GalleryShape.xl,
                confirmButton = {
                    TextButton(
                        enabled = state.selectedDateMillis != null,
                        onClick = {
                            pickedDay = state.selectedDateMillis
                            step = Step.TIME
                        },
                    ) { Text(DateEditText.NEXT) }
                },
                dismissButton = {
                    Row {
                        if (!many && canReset) TextButton(onClick = ::reset) { Text(DateEditText.RESET) }
                        TextButton(onClick = { if (many) step = Step.CHOOSE else onDismiss() }) {
                            Text(if (many) DateEditText.BACK else DateEditText.CANCEL)
                        }
                    }
                },
            ) {
                DatePicker(state, title = { PickerTitle() })
            }
        }
        Step.TIME -> {
            val (hour, minute) = remember(startMs, zone) { DateEdits.clock(startMs, zone) }
            val time = rememberTimePickerState(hour, minute, DateFormat.is24HourFormat(context))
            var typing by rememberSaveable { mutableStateOf(false) }
            TimePickerDialog(
                onDismissRequest = onDismiss,
                shape = GalleryShape.xl,
                title = { Text(reading ?: DateEditText.TITLE, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
                confirmButton = {
                    TextButton(enabled = reading == null, onClick = {
                        val day = pickedDay ?: DateEdits.pickerDay(startMs, zone)
                        val hour = time.hour
                        val minute = time.minute
                        withRealDates { real ->
                            val plan = DateEdits.setAll(items, day, hour, minute, System.currentTimeMillis(), zone, real)
                            val change = store.set(plan.dates)
                            finish(DateEditText.changed(change.count, plan.skipped), change)
                        }
                    }) { Text(DateEditText.SAVE) }
                },
                dismissButton = { TextButton(onClick = { step = Step.DATE }) { Text(DateEditText.BACK) } },
                modeToggleButton = {
                    IconButton(onClick = { typing = !typing }) {
                        Icon(
                            if (typing) Icons.Outlined.Schedule else Icons.Outlined.Keyboard,
                            contentDescription = if (typing) DateEditText.TO_DIAL else DateEditText.TO_KEYBOARD,
                        )
                    }
                },
            ) {
                if (typing) TimeInput(time) else TimePicker(time)
            }
        }
    }
}

/** The date picker's title: the dialog's name and that only Photos keeps the change (design 5.10). */
@Composable
private fun PickerTitle() {
    Column(Modifier.padding(start = Spacing.l, end = Spacing.sm, top = Spacing.m)) {
        Text(DateEditText.TITLE, style = MaterialTheme.typography.labelLarge)
        Text(DateEditText.FILE_UNCHANGED, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Several items: set them all to one date and time (the pickers come next), or shift them by days and hours. */
@Composable
private fun ChooseStep(
    items: List<MediaItem>,
    zone: ZoneId,
    nowMs: Long,
    canReset: Boolean,
    reading: String?,
    onSetAll: () -> Unit,
    onShift: (days: Int, hours: Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val motion = LocalMotion.current
    val locale = LocalConfiguration.current.locales[0]
    val is24h = DateFormat.is24HourFormat(LocalContext.current)
    var shifting by rememberSaveable { mutableStateOf(false) }
    var later by rememberSaveable { mutableStateOf(true) }
    var days by rememberSaveable { mutableStateOf("") }
    var hours by rememberSaveable { mutableStateOf("") }
    val sign = if (later) 1 else -1
    val d = sign * (days.toIntOrNull() ?: 0)
    val h = sign * (hours.toIntOrNull() ?: 0)
    val firstDated = remember(items) { items.firstOrNull { it.takenMs > 0 && it.dateSource != DateSource.UNKNOWN } }
    // Photos with no date shown may still have one in their EXIF, read when Shift is pressed.
    val mayHaveDates = remember(items) { items.any(DateEdits::needsRealDate) }
    // What happens to the first dated item (the newest), or why the shift cannot run.
    val preview: Pair<String, Boolean>? = when {
        firstDated == null -> if (mayHaveDates) null else DateEditText.shiftBlocked(anyDated = false) to true
        d == 0 && h == 0 -> null
        else -> {
            val to = DateEdits.shift(firstDated.takenMs, d, h, zone)
            if (DateResolver.settable(to, nowMs)) {
                DateEditText.preview(firstDated.takenMs, to, zone, locale, is24h) to false
            } else {
                DateEditText.shiftBlocked(anyDated = true, tooEarly = to < 1) to true
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = GalleryShape.xl,
        title = { Text(DateEditText.TITLE) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = !shifting, onClick = { shifting = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                        Text(DateEditText.SET_ALL)
                    }
                    SegmentedButton(selected = shifting, onClick = { shifting = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                        Text(DateEditText.SHIFT)
                    }
                }
                AnimatedContent(
                    targetState = shifting,
                    transitionSpec = { (fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast())).using(SizeTransform(clip = false)) },
                    label = "dateEditMode",
                ) { shift ->
                    if (!shift) {
                        Text(DateEditText.setAllLine(items.size), style = MaterialTheme.typography.bodyMedium)
                    } else {
                        ShiftFields(
                            later = later,
                            onLater = { later = it },
                            days = days,
                            onDays = { days = DateEditText.digits(it, MAX_DAY_DIGITS) },
                            hours = hours,
                            onHours = { hours = DateEditText.digits(it, MAX_HOUR_DIGITS) },
                            preview = preview,
                        )
                    }
                }
                Text(DateEditText.FILE_UNCHANGED, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (reading != null) {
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
            }
        },
        confirmButton = {
            if (shifting) {
                TextButton(enabled = reading == null && (firstDated != null || mayHaveDates) && (d != 0 || h != 0), onClick = { onShift(d, h) }) {
                    Text(DateEditText.SHIFT_ACTION)
                }
            } else {
                TextButton(onClick = onSetAll) { Text(DateEditText.NEXT) }
            }
        },
        dismissButton = {
            Row {
                if (canReset) TextButton(onClick = onReset) { Text(DateEditText.RESET) }
                TextButton(onClick = onDismiss) { Text(DateEditText.CANCEL) }
            }
        },
    )
}

/** Earlier or later, then how many days and hours; [preview] is what happens to the first item (or why not). */
@Composable
private fun ShiftFields(
    later: Boolean,
    onLater: (Boolean) -> Unit,
    days: String,
    onDays: (String) -> Unit,
    hours: String,
    onHours: (String) -> Unit,
    preview: Pair<String, Boolean>?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            FilterChip(selected = !later, onClick = { onLater(false) }, label = { Text(DateEditText.EARLIER) })
            FilterChip(selected = later, onClick = { onLater(true) }, label = { Text(DateEditText.LATER) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
            OutlinedTextField(days, onDays, label = { Text(DateEditText.DAYS) }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.weight(1f))
            OutlinedTextField(hours, onHours, label = { Text(DateEditText.HOURS) }, singleLine = true, keyboardOptions = numbers, modifier = Modifier.weight(1f))
        }
        if (preview != null) {
            val (line, problem) = preview
            Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** How often the "Reading dates" line moves while EXIF dates are read (every this many photos). */
private const val READ_PROGRESS_EVERY = 25

private const val MAX_DAY_DIGITS = 5
private const val MAX_HOUR_DIGITS = 4
