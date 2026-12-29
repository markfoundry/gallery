package com.markfoundry.gallery.ui.stats

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.domain.LibraryStats
import com.markfoundry.gallery.domain.NamedCount
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.StatsCompute
import com.markfoundry.gallery.domain.StatsSlice
import com.markfoundry.gallery.domain.StatsText
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing

/** What the screen shows: the counting, a failure, a library with nothing in it, or the numbers. */
private enum class Body { LOADING, ERROR, NOTHING, NUMBERS }

private fun bodyOf(ui: StatsUi): Body = when {
    ui.stats != null && ui.stats.totals.count > 0 -> Body.NUMBERS
    ui.stats != null -> Body.NOTHING
    ui.failed -> Body.ERROR
    else -> Body.LOADING
}

/**
 * "Your library in numbers" (docs/STATS.md): totals, the years, a calendar of dots, the busiest day and streaks, the
 * hours of the day, the biggest folders, the formats and the cameras. It opens from the saved result at once; the
 * numbers move to the new ones when they are made. Every figure that names photos opens them through [onSlice].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatsScreen(
    ui: StatsUi,
    list: LazyListState,
    calendarYear: Int?,
    onCalendarYear: (Int) -> Unit,
    onSlice: (StatsSlice) -> Unit,
    onLargeFiles: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val motion = LocalMotion.current
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { PushedTopBar("Stats", onBack, scroll, subtitle = "Your library in numbers") },
    ) { pad ->
        AnimatedContent(bodyOf(ui), transitionSpec = { motion.fadeThrough() }, label = "statsBody") { body ->
            when (body) {
                Body.LOADING -> EmptyState(Icons.Outlined.QueryStats, "Counting your library", Modifier.padding(pad).appear(), tone = EmptyTone.WORKING)
                Body.ERROR -> EmptyState(
                    Icons.Outlined.ErrorOutline,
                    "Could not count your library",
                    Modifier.padding(pad).appear(),
                    body = "Nothing was changed. Try again in a moment.",
                    actionLabel = "Try again",
                    onAction = onRetry,
                    tone = EmptyTone.ERROR,
                )
                Body.NOTHING -> EmptyState(
                    Icons.Outlined.QueryStats,
                    "Nothing to count yet",
                    Modifier.padding(pad).appear(),
                    body = "Photos and videos you add show up here as numbers.",
                )
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    contentPadding = PaddingValues(
                        start = Spacing.screenMargin,
                        end = Spacing.screenMargin,
                        top = pad.calculateTopPadding() + Spacing.s,
                        bottom = barClearance() + Spacing.m,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Spacing.groupGap),
                ) {
                    statsCards(ui, ui.stats!!, calendarYear, onCalendarYear, onSlice, onLargeFiles)
                }
            }
        }
    }
}

private fun LazyListScope.statsCards(
    ui: StatsUi,
    s: LibraryStats,
    calendarYear: Int?,
    onCalendarYear: (Int) -> Unit,
    onSlice: (StatsSlice) -> Unit,
    onLargeFiles: () -> Unit,
) {
    item(key = "totals", contentType = "card") { TotalsCard(s, onSlice, onLargeFiles) }
    if (s.years.isNotEmpty()) item(key = "years", contentType = "card") { YearsCard(s, onSlice) }
    item(key = "calendar", contentType = "card") {
        StatsCard("Calendar") { CalendarBody(s.days, calendarYear, onCalendarYear, ui.today, onDay = { onSlice(StatsSlice.Day(it)) }) }
    }
    if (s.busiestDay != null || s.longestStreak != null) item(key = "highlights", contentType = "card") { HighlightsCard(ui, s, onSlice) }
    if (s.hours.any { it > 0 }) item(key = "hours", contentType = "card") { HoursCard(s, onSlice) }
    if (s.folders.isNotEmpty()) item(key = "folders", contentType = "card") { FoldersCard(s, onSlice) }
    if (s.formats.isNotEmpty()) item(key = "formats", contentType = "card") { FormatsCard(s, onSlice) }
    if (s.cameras.eligible > 0) item(key = "cameras", contentType = "card") { CamerasCard(ui, s) }
}

@Composable
private fun TotalsCard(s: LibraryStats, onSlice: (StatsSlice) -> Unit, onLargeFiles: () -> Unit) {
    val t = s.totals
    StatsCard("Library") {
        BigNumber(SizeFormat.count(t.count), spoken = "${SizeFormat.items(t.count)} in your library")
        Caption("Photos and videos")
        ValueRow(
            "Photos", SizeFormat.count(t.photos), "Photos, ${SizeFormat.count(t.photos)}. Opens them",
            Modifier.padding(top = Spacing.s), onClick = if (t.photos > 0) ({ onSlice(StatsSlice.Photos) }) else null,
        )
        ValueRow(
            "Videos", SizeFormat.count(t.videos), "Videos, ${SizeFormat.count(t.videos)}. Opens them",
            onClick = if (t.videos > 0) ({ onSlice(StatsSlice.Videos) }) else null,
        )
        ValueRow(
            "Size", SizeFormat.bytes(t.bytes), "They take ${CleanupFormat.spokenSize(t.bytes)}" + if (t.bytes > 0) ". Opens large files" else "",
            supporting = "Photos ${SizeFormat.bytes(t.photoBytes)}, videos ${SizeFormat.bytes(t.videoBytes)}",
            onClick = if (t.bytes > 0) onLargeFiles else null,
            onClickLabel = "Open large files",
        )
        StatsText.undatedLine(s.undated)?.let { Caption(it, Modifier.padding(top = Spacing.s)) }
    }
}

@Composable
private fun YearsCard(s: LibraryStats, onSlice: (StatsSlice) -> Unit) {
    val max = s.years.maxOf { it.count }
    StatsCard("By year") {
        for (y in s.years.asReversed()) {
            BarRow(
                label = y.year.toString(),
                value = SizeFormat.count(y.count),
                fraction = StatsText.barFraction(y.count, max),
                spoken = "${y.year}, ${SizeFormat.items(y.count)}. Opens them",
                onClick = { onSlice(StatsSlice.Year(y.year)) },
            )
        }
    }
}

@Composable
private fun HighlightsCard(ui: StatsUi, s: LibraryStats, onSlice: (StatsSlice) -> Unit) {
    StatsCard("Highlights") {
        s.busiestDay?.let { d ->
            val day = StatsText.day(d.epochDay)
            ValueRow("Busiest day", day, "Busiest day, $day, ${SizeFormat.items(d.count)}. Opens them", supporting = SizeFormat.items(d.count), onClick = { onSlice(StatsSlice.Day(d.epochDay)) })
        }
        s.longestStreak?.let { l ->
            val range = StatsText.dayRange(l.startDay, l.endDay)
            ValueRow(
                "Longest streak", StatsText.days(l.days), "Longest streak, ${StatsText.days(l.days)}, $range. Opens them",
                supporting = range, onClick = { onSlice(StatsSlice.Days(l.startDay, l.endDay)) },
            )
        }
        s.currentRunAt(ui.today)?.let { run ->
            val range = StatsText.dayRange(run.startDay, run.endDay)
            ValueRow(
                "Current streak", StatsText.days(run.days), "Current streak, ${StatsText.days(run.days)}, $range. Opens them",
                supporting = range, onClick = { onSlice(StatsSlice.Days(run.startDay, run.endDay)) },
            )
        }
    }
}

@Composable
private fun HoursCard(s: LibraryStats, onSlice: (StatsSlice) -> Unit) {
    val peak = StatsText.peakHour(s.hours)
    val is24h = DateFormat.is24HourFormat(LocalContext.current)
    StatsCard("Time of day") {
        HoursBody(s.hours, onHour = { onSlice(StatsSlice.Hour(it)) }, is24Hour = is24h)
        if (peak != null) {
            val label = StatsText.hourLabel(peak, is24h)
            ValueRow(
                "Busiest hour", label, "Busiest hour, $label, ${SizeFormat.items(s.hours[peak])}. Opens them",
                Modifier.padding(top = Spacing.xs), supporting = SizeFormat.items(s.hours[peak]), onClick = { onSlice(StatsSlice.Hour(peak)) },
            )
        }
        Caption(StatsText.hoursNote(s.hours.sum(), s.totals.count), Modifier.padding(top = Spacing.xs))
    }
}

@Composable
private fun FoldersCard(s: LibraryStats, onSlice: (StatsSlice) -> Unit) {
    val max = s.folders.maxOf { it.bytes }
    StatsCard("Folders") {
        Caption("The biggest by size")
        for (f in s.folders) {
            BarRow(
                label = f.name,
                value = "${SizeFormat.bytes(f.bytes)}, ${SizeFormat.count(f.count)}",
                fraction = StatsText.barFraction(f.bytes, max),
                spoken = "${f.name}, ${CleanupFormat.spokenSize(f.bytes)}, ${SizeFormat.items(f.count)}. Opens them",
                onClick = { onSlice(StatsSlice.Folder(f.key, f.name)) },
            )
        }
    }
}

@Composable
private fun FormatsCard(s: LibraryStats, onSlice: (StatsSlice) -> Unit) {
    val max = s.formats.maxOf { it.count }
    val total = s.totals.count
    // Whole percents that add up to 100, not each rounded alone (core-28).
    val shares = remember(s.formats, total) {
        if (s.formats.sumOf { it.count.toLong() } == total.toLong()) StatsText.percents(s.formats.map { it.count.toLong() }) else s.formats.map { StatsText.percent(it.count, total) }
    }
    StatsCard("Formats") {
        for ((i, f) in s.formats.withIndex()) {
            // "Other" gathers many small ones, so there is no single set of photos behind it.
            val open = if (f.label == StatsCompute.OTHER) null else ({ onSlice(StatsSlice.Format(f.label)) })
            BarRow(
                label = f.label,
                value = "${shares[i]}, ${SizeFormat.count(f.count)}",
                fraction = StatsText.barFraction(f.count, max),
                spoken = "${f.label}, ${shares[i]}, ${SizeFormat.items(f.count)}" + if (open != null) ". Opens them" else "",
                onClick = open,
            )
        }
    }
}

@Composable
private fun CamerasCard(ui: StatsUi, s: LibraryStats) {
    val c = s.cameras
    val live = ui.readingNow && ui.reading.total > 0
    val line = if (live) StatsText.cameraLine(ui.reading.done, ui.reading.total, true) else StatsText.cameraLine(c.read, c.eligible, false)
    val fraction = if (live) ui.reading.fraction else c.read.toFloat() / c.eligible
    StatsCard("Cameras") {
        if (line != null) {
            Caption(line)
            Bar({ fraction }, Modifier.padding(top = Spacing.xs, bottom = Spacing.s))
        }
        if (c.devices.isEmpty() && c.lenses.isEmpty()) {
            Caption(if (line == null) "These photos carry no camera details." else "Camera and lens come from each photo's own details. They stay on this phone.")
        }
        CountRows("Camera", c.devices)
        CountRows("Lens", c.lenses)
    }
}

@Composable
private fun CountRows(title: String, rows: List<NamedCount>) {
    if (rows.isEmpty()) return
    val max = rows.maxOf { it.count }
    Caption(title, Modifier.padding(top = Spacing.s))
    for (r in rows) {
        BarRow(
            label = r.name,
            value = SizeFormat.count(r.count),
            fraction = StatsText.barFraction(r.count, max),
            spoken = "${r.name}, ${SizeFormat.items(r.count)}",
        )
    }
}
