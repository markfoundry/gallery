package com.markfoundry.gallery.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.domain.DateFilter
import com.markfoundry.gallery.domain.DatePreset
import com.markfoundry.gallery.domain.FolderRef
import com.markfoundry.gallery.domain.SearchFilters
import com.markfoundry.gallery.domain.SizeFilter
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.TagNames
import com.markfoundry.gallery.domain.TagRef
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.ui.albums.CheckChip
import com.markfoundry.gallery.ui.albums.OrganizeSizes
import com.markfoundry.gallery.ui.albums.RollingCount
import com.markfoundry.gallery.ui.components.dot.DatePickerDialog
import com.markfoundry.gallery.ui.components.dot.DateRangePicker
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.FilterChip
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ThisYear = DateFilter.Preset(DatePreset.THIS_YEAR)

/** The rating filters offered: 3 stars or more, 4 or more, and 5. */
private val RATING_CHOICES = listOf(3, 4, 5)
private const val MAX_TAG_CHOICES = 12

/** The live count while it is still being worked out. */
private const val NO_COUNT = -1

/** The filter sheet's button: "Show 214 results", "Show 1 result", "No results" (design 5.22). */
internal fun showResultsLabel(count: Int?): String = when (count) {
    null -> "Show results"
    0 -> "No results"
    1 -> "Show 1 result"
    else -> "Show ${SizeFormat.count(count)} results"
}

/** The sheet's live count for what is asked: with no words and nothing chosen there is no count to show, which is not zero results (core-6). */
internal fun sheetCount(terms: List<Term>, count: (List<Term>) -> Int?): Int? = if (terms.isEmpty()) null else count(terms)

/**
 * Filters (design 5.22): Type, Date (Any, This year, Custom... with the Material date range picker), Folder and Size,
 * "Reset", and "Show {n} results" with a live count. Changes apply only with that button. [count] gives the number
 * of results a draft would have (null while the library is still being read).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(
    initial: SearchFilters,
    folders: List<FolderRef>,
    count: (SearchFilters) -> Int?,
    onApply: (SearchFilters) -> Unit,
    onDismiss: () -> Unit,
    tags: List<TagRef> = emptyList(),
    /** Some photo has stars: "Rated 4+" is worth offering even when no photo has a tag. */
    rated: Boolean = false,
) {
    val state = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(initial) }
    var picking by remember { mutableStateOf(false) }
    val live by produceState<Int?>(null, draft) { value = withContext(Dispatchers.Default) { count(draft) } }

    fun close(then: () -> Unit = {}) {
        scope.launch { state.hide() }.invokeOnCompletion {
            onDismiss()
            then()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (LocalUiStyle.current.isDot) {
                    DotHeading("Filters", Modifier.weight(1f))
                } else {
                    Text("Filters", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
                }
                TextButton(onClick = { draft = SearchFilters() }, enabled = draft.active) { Text(dotCase("Reset")) }
            }
            FilterGroup("Type") {
                for (kind in SearchFilters.typeChips) {
                    Choice(kind.label, kind in draft.kinds) { draft = draft.toggle(kind) }
                }
            }
            FilterGroup("Date") {
                Choice("Any", draft.date == null) { draft = draft.copy(date = null) }
                Choice(ThisYear.label, draft.date == ThisYear) { draft = draft.copy(date = ThisYear) }
                val other = draft.date?.takeIf { it != ThisYear }
                if (other != null) Choice(other.label, true) { picking = true }
                Choice("Custom...", false) { picking = true }
            }
            FilterGroup("Folder") { FolderChoice(draft.folder, folders) { draft = draft.copy(folder = it) } }
            // Tags (12-25): "Rated 4+" and "Has tag" for every photo, then the most used tags (the rest are typed as #tag).
            if (rated || tags.isNotEmpty() || draft.minRating > 0 || draft.tagged) {
                FilterGroup("Rating") {
                    Choice("Any", draft.minRating == 0) { draft = draft.copy(minRating = 0) }
                    for (n in RATING_CHOICES) Choice(Term.MinRating(n).label, draft.minRating == n) { draft = draft.copy(minRating = if (draft.minRating == n) 0 else n) }
                }
            }
            if (tags.isNotEmpty() || draft.tagged) {
                FilterGroup("Tags") {
                    Choice(Term.AnyTag.label, draft.tagged) { draft = draft.copy(tagged = !draft.tagged) }
                    val chosen = draft.tags.map { TagNames.key(it) }.toSet()
                    for (t in tags.take(MAX_TAG_CHOICES)) {
                        Choice("#${t.name}", TagNames.key(t.name) in chosen) {
                            draft = draft.copy(tags = if (TagNames.key(t.name) in chosen) draft.tags.filterNot { TagNames.key(it) == TagNames.key(t.name) } else draft.tags + t.name)
                        }
                    }
                }
            }
            FilterGroup("Size") {
                for (size in SizeFilter.entries) Choice(size.label, draft.fileSize == size) { draft = draft.copy(fileSize = size) }
            }
            Button(
                onClick = { close { onApply(draft) } },
                enabled = live != 0,
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.l).heightIn(min = Spacing.touchTarget).semantics { liveRegion = LiveRegionMode.Polite },
            ) { RollingCount(live ?: NO_COUNT) { Text(dotCase(showResultsLabel(it.takeIf { n -> n != NO_COUNT }))) } }
        }
    }

    if (picking) {
        val range = rememberDateRangePickerState()
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val from = range.selectedStartDateMillis
                        if (from != null) {
                            val to = range.selectedEndDateMillis ?: from
                            // The picker reports UTC midnights.
                            fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                            draft = draft.copy(date = DateFilter.Between(day(from), day(to)))
                        }
                        picking = false
                    },
                    enabled = range.selectedStartDateMillis != null,
                ) { Text(dotCase("Done")) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(dotCase("Cancel")) } },
        ) {
            DateRangePicker(state = range, modifier = Modifier.weight(1f))
        }
    }
}

/** A labelled row of chips. */
@Composable
private fun FilterGroup(title: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(top = Spacing.m)) {
        Text(dotCase(title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { heading() })
        FlowRow(Modifier.padding(top = Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) { content() }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    CheckChip(selected, onClick, label)
}

/** "Any folder" or one folder, from a menu of every visible folder, largest first. */
@Composable
private fun FolderChoice(selected: String?, folders: List<FolderRef>, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val sorted = remember(folders) { folders.sortedByDescending { it.count } }
    val name = selected?.let { key -> folders.firstOrNull { it.key == key }?.name ?: key }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { open = true },
            label = { Text(name ?: dotCase("Any"), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = OrganizeSizes.albumThumb)) },
            trailingIcon = {
                val caret = if (LocalUiStyle.current.isDot) Icons.Outlined.ArrowDropDown else Icons.Filled.ArrowDropDown
                Icon(caret, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize))
            },
            shape = GalleryShape.m,
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Any") }, onClick = { open = false; onPick(null) })
            for (f in sorted) {
                DropdownMenuItem(
                    text = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = { Text(SizeFormat.count(f.count), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { open = false; onPick(f.key) },
                )
            }
        }
    }
}
