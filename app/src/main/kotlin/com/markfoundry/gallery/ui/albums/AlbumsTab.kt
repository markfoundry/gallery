package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.TabTitle
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.LastResult
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.AlbumSort
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.domain.CollectionSummary
import com.markfoundry.gallery.domain.RowCard
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.ToolStatus
import com.markfoundry.gallery.domain.VirtualAlbum
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.OnTabReselected
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.SettingsButton
import com.markfoundry.gallery.ui.components.Tool
import com.markfoundry.gallery.ui.components.ToolCard
import com.markfoundry.gallery.ui.tags.TagText
import com.markfoundry.gallery.ui.tags.rememberTagLibrary
import com.markfoundry.gallery.ui.components.ToolGroup
import com.markfoundry.gallery.ui.components.dot.dotBarHairline
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.scrolledBarColor
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.PrivateRevealRow
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.tour.TourTarget
import com.markfoundry.gallery.ui.tour.tourTarget
import com.markfoundry.gallery.ui.audio.AudioLibraryRow // formats
import com.markfoundry.gallery.ui.audio.rememberAudioSummary // formats
import com.markfoundry.gallery.ui.map.MapLibraryCard // worldmap
import com.markfoundry.gallery.ui.map.rememberMapData // worldmap
import com.markfoundry.gallery.ui.drives.rememberDrivesSummary // usbbackup

/** "Recently added" moves with the clock, so the counts are kept for an hour at most. */
private const val HOUR_MS = 3_600_000L
private val summariesOf = LastResult<List<MediaItem>, List<MediaItem>, List<CollectionSummary>> { v, t -> Albums.summaries(v, t) }

/**
 * Status lines the shell can give the tool cards, from areas the Library does not read itself: People's count or
 * scan progress ("8 people", "Scanning 40%") and Cleanup's total ("6.2 GB found"). Null leaves the line out.
 */
data class LibraryToolStatus(val people: String? = null, val cleanup: String? = null)

/**
 * The Library tab (design 5.16): the Collections row (Memories, Favorites, Videos, Screenshots, Recently added and
 * albums added to the row), the four tool cards (People, Vault, Cleanup, Trash), then every device folder, pinned
 * ones first, and a link to hidden albums. Long press an album for its options. Content scrolls under the floating
 * bar. [onOpenRoute] opens another area's screen by its [Route] (People, Vault, Cleanup, Memories, hidden albums).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    onOpenAlbum: (key: String) -> Unit,
    onOpenCollection: (CollectionKind) -> Unit,
    onOpenRoute: (route: String) -> Unit = {},
    toolStatus: LibraryToolStatus = LibraryToolStatus(),
) {
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val folders by vm.albums.collectAsStateWithLifecycle()
    // Albums the user made sit among the folders (sorted, pinned and hidden the same way), with a small badge.
    val hub = LocalAlbumHub.current
    val mine = hub?.mine.orEmpty()
    val albums = remember(folders, mine) { folders + mine }
    val allState = vm.items.collectAsStateWithLifecycle()
    val all by allState
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val visible = remember(all, prefs.hidden) { Albums.visibleItems(all.orEmpty(), prefs.hidden) }
    // Kept across visits (a new load is a new list): switching back to Library does not count the library again.
    val summaries = remember(visible, trashed) { summariesOf(visible, trashed, System.currentTimeMillis() / HOUR_MS) }
    val arranged = remember(albums, prefs) { Albums.arrange(albums, prefs) }
    val row = remember(summaries, albums, prefs, visible) { Albums.row(summaries, Albums.rowAlbums(albums, prefs), visible.firstOrNull()) }
    // The album list is derived from the library a moment after it loads: placeholders, not "No albums yet".
    val loading = folders.isEmpty() && !all.isNullOrEmpty()
    val peopleOn = rememberPeopleOn()
    val vaultSetUp = rememberVaultSetUp()
    val audio = rememberAudioSummary() // formats
    val mapData = rememberMapData(vm, read = false) // worldmap: the Map row's line and preview; the scan starts on the Map screen
    val tagCount = rememberTagLibrary().tags.size // tags
    val drives = rememberDrivesSummary(all) // usbbackup

    val tokens = LocalLookTokens.current
    val haptics = LocalHaptics.current
    val actions = rememberMediaActions(onChanged = vm::refresh, onOpenVault = { onOpenRoute(Route.VAULT) })
    val snackbar = remember { SnackbarHostState() }
    val undoTrash = rememberTrashUndo(snackbar, actions, allState)
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var sheetKey by remember { mutableStateOf<String?>(null) }

    OnTabReselected(Route.ALBUMS) {
        grid.animateScrollToItem(0)
        scroll.state.heightOffset = 0f
    }

    val notify = rememberAlbumNotify(snackbar)

    // statsblur: showing the blurred folders for this session leans on the Vault's lock when there is one.
    val revealGate = rememberRevealGate(onOpenVault = { onOpenRoute(Route.VAULT) }, say = { notify(it, null) })
    val privateFolders = PrivateBlur.current

    // Hiding an album from its own screen comes back here with Undo.
    ShowOrganizeNotices(notify)

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            LargeTopAppBar(
                windowInsets = topBarInsets(),
                title = { TabTitle("Library") },
                actions = { SettingsButton() },
                collapsedHeight = tokens.topBarHeight,
                expandedHeight = tokens.topBarHeight + OrganizeSizes.largeTitleExtra,
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = scrolledBarColor(MaterialTheme.colorScheme.surfaceContainer),
                ),
                modifier = Modifier.dotBarHairline { scroll.state.overlappedFraction },
            )
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(tokens.albumColumns),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.screenMargin,
                end = Spacing.screenMargin,
                top = padding.calculateTopPadding() + Spacing.xs,
                bottom = barClearance() + Spacing.m,
            ),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(OrganizeSizes.albumRowGap),
        ) {
            if (row.isNotEmpty()) {
                fullSpan("collections") {
                    CollectionsRow(
                        cards = row,
                        names = prefs,
                        modifier = Modifier.hiddenHeading("Collections"),
                        bleed = Spacing.screenMargin,
                        onOpen = { card ->
                            when (card) {
                                is RowCard.Memories -> onOpenRoute(Route.MEMORIES)
                                is RowCard.Collection -> onOpenCollection(card.summary.kind)
                                is RowCard.PinnedAlbum -> onOpenAlbum(card.album.key)
                            }
                        },
                        // U04: the same options sheet as the grid copy of the album, with the same tick.
                        onOptions = { album ->
                            haptics.perform(HapticFeedbackType.LongPress)
                            sheetKey = album.key
                        },
                    )
                }
            }
            fullSpan("tools") {
                Tools(
                    people = ToolStatus.people(peopleOn, toolStatus.people),
                    vault = ToolStatus.vault(vaultSetUp),
                    cleanup = toolStatus.cleanup,
                    trash = ToolStatus.trash(trashed.size),
                    onPeople = { onOpenRoute(if (peopleOn == true) Route.PEOPLE else Route.PEOPLE_CONSENT) },
                    onVault = { onOpenRoute(if (vaultSetUp == false) Route.VAULT_SETUP else Route.VAULT) },
                    onCleanup = { onOpenRoute(Route.CLEANUP) },
                    onTrash = { onOpenCollection(CollectionKind.TRASH) },
                    tags = TagText.libraryStatus(tagCount), // tags
                    onTags = { onOpenRoute(Route.TAGS) },
                    onStats = { onOpenRoute(Route.STATS) }, // statsblur
                    drives = drives.drives, // usbbackup
                    backup = drives.backup,
                    onDrives = { onOpenRoute(Route.DRIVES) },
                    onBackup = { onOpenRoute(Route.BACKUP) },
                )
            }
            // statsblur: only while some folder is blurred.
            if (privateFolders.any) fullSpan("private") {
                PrivateRevealRow(
                    privateFolders,
                    onShow = { revealGate.request { PrivateBlur.global.reveal(true) } },
                    onHide = { PrivateBlur.global.reveal(false) },
                    modifier = Modifier.padding(top = Spacing.s),
                )
            }
            fullSpan("map") { MapLibraryCard(mapData, onOpen = { onOpenRoute(Route.MAP) }, Modifier.padding(top = Spacing.s)) } // worldmap
            fullSpan("albums-header") {
                AlbumsHeader(
                    prefs.sort,
                    showSort = arranged.visible.size > 1,
                    onNewAlbum = hub?.let { h -> { h.newAlbum() } }, // core-20: an album can be made here, not only from a selection
                    onSort = { sort -> store.update { it.copy(sort = sort) } },
                )
            }
            when {
                loading -> items(tokens.albumColumns * 2, key = { "placeholder-$it" }, contentType = { "placeholder" }) { AlbumPlaceholder(itemMotion()) }
                arranged.visible.isEmpty() -> fullSpan("albums-empty") {
                    EmptyState(
                        Icons.Outlined.Folder,
                        if (albums.isEmpty()) "No albums yet" else "All albums are hidden",
                        body = if (albums.isEmpty()) "Folders with photos or videos appear here." else "Hidden albums stay on this phone. Open them from the list below.",
                        modifier = Modifier.heightIn(max = OrganizeSizes.emptyInList).appear(),
                    )
                }
                else -> items(arranged.visible, key = { it.key }, contentType = { "album" }) { album ->
                    AlbumCover(
                        album = album,
                        name = prefs.nameOf(album),
                        pinned = prefs.isPinned(album.key),
                        onClick = { onOpenAlbum(album.key) },
                        onLongClick = {
                            haptics.perform(HapticFeedbackType.LongPress)
                            sheetKey = album.key
                        },
                        modifier = itemMotion(),
                    )
                }
            }
            // formats: Library > Audio, a list rather than tiles; gone when the phone has no audio.
            if (audio.visible) fullSpan("audio") { AudioLibraryRow(audio, onOpen = { onOpenRoute(Route.AUDIO) }, Modifier.padding(top = Spacing.s)) }
            if (arranged.hidden.isNotEmpty()) {
                fullSpan("hidden") {
                    SegmentedListItem(
                        headline = "Hidden albums (${SizeFormat.count(arranged.hidden.size)})",
                        shape = GalleryShape.l,
                        icon = Icons.Outlined.VisibilityOff,
                        onClick = { onOpenRoute(Route.HIDDEN_ALBUMS) },
                        trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
        }
    }

    AlbumOptionsHost(sheetKey, vm, settings, actions, undoTrash, revealGate, notify, onDismiss = { sheetKey = null })
}

/** The options sheet's actions for an album the user made; deleting it says so with Undo through [notify]. */
internal fun ownAlbumOptions(hub: AlbumHub, album: VirtualAlbum, all: VirtualAlbums, notify: AlbumNotify) = OwnAlbumOptions(
    createdMs = album.createdMs,
    nameProblem = { VirtualAlbums.nameProblem(it, all, exceptKey = album.key) },
    rename = { hub.rename(album.key, it) },
    autoCover = album.coverId?.let { { hub.setCover(album.key, null) } },
    delete = {
        val gone = hub.delete(album.key)
        if (gone != null) notify("Deleted ${album.name}") { hub.restore(gone) }
    },
)

private fun LazyGridScope.fullSpan(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { Box(itemMotion()) { content() } }

/** People, Vault, Cleanup and Trash in a 2 x 2 grid, 8 dp apart (design 5.16). Each card is one button. */
@Composable
private fun Tools(
    people: String?,
    vault: String?,
    cleanup: String?,
    trash: String,
    onPeople: () -> Unit,
    onVault: () -> Unit,
    onCleanup: () -> Unit,
    onTrash: () -> Unit,
    tags: String,
    onTags: () -> Unit,
    onStats: () -> Unit, // statsblur
    drives: String, // usbbackup: "Drives" and "Back up", a third row of two cards
    backup: String,
    onDrives: () -> Unit,
    onBackup: () -> Unit,
) {
    // Dot style: one outlined group of rows instead of the 2 x 2 grid (DESIGN-DOT 5).
    if (LocalUiStyle.current.isDot) {
        val tools = listOf(
            Tool(Icons.Outlined.Face, "People", people, onPeople),
            Tool(Icons.Outlined.Lock, "Vault", vault, onVault, target = TourTarget.VAULT_TOOL),
            Tool(Icons.Outlined.CleaningServices, "Cleanup", cleanup, onCleanup),
            Tool(Icons.Outlined.Delete, "Trash", trash, onTrash),
            Tool(Icons.Outlined.Sell, "Tags", tags, onTags), // tags
            Tool(Icons.Outlined.QueryStats, "Stats", null, onStats), // statsblur
            Tool(Icons.Outlined.Usb, "Drives", drives, onDrives), // usbbackup
            Tool(Icons.Outlined.Backup, "Back up", backup, onBackup),
        )
        ToolGroup(tools, Modifier.hiddenHeading("Tools"))
        return
    }
    Column(Modifier.hiddenHeading("Tools"), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.Face, "People", onPeople, Modifier.weight(1f).fillMaxHeight(), status = people)
            ToolCard(Icons.Outlined.Lock, "Vault", onVault, Modifier.weight(1f).fillMaxHeight().tourTarget(TourTarget.VAULT_TOOL), status = vault)
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.CleaningServices, "Cleanup", onCleanup, Modifier.weight(1f).fillMaxHeight(), status = cleanup)
            ToolCard(Icons.Outlined.Delete, "Trash", onTrash, Modifier.weight(1f).fillMaxHeight(), status = trash)
        }
        // tags + statsblur: one row of two cards under the four.
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.Sell, "Tags", onTags, Modifier.weight(1f).fillMaxHeight(), status = tags)
            ToolCard(Icons.Outlined.QueryStats, "Stats", onStats, Modifier.weight(1f).fillMaxHeight())
        }
        // usbbackup: a row of two more under them.
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            ToolCard(Icons.Outlined.Usb, "Drives", onDrives, Modifier.weight(1f).fillMaxHeight(), status = drives)
            ToolCard(Icons.Outlined.Backup, "Back up", onBackup, Modifier.weight(1f).fillMaxHeight(), status = backup)
        }
    }
}

@Composable
private fun AlbumsHeader(sort: AlbumSort, showSort: Boolean, onNewAlbum: (() -> Unit)?, onSort: (AlbumSort) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        // Dot: the section title in dot type (DESIGN-DOT 3.2, dot.header: "ALBUMS").
        if (LocalUiStyle.current.isDot) {
            DotHeading("Albums", Modifier.weight(1f))
        } else {
            Text("Albums", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
        }
        if (showSort) {
            var open by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Sort albums, ${sort.label}" }) { Text(dotCase("Sort")) }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for (option in AlbumSort.entries) {
                        DropdownMenuItem(
                            text = { Text(option.label) },
                            onClick = {
                                open = false
                                onSort(option)
                            },
                            leadingIcon = { if (option == sort) Icon(Icons.Filled.Check, contentDescription = "Selected") else Spacer(Modifier.size(Spacing.icon)) },
                        )
                    }
                }
            }
        }
        if (onNewAlbum != null) {
            ToolbarIconButton(ToolbarAction(AlbumText.NEW_ALBUM, Icons.Outlined.Add, onNewAlbum), modifier = Modifier.testTag(NEW_ALBUM_TAG))
        }
    }
}

/** The "+" beside Sort on the Library tab (the test tag of its button). */
internal const val NEW_ALBUM_TAG = "library-new-album-btn"
