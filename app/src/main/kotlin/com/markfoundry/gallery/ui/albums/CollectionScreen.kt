package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FilterAltOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.CollectionChip
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.openInGridOrder
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** How a collection is ordered and headed (design 5.19): its sort, and the header grouping (null = no headers). */
internal fun collectionLayout(kind: CollectionKind): Pair<SortKey, Granularity?> = when (kind) {
    CollectionKind.RECENT -> SortKey.ADDED to Granularity.DAY
    CollectionKind.SCREENSHOTS -> SortKey.TAKEN to Granularity.MONTH
    CollectionKind.FAVORITES, CollectionKind.VIDEOS, CollectionKind.TRASH -> SortKey.TAKEN to null
}

/**
 * Favorites, Videos, Screenshots and Recently added (design 5.19), one screen for four kinds: the shell of album
 * detail, a single-choice chip row where it helps, and the grid. Hidden albums are left out. Trash has its own screen.
 * [onSettings] lets Screenshots toggle "Hide screenshots in timeline" (the same setting as in Settings); [onOpenRoute]
 * opens Cleanup for screenshots.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    kind: CollectionKind,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
    onSettings: (((AppSettings) -> AppSettings) -> Unit)? = null,
    onOpenRoute: (route: String) -> Unit = {},
) {
    if (kind == CollectionKind.TRASH) {
        TrashScreen(vm, settings, actions, onOpen, onBack, onOpenRoute)
        return
    }
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val allState = vm.items.collectAsStateWithLifecycle()
    val all by allState
    val (sortKey, grouping) = collectionLayout(kind)
    val base = remember(kind, all, prefs.hidden) {
        Sorting.apply(Albums.collection(kind, Albums.visibleItems(all.orEmpty(), prefs.hidden)), sortKey, descending = true)
    }
    val chips = remember(kind) { Albums.chips(kind) }
    var chipName by rememberSaveable(kind) { mutableStateOf(CollectionChip.ALL.name) }
    val chip = CollectionChip.valueOf(chipName)
    val shown = remember(base, chip) { Albums.applyChip(chip, base) }
    val gridSettings = remember(settings, kind) {
        settings.copy(sortKey = sortKey, sortDescending = true, grouping = grouping ?: settings.grouping)
    }

    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val undo = rememberTrashUndo(snackbar, actions, allState)

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            BarOrSelection(selection, shown) {
                PushedTopBar(
                    title = kind.title,
                    onBack = onBack,
                    scroll = scroll,
                    subtitle = SizeFormat.items(shown.size),
                    subtitleFade = rememberSubtitleFade(grid),
                    actions = {
                        CollectionMenu(
                            screenshots = kind == CollectionKind.SCREENSHOTS,
                            hideScreenshots = settings.hideScreenshots.takeIf { onSettings != null },
                            canSelect = shown.isNotEmpty(),
                            onSelect = { shown.firstOrNull()?.let { selection.add(it.id) } },
                            onToggleHide = { onSettings?.invoke { it.copy(hideScreenshots = !it.hideScreenshots) } },
                            onCleanUp = { onOpenRoute("cleanup/screenshots") },
                        )
                    },
                    below = if (chips.isEmpty() || base.isEmpty()) null else ({ ChipRow(chips, chip) { chipName = it.name } }),
                )
            }
        },
    ) { padding ->
        when {
            base.isEmpty() -> {
                val (icon, title, body) = emptyCopy(kind)
                EmptyState(icon, title, Modifier.padding(padding).appear(), body = body)
            }
            shown.isEmpty() -> EmptyState(
                Icons.Outlined.FilterAltOff,
                "Nothing here",
                Modifier.padding(padding).appear(),
                body = "No ${chip.label.lowercase()} in ${kind.title}.",
                actionLabel = "Show all",
                onAction = { chipName = CollectionChip.ALL.name },
            )
            else -> MediaGrid(
                items = shown,
                settings = gridSettings,
                onOpen = { openInGridOrder(shown, it, settings.gridDirection, onOpen) },
                // A new chip brings its photos in with a fade instead of a cut.
                modifier = Modifier.fadeInOnChange(chip),
                selection = selection,
                state = grid,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = barClearance() + Spacing.m),
                grouped = grouping != null,
                // The heart on every tile says nothing in Favorites.
                showFavoriteBadge = kind != CollectionKind.FAVORITES && LocalLookTokens.current.showFavoriteBadge,
                fastScroll = settings.fastScroller,
                direction = settings.gridDirection,
            )
        }
    }
    SelectionActionsHost(selection, shown, settings, actions, snackbar, onTrashed = undo::onTrashed)
}

/** The design's empty copy per kind (5.19 and 5.46). */
private fun emptyCopy(kind: CollectionKind): Triple<ImageVector, String, String?> = when (kind) {
    CollectionKind.FAVORITES -> Triple(Icons.Outlined.FavoriteBorder, "No favourites yet", "Tap the heart on a photo to keep it here.")
    CollectionKind.VIDEOS -> Triple(Icons.Outlined.Videocam, "No videos", null)
    CollectionKind.SCREENSHOTS -> Triple(Icons.Outlined.Screenshot, "No screenshots", null)
    CollectionKind.RECENT -> Triple(Icons.Outlined.Schedule, "Nothing new in the last ${Albums.RECENT_DAYS} days", null)
    CollectionKind.TRASH -> Triple(Icons.Outlined.Schedule, "Trash is empty", null)
}

/** Single-choice chips; TalkBack reads "Photos, 2 of 3" with the selected state (design 5.19). */
@Composable
private fun ChipRow(chips: List<CollectionChip>, selected: CollectionChip, onPick: (CollectionChip) -> Unit) {
    Row(
        Modifier
            .horizontalScroll(rememberScrollState())
            .selectableGroup()
            .padding(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        chips.forEachIndexed { i, c ->
            CheckChip(c == selected, onClick = { onPick(c) }, label = c.label, modifier = Modifier.semantics { stateDescription = "${i + 1} of ${chips.size}" })
        }
    }
}

@Composable
private fun CollectionMenu(
    screenshots: Boolean,
    hideScreenshots: Boolean?,
    canSelect: Boolean,
    onSelect: () -> Unit,
    onToggleHide: () -> Unit,
    onCleanUp: () -> Unit,
) {
    if (!canSelect && !screenshots) return
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (canSelect) DropdownMenuItem(text = { Text("Select") }, onClick = { open = false; onSelect() })
            if (screenshots && hideScreenshots != null) {
                DropdownMenuItem(
                    text = { Text("Hide screenshots in timeline") },
                    // Dot never fills an icon for "on" (DESIGN-DOT 3.4).
                    trailingIcon = { if (hideScreenshots) Icon(if (LocalUiStyle.current.isDot) Icons.Outlined.Check else Icons.Filled.Check, contentDescription = "On") },
                    onClick = { open = false; onToggleHide() },
                )
            }
            if (screenshots) DropdownMenuItem(text = { Text("Clean up screenshots") }, onClick = { open = false; onCleanUp() })
        }
    }
}
