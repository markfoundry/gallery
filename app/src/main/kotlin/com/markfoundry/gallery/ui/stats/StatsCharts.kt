package com.markfoundry.gallery.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.markfoundry.gallery.domain.DayStat
import com.markfoundry.gallery.domain.HeatLevels
import com.markfoundry.gallery.domain.HeatmapGrid
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.StatsHeatmap
import com.markfoundry.gallery.domain.StatsText
import com.markfoundry.gallery.ui.albums.CheckChip
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import java.time.DayOfWeek
import java.time.format.TextStyle as DateTextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/** The hour labels sit this share of a label row below the bars. */
private const val LABEL_GAP = 0.15f

/** Dot radius of each of the five heat levels as a share of a calendar cell: the size says it too, not only the shade. */
private val HEAT_RADIUS = floatArrayOf(0.14f, 0.22f, 0.29f, 0.36f, 0.43f)

/** Shade of each level: the empty day is the track colour, the busy ones the ink at four strengths. */
private val HEAT_ALPHA = floatArrayOf(1f, 0.35f, 0.55f, 0.78f, 1f)

/** What colour the "lit" dots are: the ink in Dot, the primary in Standard. */
@Composable
private fun heatInk(): Color = if (LocalUiStyle.current.isDot) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary

@Composable
private fun heatTrack(): Color = if (LocalUiStyle.current.isDot) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.surfaceContainerHighest

/**
 * The calendar of one year, GitHub style: a dot per day, a column per week, the busier the day the bigger and stronger
 * the dot. Years are chips above it; the grid scrolls sideways at a size a thumb can hit, starting at the last weeks
 * of the current year. Tapping a day with photos calls [onDay]. TalkBack hears the year in one sentence and reaches the
 * busiest day through the Highlights card (a grid of 365 buttons would be noise).
 */
@Composable
internal fun CalendarBody(
    days: List<DayStat>,
    year: Int?,
    onYear: (Int) -> Unit,
    today: Long,
    onDay: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val years = remember(days, today) { StatsHeatmap.yearsOf(days, today) }
    if (years.isEmpty()) {
        Caption("No dates to draw yet. A capture date comes from the camera, the file name or one you set.", modifier)
        return
    }
    val selected = year?.takeIf { it in years } ?: years.first()
    val locale = LocalConfiguration.current.locales[0]
    val first = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val grid = remember(selected, days, first) { StatsHeatmap.of(selected, days, first) }
    val levels = remember(days) { HeatLevels.of(days.map { it.count }) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            for (y in years) CheckChip(y == selected, onClick = { onYear(y) }, label = y.toString())
        }
        Caption(
            if (grid.total == 0) "Nothing in $selected" else "${StatsText.days(grid.activeDays, locale)} with photos in $selected, ${SizeFormat.items(grid.total, locale)}",
        )
        Heatmap(grid, levels, first, today, locale, onDay)
        Legend()
    }
}

@Composable
private fun Heatmap(grid: HeatmapGrid, levels: HeatLevels, first: DayOfWeek, today: Long, locale: Locale, onDay: (Long) -> Unit) {
    val density = LocalDensity.current
    val pitch = Spacing.m
    val pitchPx = with(density) { pitch.toPx() }
    val labelH = Spacing.m + Spacing.xs
    val labelHPx = with(density) { labelH.toPx() }
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.monoIfDot().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val months = grid.monthStarts.map { dotCase(it.month.getDisplayName(DateTextStyle.SHORT, locale)) }
    val ink = heatInk()
    val track = heatTrack()
    val scroll = rememberScrollState()
    var viewport by remember { mutableIntStateOf(0) }
    val summary = "Calendar of ${grid.year}: ${grid.total} items on ${grid.activeDays} days. Tap a day to open its photos."
    // The current year opens on its latest weeks; any other from January.
    LaunchedEffect(grid) {
        snapshotFlow { scroll.maxValue }.collect { max ->
            val week = grid.cellOf(today)?.first
            scroll.scrollTo(if (week == null) 0 else (((week + 1) * pitchPx).toInt() - viewport).coerceIn(0, max))
        }
    }
    Row(Modifier.fillMaxWidth()) {
        WeekdayLabels(first, locale, pitch, labelH)
        Box(Modifier.weight(1f).onSizeChanged { viewport = it.width }.horizontalScroll(scroll)) {
            // The grid keeps its own order whatever the language: week 0 is on the left.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Canvas(
                    Modifier
                        .width(pitch * grid.weeks)
                        .height(labelH + pitch * HeatmapGrid.ROWS)
                        .semantics { contentDescription = summary }
                        .pointerInput(grid, pitchPx, labelHPx) {
                            detectTapGestures { at ->
                                val week = floor(at.x / pitchPx).toInt()
                                val row = floor((at.y - labelHPx) / pitchPx).toInt()
                                val day = grid.dayAt(week, row)
                                if (day != StatsHeatmap.NONE && grid.countAt(week, row) > 0) onDay(day)
                            }
                        },
                ) {
                    months.forEachIndexed { i, name -> drawText(measurer, name, Offset(grid.monthStarts[i].week * pitchPx, 0f), labelStyle, maxLines = 1) }
                    for (w in 0 until grid.weeks) {
                        for (r in 0 until HeatmapGrid.ROWS) {
                            if (grid.dayAt(w, r) == StatsHeatmap.NONE) continue
                            val level = levels.level(grid.countAt(w, r))
                            drawCircle(
                                color = (if (level == 0) track else ink).copy(alpha = HEAT_ALPHA[level]),
                                radius = pitchPx * HEAT_RADIUS[level],
                                center = Offset(w * pitchPx + pitchPx / 2, labelHPx + r * pitchPx + pitchPx / 2),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The weekday letters at the left, for the second, fourth and sixth row, outside the scrolling part. */
@Composable
private fun WeekdayLabels(first: DayOfWeek, locale: Locale, pitch: Dp, top: Dp) {
    Column(Modifier.padding(top = top, end = Spacing.xs)) {
        for (r in 0 until HeatmapGrid.ROWS) {
            Box(Modifier.height(pitch), contentAlignment = Alignment.CenterStart) {
                if (r % 2 == 1) Caption(first.plus(r.toLong()).getDisplayName(DateTextStyle.NARROW, locale))
            }
        }
    }
}

/** "Less" and "More" with the five dots between, so the shades are not a riddle. */
@Composable
private fun Legend() {
    val ink = heatInk()
    val track = heatTrack()
    val cell = Spacing.m
    Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Caption("Less")
        for (level in 0..4) {
            Canvas(Modifier.size(cell)) {
                drawCircle((if (level == 0) track else ink).copy(alpha = HEAT_ALPHA[level]), size.minDimension * HEAT_RADIUS[level], center)
            }
        }
        Caption("More")
    }
}

/**
 * The 24 hours as bars (stacked dots under Dot), the busiest one in full ink and the rest softer. Tapping a bar calls
 * [onHour]; the accessible way to the same photos is the "busiest hour" row under the chart.
 */
@Composable
internal fun HoursBody(hours: List<Int>, onHour: (Int) -> Unit, modifier: Modifier = Modifier, is24Hour: Boolean = true) {
    val peak = StatsText.peakHour(hours)
    val max = hours.maxOrNull() ?: 0
    val ink = heatInk()
    val track = heatTrack()
    val dot = LocalUiStyle.current.isDot
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.monoIfDot().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val height = Spacing.xxl + Spacing.xl
    val labelH = Spacing.m + Spacing.xs
    val spoken = StatsText.peakLine(hours, is24Hour)?.let { "Photos by hour of the day. $it." } ?: "Photos by hour of the day."
    Canvas(
        modifier
            .fillMaxWidth()
            .height(height + labelH)
            .semantics { contentDescription = spoken }
            .pointerInput(hours) {
                detectTapGestures { at ->
                    val hour = floor(at.x / (size.width / 24f)).toInt()
                    if (hour in 0..23 && at.y <= size.height - labelH.toPx() && hours.getOrElse(hour) { 0 } > 0) onHour(hour)
                }
            },
    ) {
        val slot = size.width / 24f
        val chartH = height.toPx()
        for (h in 0 until 24) {
            val fraction = StatsText.barFraction(hours.getOrElse(h) { 0 }, max)
            val color = (if (h == peak) ink else ink.copy(alpha = 0.45f))
            if (dot) drawDotColumn(h, slot, chartH, fraction, color, track) else drawBar(h, slot, chartH, fraction, color)
        }
        for (h in listOf(0, 6, 12, 18)) drawText(measurer, "%02d".format(Locale.ROOT, h), Offset(h * slot, chartH + labelH.toPx() * LABEL_GAP), labelStyle, maxLines = 1)
    }
}

private fun DrawScope.drawBar(hour: Int, slot: Float, chartH: Float, fraction: Float, color: Color) {
    if (fraction <= 0f) return
    val w = slot * 0.62f
    val h = chartH * fraction
    drawRoundRect(color, Offset(hour * slot + (slot - w) / 2, chartH - h), Size(w, h), CornerRadius(w / 2))
}

/** A bar as a column of dots from the bottom; unlit dots of the column are the track. */
private fun DrawScope.drawDotColumn(hour: Int, slot: Float, chartH: Float, fraction: Float, color: Color, track: Color) {
    val dotsHigh = (chartH / slot).toInt().coerceAtLeast(1)
    val lit = if (fraction <= 0f) 0 else ceil(fraction * dotsHigh).toInt().coerceIn(1, dotsHigh)
    val radius = slot * 0.2f
    for (i in 0 until dotsHigh) {
        val cy = chartH - slot * (i + 0.5f)
        drawCircle(if (i < lit) color else track.copy(alpha = 0.5f), radius, Offset(hour * slot + slot / 2, cy))
    }
}
