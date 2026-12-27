package com.markfoundry.gallery.ui.dates

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Schedule
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import com.markfoundry.gallery.ui.components.dot.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableIntStateOf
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
import com.markfoundry.gallery.actions.DateSaveMode
import com.markfoundry.gallery.actions.OriginalWrites
import com.markfoundry.gallery.actions.ShellActions
import com.markfoundry.gallery.data.DateChange
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.DateResolver
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.ExifDateReader
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.capturedDates
import com.markfoundry.gallery.data.isSet
import com.markfoundry.gallery.domain.DateEdits
import com.markfoundry.gallery.icon.IconSwitchHold
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.ui.components.dot.DatePicker
import com.markfoundry.gallery.ui.components.dot.DatePickerDialog
import com.markfoundry.gallery.ui.components.dot.TimeInput
import com.markfoundry.gallery.ui.components.dot.TimePicker
import com.markfoundry.gallery.ui.components.dot.TimePickerDialog
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a finished change said, and how to take it back (null when nothing changed). The host shows it with Undo. */
class DateEditResult(val message: String, val undo: (() -> Unit)?)

private enum class Step { CHOOSE, DATE, TIME, WHERE }

/**
 * "Change date and time" (design 5.10 and the selection's "Edit date and time..."): the date picker, then the time
 * picker. For several items a first step chooses between setting them all to one date and time and shifting them by
 * days and hours. Where the new date goes is chosen too (owner request 12-25, [DateSaveChoices]): "In Photos only"
 * (the app's own store, [DateOverrideStore]; nothing is asked and the files are not changed), "Write to the file" or
 * "Save a copy with this date" ([OriginalWrites.writeDates], with progress and Cancel). For several items the choice is
 * in the first step, for one it is the last step. The first choice follows Settings, "When saving an edit"
 * ([preferred]). "Reset to original" shows when an item has a date set in Photos. [onDone] gets the message for an
 * Undo snackbar; the library regroups by itself. [writes]: the screen's [OriginalWrites] (else the shell's); without
 * either only Photos keeps dates.
 *
 * Photos whose date is only an estimate (the file name, its last change or when it was added) get their EXIF date
 * read first, off the main thread and with progress, so a change never starts from a guess when the camera recorded
 * the time (review 1225b, P2 5). One still without a real date is shifted from the date shown and stays shown as an
 * estimate, in Photos only whatever the choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateEditDialog(
    items: List<MediaItem>,
    onDismiss: () -> Unit,
    onDone: (DateEditResult) -> Unit,
    preferred: SaveEditMode = SaveEditMode.ASK,
    writes: OriginalWrites? = null,
) {
    if (items.isEmpty()) return
    val context = LocalContext.current
    val store = remember { DateOverrideStore.get(context) }
    val zone = remember { ZoneId.systemDefault() }
    val nowMs = remember { System.currentTimeMillis() }
    val many = items.size > 1
    val files = writes ?: ShellActions.current?.originals
    val canReadLocation = remember(files) { files?.canReadLocation == true }
    var step by rememberSaveable { mutableStateOf(if (many) Step.CHOOSE else Step.DATE) }
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var pickedClock by rememberSaveable { mutableStateOf<Pair<Int, Int>?>(null) }
    var mode by rememberSaveable { mutableStateOf(if (files == null) DateSaveMode.PHOTOS_ONLY else DateSaveChoices.start(preferred, items, canReadLocation)) }
    val canReset = items.any { it.dateSource.isSet }
    // The pickers start at the first item's date (the newest of a selection), or today when it has none.
    val startMs = items.first().takenMs.takeIf { DateResolver.settable(it, nowMs) } ?: nowMs
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf<String?>(null) }
    var readJob by remember { mutableStateOf<Job?>(null) }
    // A write in progress: how far it got, and Cancel (checked between items).
    var writing by remember { mutableStateOf(false) }
    var written by remember { mutableIntStateOf(0) }
    var writeTotal by remember { mutableIntStateOf(0) }
    val stop = remember { AtomicBoolean(false) }
    var stopping by remember { mutableStateOf(false) }

    fun finish(message: String, change: DateChange) {
        onDone(DateEditResult(message, if (change.count > 0) ({ store.undo(change) }) else null))
    }

    /** [plan] where [mode] says: Photos only, or the files (or copies) with what was only a guess kept in Photos. */
    fun commit(plan: DateEdits.Plan) {
        if (mode == DateSaveMode.PHOTOS_ONLY || files == null) {
            val change = store.set(plan.dates, plan.estimated)
            return finish(DateEditText.changed(change.count, plan.skipped), change)
        }
        val writeMode = mode
        val (toWrite, guesses) = DateSaveChoices.split(plan)
        // Written to the file: a guess moves in Photos only. As a copy: the original keeps its date, so a guess is left.
        val guessed = if (guesses.isEmpty() || writeMode == DateSaveMode.COPY) DateChange.NONE else store.set(guesses, plan.estimated)
        stop.set(false)
        stopping = false
        written = 0
        writeTotal = toWrite.size
        writing = true
        scope.launch {
            // In the dialog's scope, so a launcher icon change would cancel it half way through the photos (docs/ICON.md).
            val result = IconSwitchHold.during("date write") { files.writeDates(toWrite, writeMode, zone, stop::get) { n -> written = n } }
            writing = false
            val app = context.applicationContext
            val undo = if (result.undoable || guessed.count > 0) ({ DateWriteUndo.run(app, result, guessed, zone, files) }) else null
            onDone(DateEditResult(DateEditText.written(result.outcome, guesses.size), undo))
        }
    }

    val modeRows: (@Composable () -> Unit)? = if (files == null) null else ({ DateModeRows(items, mode, canReadLocation) { mode = it } })

    if (writing) {
        WritingStep(mode, written, writeTotal, stopping) {
            stopping = true
            stop.set(true)
        }
        return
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
            modeRows = modeRows,
            onSetAll = { step = Step.DATE },
            onShift = { days, hours ->
                withRealDates { real -> commit(DateEdits.shiftAll(items, days, hours, System.currentTimeMillis(), zone, real)) }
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
                // Several items came from the choice of where the date goes: system Back returns to it, as the Back button does.
                BackHandler(enabled = many) { step = Step.CHOOSE }
                // Several items chose where the date goes first: the picker says it. One chooses after the time.
                val line = when {
                    files == null -> DateEditText.PHOTOS_ONLY_LINE
                    many -> DateSaveChoices.options(items, canReadLocation).first { it.value == mode }.title
                    else -> null
                }
                DatePicker(state, title = { PickerTitle(line) })
            }
        }
        Step.TIME -> {
            val (hour, minute) = remember(startMs, zone) { pickedClock ?: DateEdits.clock(startMs, zone) }
            val time = rememberTimePickerState(hour, minute, DateFormat.is24HourFormat(context))
            var typing by rememberSaveable { mutableStateOf(false) }
            // One item chooses where the date goes after the time; several chose it first.
            val last = many || files == null
            TimePickerDialog(
                onDismissRequest = onDismiss,
                shape = GalleryShape.xl,
                // Room between the title and the time fields (core-18).
                title = { Text(reading ?: DateEditText.TITLE, Modifier.padding(bottom = Spacing.s).semantics { liveRegion = LiveRegionMode.Polite }) },
                confirmButton = {
                    TextButton(enabled = reading == null, onClick = {
                        val day = pickedDay ?: DateEdits.pickerDay(startMs, zone)
                        val hour = time.hour
                        val minute = time.minute
                        if (last) {
                            withRealDates { real -> commit(DateEdits.setAll(items, day, hour, minute, System.currentTimeMillis(), zone, real)) }
                        } else {
                            pickedClock = hour to minute
                            step = Step.WHERE
                        }
                    }) { Text(if (last) DateEditText.SAVE else DateEditText.NEXT) }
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
                // System Back is the Back button: one step, the picked day kept (core-17).
                BackHandler { step = Step.DATE }
                if (typing) TimeInput(time) else TimePicker(time)
            }
        }
        Step.WHERE -> {
            val day = pickedDay ?: DateEdits.pickerDay(startMs, zone)
            val (hour, minute) = pickedClock ?: DateEdits.clock(startMs, zone)
            val locale = LocalConfiguration.current.locales[0]
            val is24h = DateFormat.is24HourFormat(context)
            val newMs = remember(day, hour, minute) { DateEdits.setAll(items, day, hour, minute, nowMs, zone).dates.firstOrNull()?.second }
            WhereStep(
                newDate = newMs?.let { DateEditText.at(it, zone, locale, is24h) },
                rows = { modeRows?.invoke() },
                reading = reading,
                onSave = { withRealDates { real -> commit(DateEdits.setAll(items, day, hour, minute, System.currentTimeMillis(), zone, real)) } },
                onBack = { step = Step.TIME },
                onDismiss = onDismiss,
            )
        }
    }
}

/** The date picker's title: the dialog's name and, when it was chosen first, where the date goes. */
@Composable
private fun PickerTitle(line: String?) {
    Column(Modifier.padding(start = Spacing.l, end = Spacing.sm, top = Spacing.m)) {
        Text(DateEditText.TITLE, style = MaterialTheme.typography.labelLarge)
        if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    modeRows: (@Composable () -> Unit)?,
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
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
                if (modeRows != null) {
                    modeRows()
                } else {
                    Text(DateEditText.PHOTOS_ONLY_LINE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (reading != null) ReadingLine(reading)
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
