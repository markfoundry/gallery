package com.markfoundry.gallery.ui.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.DatePreset
import com.markfoundry.gallery.domain.MediaKind
import com.markfoundry.gallery.domain.SearchFilters
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.ui.albums.CoverImage
import com.markfoundry.gallery.ui.albums.SectionTitle
import com.markfoundry.gallery.ui.albums.SheetRow
import com.markfoundry.gallery.ui.albums.bleedHorizontally
import com.markfoundry.gallery.ui.albums.rememberFullSheetState
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch

internal val ChipKinds = listOf(MediaKind.PHOTO, MediaKind.VIDEO, MediaKind.FAVORITE, MediaKind.SCREENSHOT)
internal val ChipDates = listOf(DatePreset.TODAY, DatePreset.THIS_WEEK, DatePreset.THIS_MONTH, DatePreset.THIS_YEAR)

internal fun MediaKind.icon(): ImageVector = when (this) {
    MediaKind.PHOTO -> Icons.Outlined.Image
    MediaKind.VIDEO -> Icons.Outlined.Videocam
    MediaKind.FAVORITE -> Icons.Outlined.FavoriteBorder
    MediaKind.SCREENSHOT -> Icons.Outlined.Screenshot
    MediaKind.LARGE -> Icons.Outlined.SdStorage
}

/** A full-round search field on a tonal surface. */
@Composable
internal fun SearchField(state: TextFieldState, onSearch: () -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val empty = state.text.isEmpty()
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                if (empty) {
                    Text(
                        "Search photos, folders, dates",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    state = state,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                    onKeyboardAction = {
                        onSearch()
                        focus.clearFocus()
                    },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search" },
                )
            }
            AnimatedVisibility(!empty, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                IconButton(onClick = { state.clearText() }) {
                    Icon(Icons.Filled.Close, contentDescription = "Clear search")
                }
            }
            if (empty) Box(Modifier.size(12.dp))
        }
    }
}

/** Kind chips, date chips and the folder chip, in one scrolling row. */
@Composable
internal fun FilterRow(filters: SearchFilters, folderName: String?, onFilters: (SearchFilters) -> Unit, onPickFolder: () -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(ChipKinds, key = { it.name }) { kind ->
            val on = kind in filters.kinds
            FilterChip(
                selected = on,
                onClick = { onFilters(filters.toggle(kind)) },
                label = { Text(kind.label) },
                leadingIcon = { Icon(if (on) Icons.Filled.Check else kind.icon(), contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
                shape = CircleShape,
            )
        }
        item(key = "div1") { VerticalDivider(Modifier.height(24.dp)) }
        items(ChipDates, key = { it.name }) { preset ->
            FilterChip(
                selected = filters.date == preset,
                onClick = { onFilters(filters.toggle(preset)) },
                label = { Text(preset.label) },
                leadingIcon = if (filters.date == preset) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }
                } else {
                    null
                },
                shape = CircleShape,
            )
        }
        item(key = "div2") { VerticalDivider(Modifier.height(24.dp)) }
        item(key = "folder") {
            FilterChip(
                selected = filters.folder != null,
                onClick = onPickFolder,
                label = { Text(folderName ?: "Folder", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
                trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
                shape = CircleShape,
            )
        }
    }
}

/** "Videos · December · 2025 · “goa”": how the typed words were understood. */
@Composable
internal fun UnderstoodLine(terms: List<Term>) {
    Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
        Text(
            terms.joinToString(" · ") { it.label },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = "Searching for " + terms.joinToString(", ") { it.label } },
        )
    }
}

/** What to show before anything is typed: recent searches and what exists in the library. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Suggestions(
    recent: List<String>,
    folders: List<Album>,
    years: List<Pair<Int, Int>>,
    months: List<Triple<Int, Int, Int>>,
    onQuery: (String) -> Unit,
    onFolder: (String) -> Unit,
    onClearRecent: () -> Unit,
) {
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (recent.isNotEmpty()) {
            item(key = "recent") {
                Section("Recent", trailing = { TextButton(onClick = onClearRecent) { Text("Clear") } }) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (q in recent) {
                            AssistChip(
                                onClick = { onQuery(q) },
                                label = { Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = { Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                                shape = CircleShape,
                            )
                        }
                    }
                }
            }
        }
        if (folders.isNotEmpty()) {
            item(key = "folders") {
                Section("Folders") {
                    LazyRow(
                        modifier = Modifier.bleedHorizontally(16.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(folders, key = { it.key }) { album -> FolderSuggestion(album) { onFolder(album.key) } }
                    }
                }
            }
        }
        if (years.isNotEmpty()) {
            item(key = "years") {
                Section("Years") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((year, count) in years) CountChip(year.toString(), count) { onQuery(year.toString()) }
                    }
                }
            }
        }
        if (months.isNotEmpty()) {
            item(key = "months") {
                Section("Months") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((year, month, count) in months) {
                            val name = Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                            CountChip("$name $year", count) { onQuery("${name.lowercase(Locale.ROOT)} $year") }
                        }
                    }
                }
            }
        }
        item(key = "try") {
            Section("Try") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val year = years.firstOrNull()?.first
                    for (q in listOfNotNull("videos", "last month", "large", "screenshots this year", year?.let { "favorites $it" })) {
                        AssistChip(
                            onClick = { onQuery(q) },
                            label = { Text(q) },
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                            shape = CircleShape,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, trailing: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column {
        SectionTitle(title, trailing = trailing)
        content()
    }
}

@Composable
private fun CountChip(label: String, count: Int, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        label = {
            Text(label)
            Text(
                "  ${"%,d".format(count)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
        },
        shape = CircleShape,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = "$label, ${SizeFormat.items(count)}" },
    )
}

@Composable
private fun FolderSuggestion(album: Album, onClick: () -> Unit) {
    Column(
        Modifier
            .width(92.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Folder ${album.name}, ${SizeFormat.items(album.count)}" },
    ) {
        Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            CoverImage(album.cover, 280, RoundedCornerShape(20.dp), Modifier.size(92.dp))
        }
        Text(
            album.name,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
        Text(
            "%,d".format(album.count),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** Pick one folder to search in, or any. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderPickerSheet(folders: List<Album>, selected: String?, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    val state = rememberFullSheetState()
    val scope = rememberCoroutineScope()
    fun pick(key: String?) {
        onPick(key)
        scope.launch { state.hide() }.invokeOnCompletion { onDismiss() }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Text("Search in folder", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "any") {
                SheetRow(
                    headline = "Any folder",
                    onClick = { pick(null) },
                    leading = {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailing = if (selected == null) {
                        { Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                )
            }
            items(folders, key = { it.key }) { album ->
                SheetRow(
                    headline = album.name,
                    supporting = SizeFormat.items(album.count),
                    onClick = { pick(album.key) },
                    leading = { CoverImage(album.cover, 192, RoundedCornerShape(12.dp), Modifier.size(48.dp)) },
                    trailing = if (selected == album.key) {
                        { Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}
