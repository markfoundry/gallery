package com.markfoundry.gallery.ui.albums

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.markfoundry.gallery.ui.components.DOT_PILL_ALPHA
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
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumPrefs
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
import com.markfoundry.gallery.ui.components.CoverCard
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
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.PrivateRevealRow
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import com.markfoundry.gallery.ui.tour.TourTarget
import com.markfoundry.gallery.ui.tour.tourTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
    val own by (hub?.store?.flow ?: remember { MutableStateFlow(VirtualAlbums()) }).collectAsStateWithLifecycle()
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
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var sheetKey by remember { mutableStateOf<String?>(null) }

    OnTabReselected(Route.ALBUMS) {
        grid.animateScrollToItem(0)
        scroll.state.heightOffset = 0f
    }

    fun notify(message: String, undo: (() -> Unit)?) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar(message, actionLabel = undo?.let { "Undo" }, duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) undo?.invoke()
        }
    }

    // statsblur: showing the blurred folders for this session leans on the Vault's lock when there is one.
    val revealGate = rememberRevealGate(onOpenVault = { onOpenRoute(Route.VAULT) }, say = { notify(it, null) })
    val privateFolders = PrivateBlur.current

    // Hiding an album from its own screen comes back here with Undo.
    val notice by OrganizeNotices.flow.collectAsStateWithLifecycle()
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        OrganizeNotices.consumed(n)
        notify(n.message, n.action)
    }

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
                        onOpen = { card ->
                            when (card) {
                                is RowCard.Memories -> onOpenRoute(Route.MEMORIES)
                                is RowCard.Collection -> onOpenCollection(card.summary.kind)
                                is RowCard.PinnedAlbum -> onOpenAlbum(card.album.key)
                            }
                        },
                        onUnpin = { album ->
                            val before = prefs
                            store.update { it.removeFromRow(album.key) }
                            notify("${prefs.nameOf(album)} removed from Collections", undo = { store.update { it.restore(album.key, before) } })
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

    val sheetAlbum = sheetKey?.let { key -> albums.firstOrNull { it.key == key } }
    if (sheetAlbum != null) {
        val ownAlbum = own.byKey(sheetAlbum.key)
        AlbumOptionsSheet(
            album = sheetAlbum,
            prefs = prefs,
            advanced = settings.settingsAdvanced,
            onDismiss = { sheetKey = null },
            onChange = store::update,
            onHidden = { before ->
                notify("${before.nameOf(sheetAlbum)} is hidden", undo = { store.update { it.restore(sheetAlbum.key, before) } })
            },
            onTrashAll = {
                actions.trash(sheetAlbum.items)
                undoTrash.onTrashed(sheetAlbum.items)
            },
            revealGate = revealGate,
            onMoveToVault = hub?.let { h -> { h.moveToVault(sheetAlbum.items, prefs.nameOf(sheetAlbum), sheetAlbum.virtual) } },
            own = if (hub != null && ownAlbum != null) ownAlbumOptions(hub, ownAlbum, own, ::notify) else null,
            onMerge = hub?.takeIf { MergeTargets.offered(sheetAlbum, albums) }?.let { h -> { h.mergeAlbum(sheetAlbum) } },
        )
    }
}

/** The options sheet's actions for an album the user made; deleting it says so with Undo through [notify]. */
internal fun ownAlbumOptions(hub: AlbumHub, album: VirtualAlbum, all: VirtualAlbums, notify: (String, (() -> Unit)?) -> Unit) = OwnAlbumOptions(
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

/** A section the eye sees but TalkBack should still announce: "Collections", "Tools" (design 5.16). */
private fun Modifier.hiddenHeading(name: String) = semantics { heading(); contentDescription = name }

@Composable
private fun CollectionsRow(cards: List<RowCard>, names: AlbumPrefs, onOpen: (RowCard) -> Unit, onUnpin: (Album) -> Unit) {
    // The card grows with the text size, so "Memories" and "Screenshots" are not cut to "Memori..." at 1.3x or more.
    val cardSize = OrganizeSizes.collectionCard * LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val px = thumbPx(cardSize)
    Column(Modifier.hiddenHeading("Collections")) {
        LazyRow(
            modifier = Modifier.bleedHorizontally(Spacing.screenMargin),
            contentPadding = PaddingValues(horizontal = Spacing.screenMargin),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            items(cards, key = { it.key }) { card ->
                // Dot style: the caption sits under the square photo, so only the width is fixed.
                val dot = LocalUiStyle.current.isDot
                val size = itemMotion().then(if (dot) Modifier.width(cardSize) else Modifier.size(cardSize))
                when (card) {
                    is RowCard.Memories -> CoverCard("Memories", MediaThumb.of(card.cover, px), onClick = { onOpen(card) }, modifier = size)
                    is RowCard.Collection -> {
                        val s = card.summary
                        val cover = s.cover
                        if (cover == null && dot) {
                            CoverCard(s.kind.title, null, onClick = { onOpen(card) }, subtitle = SizeFormat.count(s.count), modifier = size) {
                                Icon(Icons.Outlined.FavoriteBorder, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
                            }
                        } else if (cover == null) {
                            EmptyCollectionCard(s.kind.title, Icons.Outlined.FavoriteBorder, onClick = { onOpen(card) }, modifier = size)
                        } else {
                            CoverCard(s.kind.title, MediaThumb.of(cover, px), onClick = { onOpen(card) }, subtitle = SizeFormat.count(s.count), modifier = size)
                        }
                    }
                    is RowCard.PinnedAlbum -> {
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            val cover = card.album.cover
                            if (cover != null) {
                                CoverCard(
                                    names.nameOf(card.album),
                                    MediaThumb.of(cover, px),
                                    onClick = { onOpen(card) },
                                    subtitle = SizeFormat.count(card.album.count),
                                    onLongClick = { menu = true },
                                    modifier = size,
                                )
                            } else if (dot) {
                                CoverCard(names.nameOf(card.album), null, onClick = { onOpen(card) }, subtitle = SizeFormat.count(card.album.count), onLongClick = { menu = true }, modifier = size) {
                                    Icon(Icons.Outlined.PhotoAlbum, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
                                }
                            } else {
                                EmptyCollectionCard(names.nameOf(card.album), Icons.Outlined.PhotoAlbum, onClick = { onOpen(card) }, onLongClick = { menu = true }, modifier = size)
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Unpin from Library") },
                                    onClick = {
                                        menu = false
                                        onUnpin(card.album)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Favorites with nothing in it yet: an outlined heart on the tonal container and "0" (design 5.16). An album of the
 * user's own added to the row that has nothing in it now shows the same way, with the album icon.
 */
@Composable
private fun EmptyCollectionCard(title: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .pressScale(interaction)
            .clip(GalleryShape.l)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(interaction, ripple(), role = Role.Button, onClick = onClick, onLongClick = onLongClick)
            .semantics(mergeDescendants = true) { contentDescription = "$title, 0" },
    ) {
        // The icon takes what the label leaves; at very large font sizes the label needs the card, so the icon goes
        // (design 8: nothing overlaps).
        Column(Modifier.fillMaxSize().padding(Spacing.sm)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (LocalDensity.current.fontScale <= LARGE_FONT) Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("0", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Above this font scale an empty card shows only its label (design 8: 1.5 is the size every layout is drawn for). */
private const val LARGE_FONT = 1.5f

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

/**
 * An album in the Library grid: a square cover with the album corner, a "Pinned" pill, the name and count under it.
 * An album the user made carries a small badge at the top end, and its icon where the cover is while it is empty.
 * Dot (DESIGN-DOT 5, "Cover cards"): square, name and count in mono capitals under the photo.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumCover(album: Album, name: String, pinned: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val corner = LocalLookTokens.current.albumCorner
    val motion = LocalMotion.current
    val interaction = remember { MutableInteractionSource() }
    val px = thumbPx(OrganizeSizes.albumThumb)
    val dot = LocalUiStyle.current.isDot
    Column(
        modifier
            .pressScale(interaction)
            // The cover's corner on top only: a large album corner would clip the count under the name.
            .clip(if (dot) RectangleShape else RoundedCornerShape(topStart = corner, topEnd = corner, bottomStart = Corners.s, bottomEnd = Corners.s))
            .combinedClickable(interaction, ripple(), onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Album options")
            .semantics(mergeDescendants = true) { contentDescription = Albums.describe(name, album.count, pinned, virtual = album.virtual) },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainer)) {
            val cover = album.cover
            if (cover != null) {
                // A new cover cross-fades in (a chosen cover, or the newest photo after a change).
                AnimatedContent(cover, transitionSpec = { motion.fadeThrough() }, contentKey = { it.id }, label = "albumCover") { shown ->
                    AsyncImage(model = MediaThumb.of(shown, px), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            } else {
                Icon(Icons.Outlined.PhotoAlbum, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
            }
            if (album.virtual) OwnAlbumBadge(Modifier.align(Alignment.TopEnd).padding(Spacing.s))
            // The plain overload: this Box sits in a Column, whose scoped AnimatedVisibility would otherwise win.
            androidx.compose.animation.AnimatedVisibility(
                visible = pinned,
                modifier = Modifier.align(Alignment.TopStart).padding(Spacing.s),
                enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = PILL_FROM_SCALE),
                exit = fadeOut(motion.effects()) + scaleOut(motion.spatialFast(), targetScale = PILL_FROM_SCALE),
            ) { Pill("Pinned") }
        }
        Text(
            dotCase(name),
            style = if (dot) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = Spacing.xs / 2, end = Spacing.xs / 2, top = Spacing.s),
        )
        Text(
            dotCase(SizeFormat.count(album.count)),
            style = if (dot) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Spacing.xs / 2),
        )
    }
}

/** Pills pop in from this scale (design 7: small parts with `spatialFast`). */
private const val PILL_FROM_SCALE = 0.6f

/** The mark of an album the user made: a small album icon on the dark capsule of the pills over photos. */
@Composable
private fun OwnAlbumBadge(modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(Color.Black.copy(alpha = if (LocalUiStyle.current.isDot) DOT_PILL_ALPHA else 0.55f), GalleryShape.full)
            .padding(OrganizeSizes.pillVertical + OrganizeSizes.hairline),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.PhotoAlbum, contentDescription = null, tint = Color.White, modifier = Modifier.size(Spacing.badgeIcon + Spacing.xs))
    }
}

@Composable
private fun AlbumPlaceholder(modifier: Modifier = Modifier) {
    val corner = LocalLookTokens.current.albumCorner
    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainer))
        Box(Modifier.padding(top = Spacing.s).fillMaxWidth(0.6f).height(Spacing.sm).clip(GalleryShape.full).background(MaterialTheme.colorScheme.surfaceContainer))
    }
}

/** White text on a black 55% capsule, for labels over photos ("Pinned", days left); Dot: mono capitals on 70%. */
@Composable
internal fun Pill(text: String, modifier: Modifier = Modifier, container: Color = Color.Black.copy(alpha = if (LocalUiStyle.current.isDot) DOT_PILL_ALPHA else 0.55f), content: Color = Color.White) {
    Text(
        dotCase(text),
        style = MaterialTheme.typography.labelSmall,
        color = content,
        maxLines = 1,
        modifier = modifier
            .background(container, GalleryShape.full)
            .padding(horizontal = Spacing.s, vertical = OrganizeSizes.pillVertical),
    )
}

/** Lets a horizontal row reach the screen edges although its parent is padded by [padding] on each side. */
internal fun Modifier.bleedHorizontally(padding: Dp): Modifier = layout { measurable, constraints ->
    val extra = padding.roundToPx() * 2
    val width = constraints.maxWidth + extra
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}

/** Corner of thumbnails in list rows (design 2.5: small thumbnails in lists are 10). */
internal val ListThumbShape = RoundedCornerShape(Corners.thumb)
