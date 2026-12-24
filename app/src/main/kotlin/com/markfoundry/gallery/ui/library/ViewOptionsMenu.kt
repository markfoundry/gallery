package com.markfoundry.gallery.ui.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CalendarViewDay
import androidx.compose.material.icons.rounded.CalendarViewMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.EditCalendar
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.North
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.South
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey

private enum class Page { MAIN, SORT, GROUP, COLUMNS }

internal fun SortKey.label(): String = when (this) {
    SortKey.TAKEN -> "Date taken"
    SortKey.ADDED -> "Date added"
    SortKey.MODIFIED -> "Date modified"
    SortKey.NAME -> "Name"
    SortKey.SIZE -> "Size"
}

private fun SortKey.icon(): ImageVector = when (this) {
    SortKey.TAKEN -> Icons.Rounded.PhotoCamera
    SortKey.ADDED -> Icons.Rounded.CalendarMonth
    SortKey.MODIFIED -> Icons.Rounded.EditCalendar
    SortKey.NAME -> Icons.Rounded.SortByAlpha
    SortKey.SIZE -> Icons.Rounded.DataUsage
}

/** Order labels that read naturally for the key: dates newest/oldest, names A to Z, sizes largest/smallest. */
internal fun orderLabel(key: SortKey, descending: Boolean): String = when (key) {
    SortKey.NAME -> if (descending) "Z to A" else "A to Z"
    SortKey.SIZE -> if (descending) "Largest first" else "Smallest first"
    else -> if (descending) "Newest first" else "Oldest first"
}

internal fun Granularity.label(): String = when (this) {
    Granularity.DAY -> "Day"
    Granularity.MONTH -> "Month"
    Granularity.YEAR -> "Year"
}

private fun Granularity.icon(): ImageVector = when (this) {
    Granularity.DAY -> Icons.Rounded.CalendarViewDay
    Granularity.MONTH -> Icons.Rounded.CalendarViewMonth
    Granularity.YEAR -> Icons.Rounded.DateRange
}

/**
 * The Photos overflow: Sort by, Group by, Columns and Hide screenshots. Sub-pages slide in place inside
 * the same menu; every choice applies at once so the grid behind it animates to the new layout.
 * [onOrderChanged] runs before a sort change is saved (the tab uses it to jump back to the top).
 */
@Composable
internal fun ViewOptionsButton(
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    landscape: Boolean,
    onOrderChanged: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.MAIN) }
    Box {
        IconButton(onClick = {
            page = Page.MAIN
            open = true
        }) { Icon(Icons.Rounded.MoreVert, contentDescription = "View options") }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(20.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            AnimatedContent(
                targetState = page,
                transitionSpec = {
                    val forward = targetState != Page.MAIN
                    (slideInHorizontally(tween(220)) { if (forward) it / 3 else -it / 3 } + fadeIn(tween(180)))
                        .togetherWith(slideOutHorizontally(tween(200)) { if (forward) -it / 3 else it / 3 } + fadeOut(tween(120)))
                        .using(SizeTransform(clip = true))
                },
                label = "viewOptionsPage",
            ) { p ->
                Column(Modifier.width(288.dp)) {
                    when (p) {
                        Page.MAIN -> MainPage(settings, landscape, onSettings, onPage = { page = it })
                        Page.SORT -> SortPage(settings, onBack = { page = Page.MAIN }) { change ->
                            onOrderChanged()
                            onSettings(change)
                        }
                        Page.GROUP -> GroupPage(settings, onBack = { page = Page.MAIN }, onSettings = onSettings)
                        Page.COLUMNS -> ColumnsPage(settings, landscape, onBack = { page = Page.MAIN }, onSettings = onSettings)
                    }
                }
            }
        }
    }
}

@Composable
private fun MainPage(
    settings: AppSettings,
    landscape: Boolean,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    onPage: (Page) -> Unit,
) {
    val datedSort = Grouping.dateOf(settings.sortKey) != null
    val columns = if (landscape) settings.columnsLandscape else settings.columnsPortrait
    NavItem("Sort by", "${settings.sortKey.label()}, ${orderLabel(settings.sortKey, settings.sortDescending).lowercase()}", Icons.AutoMirrored.Rounded.Sort) {
        onPage(Page.SORT)
    }
    NavItem(
        title = "Group by",
        summary = if (datedSort) settings.grouping.label() else "Only when sorted by a date",
        icon = Icons.Rounded.ViewAgenda,
        enabled = datedSort,
    ) { onPage(Page.GROUP) }
    NavItem("Columns", "$columns across", Icons.Rounded.GridView) { onPage(Page.COLUMNS) }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    DropdownMenuItem(
        text = { Text("Hide screenshots") },
        leadingIcon = { Icon(Icons.Rounded.Screenshot, contentDescription = null) },
        trailingIcon = { Switch(checked = settings.hideScreenshots, onCheckedChange = null) },
        onClick = { onSettings { it.copy(hideScreenshots = !it.hideScreenshots) } },
    )
}

@Composable
private fun NavItem(title: String, summary: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(title)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        leadingIcon = { Icon(icon, contentDescription = null) },
        trailingIcon = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun PageTitle(title: String, onBack: () -> Unit) {
    DropdownMenuItem(
        text = { Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) },
        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") },
        onClick = onBack,
    )
    HorizontalDivider(Modifier.padding(bottom = 4.dp))
}

@Composable
private fun Choice(text: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, fontWeight = if (selected) FontWeight.SemiBold else null) },
        leadingIcon = {
            Icon(icon, contentDescription = null, tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingIcon = { if (selected) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary) },
        onClick = onClick,
    )
}

@Composable
private fun SortPage(settings: AppSettings, onBack: () -> Unit, onChange: ((AppSettings) -> AppSettings) -> Unit) {
    PageTitle("Sort by", onBack)
    for (key in SortKey.entries) {
        Choice(key.label(), key.icon(), settings.sortKey == key) {
            if (settings.sortKey != key) onChange { it.copy(sortKey = key) }
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    for (descending in listOf(true, false)) {
        Choice(orderLabel(settings.sortKey, descending), if (descending) Icons.Rounded.South else Icons.Rounded.North, settings.sortDescending == descending) {
            if (settings.sortDescending != descending) onChange { it.copy(sortDescending = descending) }
        }
    }
}

@Composable
private fun GroupPage(settings: AppSettings, onBack: () -> Unit, onSettings: ((AppSettings) -> AppSettings) -> Unit) {
    PageTitle("Group by", onBack)
    for (g in Granularity.entries) {
        Choice(g.label(), g.icon(), settings.grouping == g) {
            if (settings.grouping != g) onSettings { it.copy(grouping = g) }
        }
    }
}

@Composable
private fun ColumnsPage(
    settings: AppSettings,
    landscape: Boolean,
    onBack: () -> Unit,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
) {
    val columns = if (landscape) settings.columnsLandscape else settings.columnsPortrait
    fun set(n: Int) = onSettings {
        val c = n.coerceIn(AppSettings.MIN_COLUMNS, AppSettings.MAX_COLUMNS)
        if (landscape) it.copy(columnsLandscape = c) else it.copy(columnsPortrait = c)
    }
    PageTitle(if (landscape) "Columns in landscape" else "Columns", onBack)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        FilledTonalIconButton(onClick = { set(columns - 1) }, enabled = columns > AppSettings.MIN_COLUMNS) {
            Icon(Icons.Rounded.Remove, contentDescription = "Fewer columns")
        }
        AnimatedContent(
            targetState = columns,
            transitionSpec = {
                val up = targetState > initialState
                (slideInHorizontally(tween(180)) { if (up) it else -it } + fadeIn(tween(180)))
                    .togetherWith(slideOutHorizontally(tween(150)) { if (up) -it else it } + fadeOut(tween(120)))
            },
            label = "columns",
        ) { n ->
            Text("$n", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.width(56.dp))
        }
        FilledTonalIconButton(onClick = { set(columns + 1) }, enabled = columns < AppSettings.MAX_COLUMNS) {
            Icon(Icons.Rounded.Add, contentDescription = "More columns")
        }
    }
    Text(
        text = if (settings.pinchToZoomColumns) "Tip: pinch the grid to change this too." else "Turn on pinch to zoom in Settings to change this with two fingers.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
    )
}
