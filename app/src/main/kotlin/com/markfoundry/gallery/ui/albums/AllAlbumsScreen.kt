package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.AlbumSort
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.privacy.rememberRevealGate
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.Spacing

/** The All albums screen's title, and its heading over the grid. */
internal const val ALL_ALBUMS_TITLE = "Albums"
internal const val ALL_ALBUMS_HEADING = "All albums"

/**
 * All albums (route `albums/all`, opened by See all under the Photos tab's Albums): every device folder and album of
 * the user's own, pinned ones first, as the Library tab listed them, with Sort and New album, then a link to hidden
 * albums. Long press an album for its options. A screen pushed on the Photos tab: Back returns there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllAlbumsScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpenAlbum: (key: String) -> Unit,
    onOpenRoute: (route: String) -> Unit,
    onBack: () -> Unit,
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
    val arranged = remember(albums, prefs) { Albums.arrange(albums, prefs) }
    // The album list is derived from the library a moment after it loads: placeholders, not "No albums yet".
    val loading = folders.isEmpty() && !all.isNullOrEmpty()

    val tokens = LocalLookTokens.current
    val haptics = LocalHaptics.current
    val snackbar = remember { SnackbarHostState() }
    val undoTrash = rememberTrashUndo(snackbar, actions, allState)
    val notify = rememberAlbumNotify(snackbar)
    // statsblur: showing a blurred folder again leans on the Vault's lock when there is one.
    val revealGate = rememberRevealGate(onOpenVault = { onOpenRoute(Route.VAULT) }, say = { notify(it, null) })
    // Hiding or deleting an album from its own screen comes back here with Undo.
    ShowOrganizeNotices(notify)
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    var sheetKey by remember { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = { PushedTopBar(ALL_ALBUMS_TITLE, onBack, scroll) },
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
            fullSpan("albums-header") {
                AlbumsHeader(
                    ALL_ALBUMS_HEADING,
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
            if (arranged.hidden.isNotEmpty()) {
                fullSpan("hidden") { HiddenAlbumsRow(onOpen = { onOpenRoute(Route.HIDDEN_ALBUMS) }, Modifier.padding(top = Spacing.s)) }
            }
        }
    }

    AlbumOptionsHost(sheetKey, vm, settings, actions, undoTrash, revealGate, notify, onDismiss = { sheetKey = null })
}

private fun LazyGridScope.fullSpan(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { Box(itemMotion()) { content() } }

/** The row's words: how many albums are hidden is not shown on Photos or All albums (review tabs-a P2-3). */
internal const val HIDDEN_ALBUMS_ROW = "Hidden albums"

/** The way to the hidden albums (design 5.18), under All albums and the Photos tab's Albums. */
@Composable
internal fun HiddenAlbumsRow(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    SegmentedListItem(
        headline = HIDDEN_ALBUMS_ROW,
        shape = GalleryShape.l,
        icon = Icons.Outlined.VisibilityOff,
        onClick = onOpen,
        trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        modifier = modifier,
    )
}

/** A heading with Sort (when there is more than one album to sort) and New album "+" at its end. */
@Composable
internal fun AlbumsHeader(title: String, sort: AlbumSort, showSort: Boolean, onNewAlbum: (() -> Unit)?, onSort: (AlbumSort) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
        // Dot: the section title in dot type (DESIGN-DOT 3.2, dot.header); otherwise titleMedium.
        DotHeading(title, Modifier.weight(1f))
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

/** The "+" beside Sort under All albums (the test tag of its button). */
internal const val NEW_ALBUM_TAG = "albums-new-album-btn"
