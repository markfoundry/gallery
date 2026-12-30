package com.markfoundry.gallery.ui.albums

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumView
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.QueryParser
import com.markfoundry.gallery.domain.Search
import com.markfoundry.gallery.domain.SearchIndex
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.LookPresets
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.MenuMinWidth
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotBarHairline
import com.markfoundry.gallery.ui.components.dot.scrolledBarColor
import com.markfoundry.gallery.ui.components.openInGridOrder
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.toLookTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The sort choices of an album's "Sort by..." (design 5.17), as (key, newest or largest first). */
internal val AlbumSortChoices: List<Pair<Pair<SortKey, Boolean>, String>> = listOf(
    (SortKey.TAKEN to true) to "Newest first",
    (SortKey.TAKEN to false) to "Oldest first",
    (SortKey.ADDED to true) to "Recently added",
    (SortKey.NAME to false) to "Name",
    (SortKey.SIZE to true) to "Largest first",
)

internal val GroupingChoices: List<Pair<Granularity, String>> = listOf(Granularity.DAY to "Day", Granularity.MONTH to "Month", Granularity.YEAR to "Year")

/** The settings this album's grid uses: the app's, then the album's own look, sort and grouping (design 5.17). */
internal fun albumGridSettings(settings: AppSettings, view: AlbumView): AppSettings {
    val looked = view.look?.let { LookPresets.apply(settings, it) } ?: settings
    return looked.copy(
        sortKey = view.sortKey ?: settings.sortKey,
        sortDescending = view.descending ?: settings.sortDescending,
        grouping = view.grouping ?: looked.grouping,
    )
}

/**
 * One device folder (design 5.17): the name with "{count} items, {path}" under it (it fades as the grid scrolls),
 * search within the album, and a menu for this album's sort, grouping and look (remembered per album, never changing
 * the timeline), adding it to the Collections row, hiding it, and selecting. The viewer pages through this album only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    albumKey: String,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val allState = vm.items.collectAsStateWithLifecycle()
    val all by allState
    // An album the user made comes from the shell's hub (null until it has worked the albums out).
    val hub = LocalAlbumHub.current
    val own = VirtualAlbums.isKey(albumKey)
    val ownAlbums by (hub?.store?.flow ?: remember { MutableStateFlow(VirtualAlbums()) }).collectAsStateWithLifecycle()
    val album = if (own) hub?.mine?.firstOrNull { it.key == albumKey } else albums.firstOrNull { it.key == albumKey }
    val resolving = own && hub?.mine == null
    // Seen during this visit: if it disappears now, everything in it was deleted (empty), not unplugged.
    var seen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(album != null) { if (album != null) seen = true }

    val view = prefs.viewOf(albumKey)
    val gridSettings = remember(settings, view) { albumGridSettings(settings, view) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val width = LocalWidthClass.current
    val tokens = if (view.look == null) LocalLookTokens.current else remember(gridSettings, landscape, width) { gridSettings.toLookTokens(landscape, width) }

    var searching by rememberSaveable { mutableStateOf(false) }
    val query = rememberTextFieldState()
    val index by produceState<SearchIndex?>(null, album, searching) {
        value = if (searching && album != null) withContext(Dispatchers.Default) { SearchIndex.build(album.items) } else null
    }
    val text = query.text.toString()
    val sorted = remember(album, gridSettings.sortKey, gridSettings.sortDescending) {
        Sorting.apply(album?.items.orEmpty(), gridSettings.sortKey, gridSettings.sortDescending)
    }
    val shown = remember(sorted, index, text) {
        val idx = index
        if (idx == null || text.isBlank()) sorted else Search.run(idx, QueryParser.parse(text)).mapTo(HashSet()) { it.id }.let { hits -> sorted.filter { it.id in hits } }
    }

    val selection = rememberSelectionState()
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val undo = rememberTrashUndo(snackbar, actions, allState)
    var dialog by remember { mutableStateOf<DetailDialog?>(null) }
    BackHandler(enabled = searching && !selection.active) {
        query.clearText()
        searching = false
    }

    // Everything was moved to Trash while open: say so, let the Undo snackbar run, then go back.
    val emptied = album == null && seen
    LaunchedEffect(emptied) {
        if (!emptied) return@LaunchedEffect
        delay(EMPTY_POP_DELAY_MS)
        snapshotFlow { snackbar.currentSnackbarData }.first { it == null }
        onBack()
    }

    val motion = LocalMotion.current
    CompositionLocalProvider(LocalLookTokens provides tokens) {
        Scaffold(
            modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
            contentWindowInsets = WindowInsets(0),
            snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
            topBar = {
                BarOrSelection(selection, shown) {
                    AnimatedContent(searching, transitionSpec = { motion.fadeThrough() }, label = "albumBar") { inSearch ->
                    when {
                        album == null -> PushedTopBar("", onBack, scroll)
                        inSearch -> AlbumSearchBar(prefs.nameOf(album), query, scroll, onClose = {
                            query.clearText()
                            searching = false
                        })
                        else -> PushedTopBar(
                            title = prefs.nameOf(album),
                            onBack = onBack,
                            scroll = scroll,
                            subtitle = Albums.detailLine(album, title = prefs.nameOf(album)),
                            subtitleFade = rememberSubtitleFade(grid),
                            // U05: the summary opens the figures behind it (path, count, size, newest and oldest).
                            onSubtitle = { dialog = DetailDialog.DETAILS },
                            onSubtitleLabel = if (own) "Album details" else "Folder details",
                            actions = {
                                ToolbarIconButton(ToolbarAction("Search in album", Icons.Outlined.Search, { searching = true }))
                                AlbumMenu(
                                    album = album,
                                    inRow = prefs.isInRow(album.key),
                                    advanced = settings.settingsAdvanced,
                                    onSort = { dialog = DetailDialog.SORT },
                                    onGroup = { dialog = DetailDialog.GROUP },
                                    onLook = { dialog = DetailDialog.LOOK },
                                    onToggleRow = { store.update { if (prefs.isInRow(album.key)) it.removeFromRow(album.key) else it.showInRow(album.key) } },
                                    onHide = {
                                        val before = prefs
                                        val name = prefs.nameOf(album)
                                        store.update { it.hide(album.key) }
                                        OrganizeNotices.post(OrganizeNotice("$name is hidden", "Undo", { store.update { it.restore(album.key, before) } }))
                                        onBack()
                                    },
                                    onSelect = { shown.firstOrNull()?.let { selection.add(it.id) } },
                                    onRename = if (own && hub != null) ({ dialog = DetailDialog.RENAME }) else null,
                                    onDelete = if (own && hub != null) ({ dialog = DetailDialog.DELETE }) else null,
                                )
                            },
                        )
                    }
                    }
                }
            },
        ) { padding ->
            val pad = PaddingValues(top = padding.calculateTopPadding(), bottom = barClearance() + Spacing.m)
            when {
                resolving -> Unit
                album == null && own -> EmptyState(
                    Icons.Outlined.PhotoAlbum,
                    "This album is gone",
                    Modifier.padding(padding).appear(),
                    body = "It was deleted. Its photos are still in ${AppInfo.NAME}.",
                    actionLabel = "Back",
                    onAction = onBack,
                )
                album == null && seen -> EmptyState(Icons.Outlined.FolderOpen, "This album is empty", Modifier.padding(padding).appear())
                album == null -> EmptyState(
                    Icons.Outlined.FolderOff,
                    "This folder is not available",
                    Modifier.padding(padding).appear(),
                    body = "Its storage may have been removed.",
                    actionLabel = "Back",
                    onAction = onBack,
                )
                shown.isEmpty() && text.isNotBlank() -> EmptyState(
                    Icons.Outlined.SearchOff,
                    "No results for “${text.trim()}”",
                    Modifier.padding(padding).appear(),
                    body = "Search looks at file names and dates in this album.",
                )
                shown.isEmpty() && own -> EmptyState(
                    Icons.Outlined.PhotoAlbum,
                    "This album is empty",
                    Modifier.padding(padding).appear(),
                    body = "Select photos anywhere in ${AppInfo.NAME}, then choose Add to album.",
                )
                shown.isEmpty() -> EmptyState(Icons.Outlined.FolderOpen, "This album is empty", Modifier.padding(padding).appear())
                else -> MediaGrid(
                    items = shown,
                    settings = gridSettings,
                    onOpen = { openInGridOrder(shown, it, settings.gridDirection, onOpen) },
                    // A new sort, grouping or look arrives with a fade instead of a cut.
                    modifier = Modifier.fadeInOnChange(view),
                    selection = selection,
                    state = grid,
                    contentPadding = pad,
                    fastScroll = settings.fastScroller,
                    direction = settings.gridDirection,
                )
            }
        }
    }
    // An album the user made: take photos out (they stay in Photos), or make one the cover.
    val extraMore = if (own && hub != null && album != null) {
        val name = prefs.nameOf(album)
        listOfNotNull(
            if (selection.count == 1) {
                ToolbarAction("Use as album cover", Icons.Outlined.Image, {
                    selection.ids.firstOrNull()?.let { hub.setCover(albumKey, it) }
                    selection.clear()
                    scope.launch { snackbar.showSnackbar("Cover changed") }
                })
            } else {
                null
            },
            ToolbarAction("Remove from album", Icons.Outlined.RemoveCircleOutline, {
                val taken = hub.remove(albumKey, selection.ids.toList())
                selection.clear()
                if (taken.isNotEmpty()) {
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        val r = snackbar.showSnackbar(AlbumText.removed(taken.size, name), actionLabel = "Undo", duration = SnackbarDuration.Long)
                        if (r == SnackbarResult.ActionPerformed) hub.putBack(albumKey, taken)
                    }
                }
            }),
        )
    } else {
        emptyList()
    }
    SelectionActionsHost(selection, shown, settings, actions, snackbar, onTrashed = undo::onTrashed, extraMore = extraMore)

    when (dialog) {
        DetailDialog.RENAME -> if (album != null && hub != null) {
            RenameOwnAlbumDialog(album.name, { VirtualAlbums.nameProblem(it, ownAlbums, exceptKey = albumKey) }, onDismiss = { dialog = null }) { name ->
                hub.rename(albumKey, name)
                dialog = null
            }
        }
        DetailDialog.DELETE -> if (album != null && hub != null) {
            DeleteOwnAlbumDialog(album.name, album.count, onDismiss = { dialog = null }) {
                dialog = null
                val gone = hub.delete(albumKey)
                if (gone != null) OrganizeNotices.post(OrganizeNotice("Deleted ${album.name}", AlbumHub.UNDO, { hub.restore(gone) }))
                onBack()
            }
        }
        DetailDialog.DETAILS -> if (album != null) FolderDetailsDialog(album, prefs.nameOf(album), createdMs = ownAlbums.byKey(albumKey)?.createdMs) { dialog = null }
        DetailDialog.SORT -> ChoiceDialog(
            "Sort by", AlbumSortChoices, gridSettings.sortKey to gridSettings.sortDescending, onDismiss = { dialog = null },
        ) { (key, descending) ->
            store.update { it.withView(albumKey, it.viewOf(albumKey).copy(sortKey = key, descending = descending)) }
            dialog = null
        }
        DetailDialog.GROUP -> ChoiceDialog("Group by", GroupingChoices, gridSettings.grouping, onDismiss = { dialog = null }) { g ->
            store.update { it.withView(albumKey, it.viewOf(albumKey).copy(grouping = g)) }
            dialog = null
        }
        DetailDialog.LOOK -> LookDialog(view.look, onDismiss = { dialog = null }) { look ->
            store.update { it.withView(albumKey, it.viewOf(albumKey).copy(look = look)) }
            dialog = null
        }
        null -> Unit
    }
}

private enum class DetailDialog { SORT, GROUP, LOOK, RENAME, DELETE, DETAILS }

/** How long an emptied album waits before it checks for a snackbar and goes back. */
private const val EMPTY_POP_DELAY_MS = 400L

@Composable
private fun AlbumMenu(
    album: Album,
    inRow: Boolean,
    advanced: Boolean,
    onSort: () -> Unit,
    onGroup: () -> Unit,
    onLook: () -> Unit,
    onToggleRow: () -> Unit,
    onHide: () -> Unit,
    onSelect: () -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = MenuMinWidth)) {
            // An icon for every entry, as the Photos, selection and viewer menus have (core-22).
            val entries = listOfNotNull(
                Triple("Sort by...", Icons.AutoMirrored.Outlined.Sort, onSort),
                Triple("Group by...", Icons.Outlined.ViewAgenda, onGroup),
                Triple(if (inRow) "Remove from Collections row" else "Show in Collections row", Icons.Outlined.ViewCarousel, onToggleRow),
                Triple("Hide album", Icons.Outlined.VisibilityOff, onHide),
                if (advanced) Triple("App look for this album...", Icons.Outlined.Palette, onLook) else null,
                if (album.count > 0) Triple("Select", Icons.Outlined.CheckCircle, onSelect) else null,
                // An album the user made (design 5.17 has no menu for these; they follow the options sheet).
                onRename?.let { Triple("Rename...", Icons.Outlined.DriveFileRenameOutline, it) },
                onDelete?.let { Triple("Delete album", Icons.Outlined.DeleteOutline, it) },
            )
            for ((label, icon, action) in entries) {
                DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = { Icon(icon, contentDescription = null) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
        }
    }
}

/** The bar while searching inside an album: back closes the search, the field filters by file name and date. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumSearchBar(
    name: String,
    query: TextFieldState,
    scroll: TopAppBarScrollBehavior,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        modifier = Modifier.dotBarHairline { scroll.state.overlappedFraction },
        windowInsets = topBarInsets(),
        title = {
            Box(Modifier.fillMaxWidth()) {
                if (query.text.isEmpty()) {
                    Text("Search in $name", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                BasicTextField(
                    state = query,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search in $name" },
                )
            }
        },
        navigationIcon = { ToolbarIconButton(ToolbarAction("Close search", Icons.AutoMirrored.Outlined.ArrowBack, onClose)) },
        actions = {
            if (query.text.isNotEmpty()) ToolbarIconButton(ToolbarAction("Clear search", Icons.Outlined.Close, { query.clearText() }))
        },
        scrollBehavior = scroll,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = scrolledBarColor(MaterialTheme.colorScheme.surfaceContainer),
        ),
    )
}
