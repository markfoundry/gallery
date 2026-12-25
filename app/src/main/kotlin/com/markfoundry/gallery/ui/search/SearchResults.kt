package com.markfoundry.gallery.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.SearchFilters
import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.albums.RollingCount
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.fadeInOnChange
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.dot.AssistChip
import com.markfoundry.gallery.ui.components.dot.DotCounter
import com.markfoundry.gallery.ui.components.dot.DotGap
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.InputChip
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.openInGridOrder
import com.markfoundry.gallery.ui.components.SelectionState
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.tabular

/** The no-results sentence of design 5.22 and 5.46, word for word: what search looks at, and what it does not. */
const val SEARCH_SCOPE_TEXT = "Search looks at file names, folders, places, dates and people's names. It does not recognise what is in a photo."

/** The title of the no-results state: with the query in quotes, or plain when only filters were chosen. */
internal fun noResultsTitle(query: String): String = if (query.isBlank()) "No results" else "No results for \"${query.trim()}\""

/** Result grids are grouped by month (design 5.22); newest or oldest first follow the chosen order, largest has no headers. */
internal fun resultGridSettings(settings: AppSettings, order: SearchOrder): AppSettings =
    settings.copy(sortKey = SortKey.TAKEN, sortDescending = order != SearchOrder.OLDEST, grouping = Granularity.MONTH)

/** The active filters as removable input chips, then "Filter" for the sheet (design 5.22). */
@Composable
internal fun ActiveFilterRow(filters: SearchFilters, names: Map<String, String>, onFilters: (SearchFilters) -> Unit, onMore: () -> Unit) {
    val chips = remember(filters, names) { filters.chips { names[it] ?: it } }
    LazyRow(
        contentPadding = PaddingValues(horizontal = Spacing.screenMargin, vertical = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(chips, key = { it.key }) { chip ->
            InputChip(
                selected = true,
                onClick = { onFilters(chip.without) },
                label = { Text(dotCase(chip.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(InputChipDefaults.IconSize)) },
                shape = GalleryShape.m,
                modifier = itemMotion().semantics { contentDescription = "${chip.description}, remove" },
            )
        }
        item(key = "more") {
            AssistChip(
                onClick = onMore,
                label = { Text(dotCase("Filter")) },
                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                shape = GalleryShape.m,
                modifier = itemMotion(),
            )
        }
    }
}

/**
 * Results (design 5.22): "{n} results" (it rolls, and TalkBack hears it) with the order, then the grid grouped by month
 * with the fast scroller. No spinner: the previous results stay until the new ones are ready. Scrolling hides the
 * keyboard.
 */
@Composable
internal fun Results(
    results: List<MediaItem>?,
    query: String,
    filtersActive: Boolean,
    order: SearchOrder,
    onOrder: (SearchOrder) -> Unit,
    settings: AppSettings,
    selection: SelectionState,
    grid: LazyGridState,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onClearFilters: () -> Unit,
    requestKey: String = "",
    smart: Boolean = false,
    bestMatch: Boolean = false,
    onBestMatch: () -> Unit = {},
    smartUsable: Boolean = false,
    // Live Text: photos whose text matched (below the grid, or alone), and whether text in photos is searched at all.
    textMatches: List<TextMatch> = emptyList(),
    textSearch: Boolean = false,
    onOpenText: (List<MediaItem>, Int) -> Unit = { _, _ -> },
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val hideKeyboard = remember(keyboard) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y != 0f) keyboard?.hide()
                return Offset.Zero
            }
        }
    }
    val list = results ?: return
    Column(Modifier.fillMaxSize().nestedScroll(hideKeyboard)) {
        if (list.isEmpty() && textMatches.isEmpty()) {
            EmptyState(
                Icons.Outlined.SearchOff,
                if (smart) SmartInSearch.noResultsTitle(query) else noResultsTitle(query),
                Modifier.appear(),
                body = when {
                    smart -> SmartInSearch.noResultsBody(query)
                    else -> LiveTextInSearch.scope(textSearch, smartUsable)
                },
                actionLabel = if (filtersActive) "Clear filters" else null,
                onAction = if (filtersActive) onClearFilters else null,
            )
        } else if (list.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(start = Spacing.screenMargin + Spacing.xs, end = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    ResultCount(list.size)
                    // Smart search found these by what they show, so say so: none of them need be named like the query.
                    if (smart) Text(SmartInSearch.rowLabel(query), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OrderButton(order, onOrder, bestMatch = if (smart) bestMatch else null, onBestMatch = onBestMatch)
            }
            // A new query, filter or order brings its results in with a fade instead of a cut.
            Box(Modifier.weight(1f).fadeInOnChange(requestKey)) {
                MediaGrid(
                    items = list,
                    settings = resultGridSettings(settings, order),
                    onOpen = { openInGridOrder(list, it, settings.gridDirection, onOpen) },
                    selection = selection,
                    state = grid,
                    contentPadding = PaddingValues(bottom = if (textMatches.isEmpty()) barClearance() + Spacing.m else Spacing.m),
                    grouped = !(smart && bestMatch) && order != SearchOrder.LARGEST,
                    fastScroll = settings.fastScroller,
                    direction = settings.gridDirection,
                    // A new query, filter or order starts at the start edge (the newest end for bottom to top).
                    startKey = requestKey,
                )
            }
        }
        // Live Text: under the grid it takes the lower part, with nothing above it it takes the screen.
        if (textMatches.isNotEmpty()) {
            TextMatchesPanel(
                textMatches,
                onOpen = onOpenText,
                bottomPadding = barClearance() + Spacing.m,
                modifier = Modifier.weight(if (list.isEmpty()) 1f else TEXT_PANEL_WEIGHT),
            )
        }
    }
}

/** With photos above it, the text panel gets this share of the grid's height. */
private const val TEXT_PANEL_WEIGHT = 0.6f

@Composable
private fun ResultCount(n: Int, modifier: Modifier = Modifier) {
    val label = if (n == 1) "1 result" else "${SizeFormat.count(n)} results"
    if (LocalUiStyle.current.isDot) {
        // Dot: the number in dot digits (it swaps column by column), then a mono unit. One spoken, polite line.
        Row(modifier.clearAndSetSemantics { liveRegion = LiveRegionMode.Polite; contentDescription = label }, verticalAlignment = Alignment.CenterVertically) {
            DotCounter(SizeFormat.count(n), DotType.small, spoken = label, fallback = MaterialTheme.typography.bodyMedium)
            Text(
                if (n == 1) "RESULT" else "RESULTS",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = DotGap),
            )
        }
        return
    }
    RollingCount(n, modifier.semantics { liveRegion = LiveRegionMode.Polite; contentDescription = label }) { count ->
        Text(
            if (count == 1) "1 result" else "${SizeFormat.count(count)} results",
            style = MaterialTheme.typography.bodyMedium.tabular,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The order menu; Smart search results ([bestMatch] not null) also offer "Best match", their own order. */
@Composable
private fun OrderButton(order: SearchOrder, onOrder: (SearchOrder) -> Unit, bestMatch: Boolean? = null, onBestMatch: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    val label = if (bestMatch == true) BEST_MATCH else order.label
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Order, $label" }) { Text(dotCase(label)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (bestMatch != null) OrderItem(BEST_MATCH, bestMatch) {
                open = false
                onBestMatch()
            }
            for (o in SearchOrder.entries) {
                OrderItem(o.label, o == order && bestMatch != true) {
                    open = false
                    onOrder(o)
                }
            }
        }
    }
}

private const val BEST_MATCH = "Best match"

@Composable
private fun OrderItem(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = {
            if (selected) {
                Icon(if (LocalUiStyle.current.isDot) Icons.Outlined.Check else Icons.Filled.Check, contentDescription = "Selected")
            } else {
                Box(Modifier.size(Spacing.icon))
            }
        },
        onClick = onClick,
    )
}
