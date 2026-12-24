package com.markfoundry.gallery.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.DatePreset
import com.markfoundry.gallery.domain.MediaKind
import com.markfoundry.gallery.domain.QueryParser
import com.markfoundry.gallery.domain.Search
import com.markfoundry.gallery.domain.SearchFilters
import com.markfoundry.gallery.domain.SearchHistory
import com.markfoundry.gallery.domain.SearchIndex
import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.EmptyState
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionBar
import com.markfoundry.gallery.ui.components.SelectionState
import com.markfoundry.gallery.ui.components.SettingsButton
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.theme.Spacing
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Typing pauses this long before a search runs; chips apply at once. */
private const val DEBOUNCE_MS = 180L

private val FiltersSaver = listSaver<SearchFilters, String>(
    save = { listOf(it.kinds.joinToString(",") { k -> k.name }, it.date?.name.orEmpty(), it.folder.orEmpty()) },
    restore = { saved ->
        SearchFilters(
            kinds = saved[0].split(',').mapNotNull { n -> MediaKind.entries.firstOrNull { it.name == n } }.toSet(),
            date = DatePreset.entries.firstOrNull { it.name == saved[1] },
            folder = saved[2].ifEmpty { null },
        )
    },
)

/**
 * Instant search over names, folders, dates and kinds. Empty: suggestions from the library and recent
 * searches. The query, chips and sort survive opening a result and coming back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
) {
    val context = LocalContext.current
    val history = remember(context) { OrganizeStores.recentSearches(context) }
    val recent by history.flow.collectAsStateWithLifecycle()
    val albumStore = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by albumStore.flow.collectAsStateWithLifecycle()
    val all by vm.items.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    // Hidden folders are left out of the suggestions and the folder picker, not out of the results.
    val folders = remember(albums, prefs) { Albums.arrange(albums, prefs).visible }
    val names = remember(albums) { albums.associate { it.key to it.name } }

    val query = rememberTextFieldState()
    var filters by rememberSaveable(stateSaver = FiltersSaver) { mutableStateOf(SearchFilters()) }
    var orderName by rememberSaveable { mutableStateOf(SearchOrder.NEWEST.name) }
    val order = SearchOrder.valueOf(orderName)
    var pickFolder by remember { mutableStateOf(false) }

    val zone = remember { ZoneId.systemDefault() }
    val index by produceState<SearchIndex?>(null, all) {
        value = withContext(Dispatchers.Default) { SearchIndex.build(all.orEmpty(), zone) }
    }
    val years = remember(index) { index?.years().orEmpty() }
    val months = remember(index) { index?.months(limit = 8).orEmpty() }
    val parsed = remember(query.text) { QueryParser.parse(query.text.toString()) }
    val hasWords = parsed.any { it is Term.Word }
    val hasQuery = query.text.isNotBlank() || filters.active
    var results by remember { mutableStateOf<List<MediaItem>?>(null) }

    LaunchedEffect(index) {
        val idx = index ?: return@LaunchedEffect
        var lastText: String? = null
        snapshotFlow { Triple(query.text.toString(), filters, orderName) }.collectLatest { (text, f, o) ->
            if (lastText != null && text != lastText) delay(DEBOUNCE_MS)
            lastText = text
            val terms = QueryParser.parse(text) + f.terms { names[it] ?: it }
            results = withContext(Dispatchers.Default) { Search.run(idx, terms, SearchOrder.valueOf(o), zone = zone) }
        }
    }

    val selection = rememberSelectionState()
    val gridState = rememberLazyGridState()
    // A new search starts at the top with nothing selected; coming back from the viewer keeps both.
    var lastRequest by rememberSaveable { mutableStateOf("") }
    val request = "${query.text.trim()}|$filters|$orderName"
    LaunchedEffect(request) {
        if (request != lastRequest) {
            lastRequest = request
            selection.clear()
            gridState.scrollToItem(0)
        }
    }

    fun saveQuery() {
        if (query.text.isNotBlank()) history.update { SearchHistory.add(it, query.text.toString()) }
    }

    fun setQuery(text: String) = query.setTextAndPlaceCursorAtEnd(text)

    fun clearAll() {
        query.clearText()
        filters = SearchFilters()
    }

    BackHandler(enabled = hasQuery && !selection.active) { clearAll() }
    BackHandler(enabled = selection.active) { selection.clear() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            val shown = results.orEmpty()
            if (selection.active) {
                SelectionBar(selection, shown, settings, actions)
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(top = 8.dp, bottom = 8.dp),
                ) {
                    Row(Modifier.padding(start = Spacing.m, end = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                        SearchField(query, onSearch = ::saveQuery, modifier = Modifier.weight(1f))
                        SettingsButton()
                    }
                    Spacer(Modifier.padding(top = 12.dp))
                    FilterRow(filters, filters.folder?.let { names[it] ?: it }, { filters = it }, onPickFolder = { pickFolder = true })
                    AnimatedVisibility(
                        visible = parsed.any { it !is Term.Word },
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        Box(Modifier.padding(top = 10.dp)) { UnderstoodLine(parsed) }
                    }
                }
            }
        },
    ) { padding ->
        AnimatedContent(
            targetState = hasQuery,
            transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            label = "search-body",
        ) { searching ->
            when {
                all.orEmpty().isEmpty() -> EmptyState(
                    Icons.Outlined.PhotoLibrary,
                    "Nothing to search yet",
                    "Photos and videos you take or save will show up here.",
                )
                !searching -> Suggestions(
                    recent = recent,
                    folders = folders.take(12),
                    years = years,
                    months = months,
                    onQuery = ::setQuery,
                    onFolder = { filters = filters.copy(folder = it) },
                    onClearRecent = { history.update { emptyList() } },
                )
                else -> Results(
                    results = results,
                    order = order,
                    showOrder = hasWords,
                    onOrder = { orderName = it.name },
                    settings = settings,
                    selection = selection,
                    gridState = gridState,
                    onOpen = { list, i ->
                        saveQuery()
                        onOpen(list, i)
                    },
                    onClear = ::clearAll,
                )
            }
        }
    }

    if (pickFolder) {
        FolderPickerSheet(
            folders = folders,
            selected = filters.folder,
            onPick = { filters = filters.copy(folder = it) },
            onDismiss = { pickFolder = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Results(
    results: List<MediaItem>?,
    order: SearchOrder,
    showOrder: Boolean,
    onOrder: (SearchOrder) -> Unit,
    settings: AppSettings,
    selection: SelectionState,
    gridState: LazyGridState,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onClear: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (val n = results?.size) {
                    null -> "Searching…"
                    1 -> "1 result"
                    else -> "${"%,d".format(n)} results"
                },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            AnimatedVisibility(showOrder, enter = fadeIn(), exit = fadeOut()) {
                SingleChoiceSegmentedButtonRow {
                    SearchOrder.entries.forEachIndexed { i, option ->
                        SegmentedButton(
                            selected = order == option,
                            onClick = { onOrder(option) },
                            shape = SegmentedButtonDefaults.itemShape(i, SearchOrder.entries.size),
                            icon = {},
                            label = { Text(option.label, maxLines = 1) },
                        )
                    }
                }
            }
        }
        val list = results
        if (list != null && list.isEmpty()) {
            EmptyState(
                Icons.Outlined.SearchOff,
                "No matches",
                "Try fewer words, another date, or fewer filters.",
                actionLabel = "Clear search",
                onAction = onClear,
            )
        } else if (list != null) {
            MediaGrid(
                items = list,
                settings = settings,
                onOpen = { onOpen(list, it) },
                modifier = Modifier.weight(1f),
                selection = selection,
                state = gridState,
                contentPadding = PaddingValues(bottom = 8.dp),
                // Date headers only fit the newest-first order.
                grouped = order == SearchOrder.NEWEST || !showOrder,
            )
        }
    }
}
