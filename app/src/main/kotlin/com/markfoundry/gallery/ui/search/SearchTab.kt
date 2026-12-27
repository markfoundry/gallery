package com.markfoundry.gallery.ui.search

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.FolderRef
import com.markfoundry.gallery.domain.QueryParser
import com.markfoundry.gallery.domain.Search
import com.markfoundry.gallery.domain.SearchFilters
import com.markfoundry.gallery.domain.SearchHistory
import com.markfoundry.gallery.domain.SearchIndex
import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.domain.SearchPrefs
import com.markfoundry.gallery.domain.TagRef
import com.markfoundry.gallery.domain.TagRefs
import com.markfoundry.gallery.domain.Suggestion
import com.markfoundry.gallery.domain.Suggestions
import com.markfoundry.gallery.ml.ocr.LiveTextRuntime
import com.markfoundry.gallery.ml.smart.SmartQuery
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.albums.LocalAlbumHub
import com.markfoundry.gallery.ui.albums.OrganizeSizes
import com.markfoundry.gallery.ui.albums.SelectionActionsHost
import com.markfoundry.gallery.ui.components.SelectionTopBar
import com.markfoundry.gallery.ui.albums.aboveBar
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.albums.rememberPeopleOn
import com.markfoundry.gallery.ui.components.OnTabReselected
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.scrollToStart
import com.markfoundry.gallery.ui.components.SettingsButton
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.people.PeopleInSearch
import com.markfoundry.gallery.ui.people.PeopleSearch
import com.markfoundry.gallery.ui.people.PeopleSearchRow
import com.markfoundry.gallery.ui.people.personRoute
import com.markfoundry.gallery.ui.people.photosOfPeople
import com.markfoundry.gallery.ui.people.rememberVisiblePeople
import com.markfoundry.gallery.ui.settings.LiveTextSync
import com.markfoundry.gallery.ui.settings.SmartSearchSync
import com.markfoundry.gallery.ui.settings.rememberLiveTextUi
import com.markfoundry.gallery.ui.tags.rememberTagLibrary
import com.markfoundry.gallery.ui.settings.rememberSmartLibrary
import com.markfoundry.gallery.ui.settings.rememberSmartUi
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Search tab shows: suggestions before anything is asked, a suggestion list while typing, or results. */
internal enum class SearchMode { START, TYPING, RESULTS }

/**
 * START with nothing asked; TYPING while the field has focus and text that has not been run yet; RESULTS otherwise
 * (a run query, or chosen filters). Pure, so the rules are testable.
 */
internal fun searchMode(text: String, submitted: String?, focused: Boolean, filtersActive: Boolean): SearchMode {
    val t = text.trim()
    return when {
        t.isEmpty() && !filtersActive -> SearchMode.START
        focused && t.isNotEmpty() && t != submitted -> SearchMode.TYPING
        else -> SearchMode.RESULTS
    }
}

/** The Search screen's own file (the People card), next to the other organize files. */
internal object SearchStores {
    @Volatile private var prefs: JsonFileState<SearchPrefs>? = null

    fun prefs(context: Context): JsonFileState<SearchPrefs> = prefs ?: synchronized(this) {
        prefs ?: JsonFileState(File(context.applicationContext.filesDir, "search_prefs.json"), SearchPrefs::fromJson, SearchPrefs::toJson)
            .also { prefs = it }
    }
}

private val FiltersSaver = Saver<SearchFilters, String>(save = { it.encode() }, restore = { SearchFilters.decode(it) })

/**
 * Search (design 5.21 and 5.22). Before typing: type chips, recent searches, the People card, dates and folders. While
 * typing: up to six suggestions (folders, dates, file names) per keystroke. Then results grouped by month with the
 * active filters as removable chips, the count and the order. Hidden albums, Trash and the Vault never appear. The
 * query and filters survive opening a result. [onOpenRoute] opens People's setup.
 */
@Composable
fun SearchTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onOpenRoute: (route: String) -> Unit = {},
) {
    val context = LocalContext.current
    val history = remember(context) { OrganizeStores.recentSearches(context) }
    val recentAll by history.flow.collectAsStateWithLifecycle()
    val recent = if (settings.saveRecentSearches) recentAll else emptyList()
    val searchPrefs = remember(context) { SearchStores.prefs(context) }
    val prefsNow by searchPrefs.flow.collectAsStateWithLifecycle()
    val albumStore = remember(context) { OrganizeStores.albumPrefs(context) }
    val albumPrefs by albumStore.flow.collectAsStateWithLifecycle()
    val allState = vm.items.collectAsStateWithLifecycle()
    val all by allState
    val albums by vm.albums.collectAsStateWithLifecycle()
    // albums3: albums the user made are found by name and work as the folder filter (hidden ones are not searched).
    val mine = LocalAlbumHub.current?.mine.orEmpty()
    val shownAlbums = remember(albums, mine, albumPrefs) { Albums.arrange(albums + mine, albumPrefs).visible }
    val ownShown = remember(shownAlbums) { shownAlbums.filter { it.virtual } }
    val folders = remember(shownAlbums, albumPrefs) {
        shownAlbums.map { FolderRef(it.key, albumPrefs.nameOf(it), it.count) }
    }
    val names = remember(folders) { folders.associate { it.key to it.name } }
    val peopleOn = rememberPeopleOn()
    // People (people3): who can be found by name; empty while People is off.
    val people = rememberVisiblePeople()
    // Smart search (ml/smart): photos found by what they show, once it is on and its model files are in. Opening Search
    // also keeps its index up with new photos.
    val smartLibrary = rememberSmartLibrary(vm)
    val smartUi = rememberSmartUi(smartLibrary.takeIf { settings.smartSearchEnabled })
    SmartSearchSync(settings, smartUi)
    val smartUsable = settings.smartSearchEnabled && smartUi.ready
    val smart = remember(context) { SmartRuntime.get(context) }
    // Live Text: the text found in photos is searched too, and opening Search keeps its index up with new photos.
    val textSearch = LiveTextInSearch.on(settings)
    val liveText = remember(context) { LiveTextRuntime.get(context) }
    LiveTextSync(settings, rememberLiveTextUi(smartLibrary.takeIf { textSearch }))
    val textVersion by liveText.version.collectAsStateWithLifecycle()
    LaunchedEffect(textSearch) { if (textSearch) liveText.warm() }

    // Tags (12-25): the user's tags and ratings, laid over the index so #tag, tag chips and ratings search with everything else.
    val tagLibrary = rememberTagLibrary()
    // Hidden albums are not searched at all (design 5.22).
    val index by produceState<SearchIndex?>(null, all, albumPrefs.hidden, ownShown, tagLibrary) {
        value = withContext(Dispatchers.Default) { SearchIndex.build(Albums.visibleItems(all.orEmpty(), albumPrefs.hidden), albums = ownShown, tags = tagLibrary) }
    }
    val tagRefs by produceState(emptyList<TagRef>(), tagLibrary, index) {
        val idx = index ?: return@produceState
        value = withContext(Dispatchers.Default) { TagRefs.of(tagLibrary, idx.items) }
    }

    val query = rememberTextFieldState()
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    var filters by rememberSaveable(stateSaver = FiltersSaver) { mutableStateOf(SearchFilters()) }
    var orderName by rememberSaveable { mutableStateOf(SearchOrder.NEWEST.name) }
    val order = SearchOrder.valueOf(orderName)
    var focused by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(false) }
    var startShown by rememberSaveable { mutableStateOf(false) }
    // "Photos that look like ..." was chosen for the submitted text; its results start best first.
    var smartChosen by rememberSaveable { mutableStateOf(false) }
    var bestMatch by rememberSaveable { mutableStateOf(true) }
    val text = query.text.toString()
    val mode = searchMode(text, submitted, focused, filters.active)

    val focus = LocalFocusManager.current
    val motion = LocalMotion.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val start = rememberLazyListState()
    val undo = rememberTrashUndo(snackbar, actions, allState)

    val terms = remember(text, filters, names) { QueryParser.parse(text) + filters.terms { names[it] ?: it } }
    // People (people3): a person's name finds their photos too (design 5.22).
    val namedPhotos by produceState(emptySet<Long>(), text.trim(), people, mode == SearchMode.RESULTS) {
        val q = text.trim()
        value = if (mode == SearchMode.RESULTS && q.isNotEmpty()) photosOfPeople(context, PeopleSearch.matches(q, people, max = Int.MAX_VALUE).map { it.id }) else emptySet()
    }
    val smartOffered = SmartInSearch.offered(smartUsable, text)
    val found by produceState<Found?>(null, index, terms, order, mode == SearchMode.RESULTS, namedPhotos, smartOffered, smartChosen, bestMatch) {
        val idx = index ?: return@produceState
        if (mode != SearchMode.RESULTS) return@produceState
        val normal = withContext(Dispatchers.Default) { PeopleInSearch.run(idx, terms, order, namedPhotos) }
        if (!SmartInSearch.runsSmart(smartOffered, smartChosen, normal.size)) {
            value = Found(normal)
            return@produceState
        }
        // Smart results pass the same filters: the chips, and kinds or dates typed with the words ("bike videos").
        val q = text.trim()
        val shown = withContext(Dispatchers.Default) {
            val narrow = SmartQuery.filterTerms(q) + filters.terms { names[it] ?: it }
            val pool = if (narrow.isEmpty()) null else Search.run(idx, narrow).mapTo(HashSet()) { it.id }
            val visible = idx.items.associateBy { it.id }
            smart.query(SmartQuery.modelText(q)) { id -> id in visible && (pool == null || id in pool) }
                ?.let { SmartInSearch.arrange(it, visible, if (bestMatch) null else order) }
        }
        value = if (shown == null) Found(normal) else Found(shown, smart = true)
    }
    val results = found?.items
    // Live Text: photos whose text has every word typed, among the visible ones and inside the chosen filters.
    val textFound by produceState(emptyList<TextMatch>(), index, text.trim(), filters, textSearch, textVersion, mode == SearchMode.RESULTS) {
        val idx = index ?: return@produceState
        val q = text.trim()
        if (!textSearch || mode != SearchMode.RESULTS || q.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            val narrow = filters.terms { names[it] ?: it }
            val pool = if (narrow.isEmpty()) null else Search.run(idx, narrow).mapTo(HashSet()) { it.id }
            val visible = idx.items.associateBy { it.id }
            LiveTextInSearch.matches(liveText.search(q) { id -> id in visible && (pool == null || id in pool) }, visible, inGrid = emptySet())
        }
    }
    // A photo already in the name and date results is not listed again.
    // A photo of a blurred folder is left out too: its excerpt is its own text (Compose state, so a reveal brings it back).
    val blurredFolders = PrivateBlur.current
    val textMatches = remember(textFound, results, blurredFolders) {
        if (textFound.isEmpty()) textFound else results?.mapTo(HashSet()) { it.id }.orEmpty().let { grid ->
            LiveTextInSearch.unblurred(textFound.filter { it.item.id !in grid }, blurredFolders)
        }
    }
    val suggestions by produceState(emptyList<Suggestion>(), index, text, folders, mode == SearchMode.TYPING, tagRefs) {
        val idx = index ?: return@produceState
        if (mode == SearchMode.TYPING) value = withContext(Dispatchers.Default) { Suggestions.build(text, idx, folders, tags = tagRefs) }
    }

    // A new request starts at the top with nothing selected; coming back from the viewer keeps both.
    var lastRequest by rememberSaveable { mutableStateOf("") }
    val request = "${submitted.orEmpty()}|${filters.encode()}|$orderName|$smartChosen|$bestMatch"
    LaunchedEffect(request) {
        if (request != lastRequest) {
            lastRequest = request
            selection.clear()
            // A bottom-up grid goes to its own start edge, the newest end (Results passes the request as its startKey).
            if (settings.gridDirection == GridDirection.TOP_DOWN) grid.scrollToItem(0)
        }
    }
    OnTabReselected(Route.SEARCH) {
        if (mode == SearchMode.RESULTS) grid.scrollToStart(settings.gridDirection, motion.reduced) else start.animateScrollToItem(0)
    }

    fun record(label: String) {
        if (settings.saveRecentSearches && label.isNotBlank()) history.update { SearchHistory.add(it, label) }
    }

    fun submit(textToRun: String = query.text.toString(), smartRun: Boolean = false) {
        val t = textToRun.trim()
        if (t != query.text.toString()) query.setTextAndPlaceCursorAtEnd(t)
        submitted = t
        smartChosen = smartRun
        bestMatch = true
        record(t)
        focus.clearFocus()
    }

    fun choose(newFilters: SearchFilters, label: String) {
        query.clearText()
        submitted = ""
        smartChosen = false
        filters = newFilters
        record(label)
        focus.clearFocus()
    }

    fun clearAll() {
        query.clearText()
        submitted = null
        smartChosen = false
        filters = SearchFilters()
        focus.clearFocus()
    }

    BackHandler(enabled = mode != SearchMode.START && !selection.active) { clearAll() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            AnimatedContent(selection.active, transitionSpec = { motion.fadeThrough() }, label = "searchBar") { selecting ->
                if (selecting) {
                    SelectionTopBar(selection, results.orEmpty())
                } else {
                    Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(top = Spacing.s)) {
                        Row(Modifier.padding(start = Spacing.screenMargin, end = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                            SearchField(
                                state = query,
                                active = mode != SearchMode.START,
                                onFocus = { focused = it },
                                onSearch = { submit() },
                                onBack = ::clearAll,
                                onFilters = { sheet = true },
                                modifier = Modifier.weight(1f),
                            )
                            SettingsButton()
                        }
                        // Type chips at the start, the active filters with results, nothing while typing: one row that
                        // cross-fades and resizes between them.
                        AnimatedContent(
                            targetState = mode,
                            transitionSpec = { motion.fadeThrough().using(SizeTransform(clip = false) { _, _ -> motion.spatial(IntSize.VisibilityThreshold) }) },
                            label = "searchChips",
                        ) { m ->
                            when (m) {
                                SearchMode.START -> TypeChips(filters) { filters = it }
                                SearchMode.RESULTS -> ActiveFilterRow(filters, names, onFilters = { filters = it }, onMore = { sheet = true })
                                SearchMode.TYPING -> Box(Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        // The start screen, suggestions and results fade through each other (design 7, `effects`).
        AnimatedContent(
            targetState = mode,
            transitionSpec = { motion.fadeThrough() },
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            label = "searchBody",
        ) { m ->
            when (m) {
                SearchMode.START -> StartSections(
                    state = start,
                    recent = recent,
                    showPeopleCard = peopleOn == false && !prefsNow.peopleCardDismissed,
                    years = index?.years()?.map { it.first }.orEmpty(),
                    folders = folders,
                    onRecent = { q -> submit(q) },
                    onRemoveRecent = { q -> history.update { SearchHistory.remove(it, q) } },
                    onClearRecent = {
                        val before = recentAll
                        history.update { emptyList() }
                        scope.launch {
                            val r = snackbar.showSnackbar("Recent searches cleared", actionLabel = "Undo", duration = SnackbarDuration.Long)
                            if (r == SnackbarResult.ActionPerformed) history.update { before }
                        }
                    },
                    onSetUpPeople = { onOpenRoute(Route.PEOPLE_CONSENT) },
                    onDismissPeople = { searchPrefs.update { it.copy(peopleCardDismissed = true) } },
                    onDate = { d -> choose(filters.copy(date = d), d.label) },
                    onFolder = { f -> choose(filters.copy(folder = f.key), f.name) },
                    stagger = !startShown,
                    onStaggered = { startShown = true },
                    // People (people3): faces to open, while People is on and has found someone.
                    peopleRow = if (peopleOn == true && people.isNotEmpty()) {
                        { PeopleSearchRow(people, onPerson = { onOpenRoute(personRoute(it)) }, onSeeAll = { onOpenRoute(Route.PEOPLE) }) }
                    } else {
                        null
                    },
                    tags = tagRefs,
                    onTag = { t -> choose(filters.copy(tags = (filters.tags + t.name).distinct()), "#${t.name}") },
                    smartHint = SmartInSearch.hint(settings.smartSearchEnabled, smartUi.ready, smartUi.progress, prefsNow.smartHintDismissed)?.let { h ->
                        {
                            SmartHintRow(
                                h,
                                onAction = { onOpenRoute(SmartInSearch.ROUTE) },
                                onClose = { searchPrefs.update { it.copy(smartHintDismissed = true) } },
                            )
                        }
                    },
                )
                SearchMode.TYPING -> {
                    // People (people3): at most two names, within the design's six rows.
                    val matches = remember(text, people) { PeopleSearch.matches(text, people) }
                    // Smart search: one row under the names, within the six.
                    val smartRow = if (smartOffered) SmartInSearch.rowLabel(text) else null
                    SuggestionList(
                        text = text,
                        suggestions = suggestions.take(Suggestions.MAX - matches.size - (if (smartRow != null) 1 else 0)),
                        people = matches,
                        onPerson = { onOpenRoute(personRoute(it)) },
                        smartRow = smartRow,
                        onSmart = { submit(smartRun = true) },
                        onPick = { s ->
                            when (s) {
                                is Suggestion.Folder -> choose(filters.copy(folder = s.key), s.label)
                                is Suggestion.Date -> choose(filters.copy(date = s.filter), s.label)
                                is Suggestion.FileName -> submit(s.text)
                                is Suggestion.Tag -> choose(filters.copy(tags = (filters.tags + s.label).distinct()), "#${s.label}")
                            }
                        },
                        onSearch = { submit() },
                    )
                }
                SearchMode.RESULTS -> Results(
                    results = results,
                    query = text.trim(),
                    filtersActive = filters.active,
                    order = order,
                    onOrder = {
                        orderName = it.name
                        bestMatch = false
                    },
                    smart = found?.smart == true,
                    bestMatch = bestMatch,
                    onBestMatch = { bestMatch = true },
                    smartUsable = smartUsable,
                    textMatches = textMatches,
                    textSearch = textSearch,
                    onOpenText = { list, i ->
                        if (text.isNotBlank()) record(text)
                        onOpen(list, i)
                    },
                    settings = settings,
                    selection = selection,
                    grid = grid,
                    onOpen = { list, i ->
                        if (text.isNotBlank()) record(text)
                        onOpen(list, i)
                    },
                    onClearFilters = { filters = SearchFilters() },
                    requestKey = request,
                )
            }
        }
    }
    SelectionActionsHost(selection, results.orEmpty(), settings, actions, snackbar, onTrashed = undo::onTrashed)

    if (sheet) {
        FilterSheet(
            initial = filters,
            folders = folders,
            count = { draft -> sheetCount(QueryParser.parse(text) + draft.terms { k -> names[k] ?: k }) { terms -> index?.let { Search.count(it, terms) } } },
            onApply = {
                filters = it
                submitted = text.trim()
                focus.clearFocus()
            },
            onDismiss = { sheet = false },
            tags = tagRefs,
            rated = index?.anyRated == true,
        )
    }
}

/**
 * The search bar (design 5.21): 56 dp, full round, `surfaceContainerHigh` (Dot: no fill, an `outline` border). A search
 * icon at rest and a back arrow once anything is asked; the filters icon while empty, a clear icon once there is text.
 */
@Composable
internal fun SearchField(
    state: TextFieldState,
    active: Boolean,
    onFocus: (Boolean) -> Unit,
    onSearch: () -> Unit,
    onBack: () -> Unit,
    onFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val empty = state.text.isEmpty()
    val motion = LocalMotion.current
    val requester = remember { FocusRequester() }
    // Dot: no fill, a 1 dp `outline` capsule (an input is an interactive outline, DESIGN-DOT risk 5).
    val dot = LocalUiStyle.current.isDot
    Surface(
        onClick = { requester.requestFocus() },
        shape = GalleryShape.full,
        color = containerFill(MaterialTheme.colorScheme.surfaceContainerHigh),
        border = if (dot) BorderStroke(DotSizes.outline, MaterialTheme.colorScheme.outline) else null,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.heightIn(min = OrganizeSizes.searchBar).padding(horizontal = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            AnimatedContent(active, transitionSpec = { fadeIn(motion.effectsFast()) togetherWith fadeOut(motion.effectsFast()) }, label = "leading") { on ->
                if (on) {
                    ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack), tint = MaterialTheme.colorScheme.onSurface)
                } else {
                    Box(Modifier.padding(horizontal = Spacing.sm)) { Icon(Icons.Outlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            Box(Modifier.weight(1f).padding(horizontal = Spacing.xs), contentAlignment = Alignment.CenterStart) {
                if (empty) {
                    Text("Search your photos", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BasicTextField(
                    state = state,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                    onKeyboardAction = { onSearch() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(requester)
                        .onFocusChanged { onFocus(it.isFocused) }
                        .semantics { contentDescription = "Search your photos" },
                )
            }
            AnimatedVisibility(!empty, enter = fadeIn(motion.effectsFast()) + scaleIn(motion.spatialFast()), exit = fadeOut(motion.effectsFast()) + scaleOut(motion.spatialFast())) {
                ToolbarIconButton(ToolbarAction("Clear search", Icons.Outlined.Close, { state.clearText() }))
            }
            AnimatedVisibility(empty, enter = fadeIn(motion.effectsFast()) + scaleIn(motion.spatialFast()), exit = fadeOut(motion.effectsFast()) + scaleOut(motion.spatialFast())) {
                ToolbarIconButton(ToolbarAction("Filters", Icons.Outlined.Tune, onFilters))
            }
        }
    }
}
