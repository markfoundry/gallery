package com.markfoundry.gallery.ui.memories

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Memory
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.albums.LocalAlbumHub
import com.markfoundry.gallery.ui.albums.ScrolledSurface
import com.markfoundry.gallery.ui.albums.SelectionActionsHost
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.TileActions
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.DotFont
import com.markfoundry.gallery.ui.components.dot.DotText
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.PushedTitle
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/**
 * One memory (design 5.37): the hero (its cover at 3:2, the title in displaySmall, dates and count in bodyMedium,
 * and for a trip how far from home), then its photos in a `MediaGrid` grouped by day, oldest first, so a trip reads
 * as it happened. The title moves into the bar as the hero scrolls away. More: "Change cover" (tap a photo; Back or
 * Cancel leaves the mode), "Hide this memory", and "Add all to album..." (disabled until albums can be written).
 * Selecting works as in every grid. No slideshow in v1 (5.37). [memory] null with [resolving] shows the loading
 * layout; null otherwise means the memory is gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoryDetailScreen(
    memory: Memory?,
    resolving: Boolean,
    settings: AppSettings,
    actions: MediaActions,
    library: State<List<MediaItem>?>,
    snackbar: SnackbarHostState,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
    onHide: (Memory) -> Unit,
    onSetCover: (Memory, MediaItem) -> Unit,
    shared: SharedMemory?,
) {
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val undo = rememberTrashUndo(snackbar, actions, library)
    var picking by rememberSaveable { mutableStateOf(false) }
    val items = memory?.items.orEmpty()
    val motion = LocalMotion.current
    BackHandler(enabled = picking) { picking = false }

    val heroWidth = heroWidth()
    // The bar title fades in over the first half of the hero.
    val fadePx = with(LocalDensity.current) { heroWidth.toPx() } / MemorySizes.HERO_ASPECT / 2f
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BarOrSelection(selection, items) {
                ScrolledSurface(scroll) {
                    TopAppBar(
                        windowInsets = topBarInsets(),
                        title = {
                            // Dot: the pushed-screen title (dot type when it fits, else mono), a heading.
                            if (LocalUiStyle.current.isDot && memory != null) {
                                PushedTitle(memory.title, Modifier.graphicsLayer { alpha = titleShown(grid, fadePx) })
                            } else {
                                Text(
                                    memory?.title.orEmpty(),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.graphicsLayer { alpha = titleShown(grid, fadePx) },
                                )
                            }
                        },
                        navigationIcon = { ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack)) },
                        actions = {
                            if (memory != null) {
                                // albums3's picker, from the shell (null in previews: the entry is left out).
                                val albums = LocalAlbumHub.current
                                DetailMenu(
                                    onChangeCover = { picking = true },
                                    onHide = { onHide(memory) },
                                    onAddAll = albums?.let { hub -> { hub.addToAlbum(items) } },
                                )
                            }
                        },
                        scrollBehavior = scroll,
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize()) {
            when {
                memory != null -> MediaGrid(
                    items = items,
                    settings = remember(settings) { settings.copy(sortKey = SortKey.TAKEN, sortDescending = false, grouping = Granularity.DAY) },
                    onOpen = { i ->
                        if (picking) {
                            picking = false
                            items.getOrNull(i)?.let { onSetCover(memory, it) }
                        } else {
                            onOpen(items, i)
                        }
                    },
                    selection = selection,
                    state = grid,
                    contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = barClearance() + Spacing.m),
                    topContent = { Hero(memory, shared, heroWidth) },
                    tileActions = remember(actions, undo, settings.stripLocationOnShare) {
                        TileActions(
                            share = { actions.share(listOf(it), settings.stripLocationOnShare) },
                            trash = {
                                actions.trash(listOf(it))
                                undo.onTrashed(listOf(it))
                            },
                            setFavorite = { item, on ->
                                actions.setFavorite(listOf(item), on)
                                undo.onFavorite(listOf(item), on)
                            },
                        )
                    },
                )
                resolving -> HeroPlaceholder(Modifier.padding(top = pad.calculateTopPadding()))
                else -> EmptyState(
                    Icons.Outlined.AutoAwesome,
                    "This memory is gone",
                    Modifier.padding(pad).appear(),
                    body = "Its photos were moved, hidden or deleted.",
                    actionLabel = "Back to Memories",
                    onAction = onBack,
                )
            }
            AnimatedVisibility(
                picking,
                enter = fadeIn(motion.effects()) + slideInVertically(motion.spatial()) { -it / 2 },
                exit = fadeOut(motion.effectsFast()) + slideOutVertically(motion.spatial()) { -it / 2 },
                modifier = Modifier.padding(top = pad.calculateTopPadding() + Spacing.s, start = Spacing.screenMargin, end = Spacing.screenMargin),
            ) {
                Banner(
                    "Tap a photo to make it the cover",
                    icon = Icons.Outlined.TouchApp,
                    tone = BannerTone.NEUTRAL,
                    actions = listOf(BannerAction("Cancel") { picking = false }),
                )
            }
        }
    }
    if (memory != null) SelectionActionsHost(selection, items, settings, actions, snackbar, onTrashed = undo::onTrashed)
}

/** 0 while the hero shows, 1 once half of it has scrolled away. Read while drawing. */
private fun titleShown(grid: LazyGridState, fadePx: Float): Float =
    if (grid.firstVisibleItemIndex > 0) 1f else (grid.firstVisibleItemScrollOffset / fadePx.coerceAtLeast(1f)).coerceIn(0f, 1f)

/** The cover at 3:2 (a new cover cross-fades in), then the title, the dates and count, and a trip's distance. */
@Composable
private fun Hero(memory: Memory, shared: SharedMemory?, width: Dp) {
    val motion = LocalMotion.current
    val px = cardThumbPx(CardStyle.WIDE)
    Column(Modifier.fillMaxWidth().padding(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.s)) {
        Box(
            Modifier
                .widthIn(max = width)
                .fillMaxWidth()
                .aspectRatio(MemorySizes.HERO_ASPECT)
                .memoryBounds(shared)
                .clip(photoShape(GalleryShape.l))
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Crossfade(memory.cover, animationSpec = motion.effectsSlow(), label = "cover") { cover ->
                AsyncImage(
                    model = thumbFor(cover, px),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (LocalUiStyle.current.isDot && memory.title.length <= DotType.MAX_CHARS && DotFont.supports(memory.title)) {
            // Dot: the title in dot type (it lowers its pitch to fit, and falls back to mono by itself).
            DotText(
                memory.title,
                DotType.title,
                Modifier.padding(top = Spacing.m),
                spoken = memory.title,
                heading = true,
                fallback = MaterialTheme.typography.headlineSmall,
            )
        } else {
            Text(
                memory.title,
                style = MaterialTheme.typography.displaySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Spacing.m).semantics { heading() },
            )
        }
        Text(
            memory.detailLine,
            style = MaterialTheme.typography.bodyMedium.monoIfDot(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.xs),
        )
        memory.note?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The hero's width: the content width on a phone held upright; on a landscape or wide window it is capped so the 3:2
 * cover takes at most half the window's height and the photos stay in view.
 */
@Composable
private fun heroWidth(): Dp {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return with(density) {
        val full = window.width.toDp() - Spacing.screenMargin * 2
        minOf(full, (window.height * HERO_MAX_HEIGHT_SHARE * MemorySizes.HERO_ASPECT).toDp())
    }
}

private const val HERO_MAX_HEIGHT_SHARE = 0.5f

@Composable
private fun HeroPlaceholder(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = Spacing.screenMargin)) {
        Box(
            Modifier
                .widthIn(max = heroWidth())
                .fillMaxWidth()
                .aspectRatio(MemorySizes.HERO_ASPECT)
                .background(MaterialTheme.colorScheme.surfaceContainer, photoShape(GalleryShape.l)),
        )
        TitlePlaceholder(Modifier.padding(top = Spacing.s))
    }
}

/** More: Change cover, Hide this memory, Add all to album... (design 5.37). */
@Composable
private fun DetailMenu(onChangeCover: () -> Unit, onHide: () -> Unit, onAddAll: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Change cover") },
                leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                onClick = {
                    open = false
                    onChangeCover()
                },
            )
            DropdownMenuItem(
                text = { Text(HIDE) },
                leadingIcon = { Icon(Icons.Outlined.VisibilityOff, contentDescription = null) },
                onClick = {
                    open = false
                    onHide()
                },
            )
            if (onAddAll != null) {
                DropdownMenuItem(
                    text = { Text("Add all to album...") },
                    leadingIcon = { Icon(Icons.Outlined.LibraryAdd, contentDescription = null) },
                    onClick = {
                        open = false
                        onAddAll()
                    },
                )
            }
        }
    }
}
