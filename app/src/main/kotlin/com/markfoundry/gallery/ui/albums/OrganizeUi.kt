package com.markfoundry.gallery.ui.albums

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.ui.components.dot.PushedTitle
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.PeopleRuntime
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.LocalBarHost
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.SelectionCount
import com.markfoundry.gallery.ui.components.SelectionState
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import com.markfoundry.gallery.vault.VaultState
import com.markfoundry.gallery.vault.android.VaultHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sizes the design names for organize screens that are not on the shared spacing or shape scales (design 5.16 to
 * 5.22). Kept here, in one place, so screens use names instead of numbers.
 */
internal object OrganizeSizes {
    /** Collections row cards are 104 dp squares. */
    val collectionCard: Dp = 104.dp
    /** The album options sheet header cover. */
    val sheetCover: Dp = 56.dp
    /** Thumbnails in list rows (hidden albums, folder picker). */
    val listThumb: Dp = 48.dp
    /** Row gap of the Library album grid. */
    val albumRowGap: Dp = 14.dp
    /** The subtitle under a pushed screen's title fades out over this much scroll (design 6.1). */
    val subtitleFade: Dp = 32.dp
    /** The search bar is 56 dp high (design 5.21). */
    val searchBar: Dp = 56.dp
    /** Width of the Library's expanded title over the collapsed bar (96 = 64 + 32). */
    val largeTitleExtra: Dp = Spacing.xl
    /** Album covers in the Library grid are about this wide (two columns on a phone): the thumbnail size asked for. */
    val albumThumb: Dp = 192.dp
    /** An empty state inside a scrolling list gets at most this much height (it scrolls inside when text is huge). */
    val emptyInList: Dp = 400.dp
    /** The days-left and "Pinned" pills sit this far in from the tile edge (design 2.9). */
    val pillInset: Dp = 5.dp
    /** Vertical padding inside small pills. */
    val pillVertical: Dp = 3.dp
    /** A selected tile's ring is 3 dp wide at a 3 dp offset; its check is 22 dp, an unselected ring 20 dp with a 2 dp stroke (2.9). */
    val ringWidth: Dp = 3.dp
    val checkSize: Dp = 22.dp
    val ringSize: Dp = 20.dp
    val ringStroke: Dp = 2.dp
    val hairline: Dp = 1.dp
    /** Level 3 of design 2.7, as the foundation's toolbars use it. */
    val toolbarShadow: Dp = com.markfoundry.gallery.ui.components.FLOATING_SHADOW
}

/** A message for the Library from a screen that is closing (hiding an album returns to Library with Undo). */
@Immutable
data class OrganizeNotice(val message: String, val actionLabel: String? = null, val action: (() -> Unit)? = null, val id: Long = System.nanoTime())

/** Snackbars that outlive the screen that caused them: the Library collects and shows them. */
object OrganizeNotices {
    private val state = MutableStateFlow<OrganizeNotice?>(null)
    val flow: StateFlow<OrganizeNotice?> = state.asStateFlow()

    fun post(notice: OrganizeNotice) {
        state.value = notice
    }

    /** Takes [notice] off the queue once shown (a newer one stays). */
    fun consumed(notice: OrganizeNotice) {
        state.compareAndSet(notice, null)
    }
}

/** The system thumbnail of [item] filling its box, on the tonal placeholder (design 2.9). */
@Composable
fun CoverThumb(item: MediaItem?, sizePx: Int, shape: Shape, modifier: Modifier = Modifier) {
    Box(modifier.graphicsLayer { clip = true; this.shape = shape }.background(MaterialTheme.colorScheme.surfaceContainer)) {
        if (item != null) {
            AsyncImage(model = MediaThumb(item.uri, sizePx), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Pixels for a square thumbnail [size] dp wide, at least 96 so tiny covers stay sharp enough. */
@Composable
fun thumbPx(size: Dp): Int = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(96)

/** How far the subtitle has faded (1 = gone) after the grid scrolled (design 6.1: over the first 32 dp). */
@Composable
fun rememberSubtitleFade(state: LazyGridState): () -> Float {
    val fadePx = with(LocalDensity.current) { OrganizeSizes.subtitleFade.toPx() }
    val fade by remember(state, fadePx) {
        derivedStateOf { if (state.firstVisibleItemIndex > 0) 1f else (state.firstVisibleItemScrollOffset / fadePx).coerceIn(0f, 1f) }
    }
    return { fade }
}

/**
 * A pushed screen's bar (design 6.1 `PushedTopBar`): back arrow, titleLarge, an optional bodySmall subtitle that fades
 * out over the first 32 dp of scroll, then the actions, and an optional row [below] it (filter chips). Bar and row sit
 * on the canvas colour together and take `surfaceContainer` together, in 150 ms, when content scrolls under them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PushedTopBar(
    title: String,
    onBack: () -> Unit,
    scroll: TopAppBarScrollBehavior,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleFade: () -> Float = { 0f },
    actions: @Composable RowScope.() -> Unit = {},
    below: (@Composable () -> Unit)? = null,
) {
    ScrolledSurface(scroll, modifier) {
        TopAppBar(
            title = {
                Column {
                    PushedTitle(title)
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer { alpha = 1f - subtitleFade() },
                        )
                    }
                }
            },
            navigationIcon = { ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack)) },
            actions = actions,
            scrollBehavior = scroll,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
        )
        below?.invoke()
    }
}

/** The canvas colour, or `surfaceContainer` once content scrolls under it (design 2.7), for a bar and what hangs under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScrolledSurface(scroll: TopAppBarScrollBehavior, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val scrolled by remember(scroll) { derivedStateOf { scroll.state.overlappedFraction > 0.01f } }
    val color by animateColorAsState(
        if (scrolled) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.background,
        LocalMotion.current.effects(),
        label = "barContainer",
    )
    Column(modifier.fillMaxWidth().background(color)) { content() }
}

/**
 * The contextual bar while photos are selected (design 5.6): close, "{n} selected" (the count rolls, and TalkBack
 * hears it change), and "Select all" or "Select none".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionTopBar(selection: SelectionState, items: List<MediaItem>, modifier: Modifier = Modifier) {
    val all by remember(selection, items) { derivedStateOf { selection.isAllSelected(items) } }
    TopAppBar(
        title = { SelectionCount(selection, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
        navigationIcon = { ToolbarIconButton(ToolbarAction("Clear selection", Icons.Outlined.Close, selection::clear)) },
        actions = {
            TextButton(onClick = { if (all) selection.clear() else selection.selectAll(items) }) {
                Text(dotCase(if (all) "Select none" else "Select all"))
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier,
    )
}

/** The screen's own bar, or the selection bar while anything is selected, with the design's 150 ms cross-fade. */
@Composable
fun BarOrSelection(selection: SelectionState, items: List<MediaItem>, bar: @Composable () -> Unit) {
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val motion = LocalMotion.current
    AnimatedContent(selecting, transitionSpec = { motion.fadeThrough() }, label = "selectionBar") { on ->
        if (on) SelectionTopBar(selection, items) else bar()
    }
}

/**
 * The floating selection toolbar for library grids (design 5.6), shown in the shell's bottom slot while anything is
 * selected: Share, then Add to album, Favourite, Move to Trash, and More (Move to Vault, Details). Add to album and
 * Move to Vault come with later steps and show disabled. Every write goes through [actions].
 */
@Composable
fun SelectionActionsHost(
    selection: SelectionState,
    items: List<MediaItem>,
    settings: AppSettings,
    actions: MediaActions,
    snackbar: SnackbarHostState,
    onTrashed: (List<MediaItem>) -> Unit,
) {
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    val key = remember { Any() }
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val allFavorite by remember(items, selection) {
        derivedStateOf { selection.ids.isNotEmpty() && items.none { it.id in selection.ids && !it.favorite } }
    }
    var confirmShare by remember { mutableStateOf<List<MediaItem>?>(null) }
    var details by remember { mutableStateOf<List<MediaItem>?>(null) }

    fun share(chosen: List<MediaItem>) = actions.share(chosen, settings.stripLocationOnShare)

    BarToolbar(key, visible = selecting) {
        SelectionToolbar(
            primary = ToolbarAction("Share", Icons.Outlined.Share, {
                val chosen = selection.selected(items)
                if (chosen.size > SHARE_WARN_OVER) confirmShare = chosen else share(chosen)
            }),
            actions = listOf(
                ToolbarAction("Add to album", Icons.Outlined.LibraryAdd, {}, enabled = false),
                ToolbarAction(if (allFavorite) "Remove from Favorites" else "Add to Favorites", if (allFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, {
                    val chosen = selection.selected(items)
                    val on = !allFavorite
                    actions.setFavorite(chosen, on)
                    haptics.perform(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                    scope.launch { snackbar.showSnackbar(if (on) "Added to Favorites" else "Removed from Favorites") }
                }),
                ToolbarAction("Move to Trash", Icons.Outlined.Delete, {
                    val chosen = selection.selected(items)
                    actions.trash(chosen)
                    selection.clear()
                    onTrashed(chosen)
                }),
                // vault3: Move to Vault hands the selection to the vault, which opens to finish it.
                ToolbarAction("Move to Vault", Icons.Outlined.Lock, {
                    actions.moveToVault(selection.selected(items))
                    selection.clear()
                }),
                ToolbarAction("Details", Icons.Outlined.Info, { details = selection.selected(items) }),
            ),
        )
    }

    confirmShare?.let { chosen ->
        AlertDialog(
            onDismissRequest = { confirmShare = null },
            title = { Text("Share ${SizeFormat.items(chosen.size)}?") },
            text = { Text("Some apps cannot receive this many at once.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmShare = null
                    share(chosen)
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { confirmShare = null }) { Text("Cancel") } },
        )
    }
    details?.let { chosen ->
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text(SizeFormat.items(chosen.size)) },
            text = { Text("${SizeFormat.bytes(chosen.sumOf { it.sizeBytes })} on this phone") },
            confirmButton = { TextButton(onClick = { details = null }) { Text("Close") } },
        )
    }
}

/** Over this many items, sharing asks first (design 5.6). */
private const val SHARE_WARN_OVER = 100

/** Bottom padding that lets a list scroll clear of whatever floats in the shell's bottom slot. */
@Composable
fun barClearance(): Dp = LocalBarHost.current.clearance

/** Snackbars sit just above the floating bar or toolbar (design 6.6). */
@Composable
fun Modifier.aboveBar(): Modifier = padding(bottom = (barClearance() - Spacing.xs).coerceAtLeast(0.dp))

/**
 * A segmented-list row (design 6.5) with a picture at the start instead of an icon well: hidden albums, folder
 * pickers. Same container, corners, padding and minimum height as `SegmentedListItem`.
 */
@Composable
fun ThumbRow(
    headline: String,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leading: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Surface(onClick = onClick, shape = shape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            leading()
            Column(Modifier.weight(1f)) {
                Text(headline, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (supporting != null) {
                    Text(supporting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            trailing?.invoke()
        }
    }
}

/** Whether People is turned on (its own consent file, read off the main thread); null until known. */
@Composable
fun rememberPeopleOn(): Boolean? {
    val context = LocalContext.current
    val on by produceState<Boolean?>(null, context) {
        val people = withContext(Dispatchers.IO) { PeopleRuntime.get(context) }
        people.prefs.flow.collect { value = it.enabled }
    }
    return on
}

/** Whether a vault exists on this phone (never what is in it); null until known. */
@Composable
fun rememberVaultSetUp(): Boolean? {
    val context = LocalContext.current
    val setUp by produceState<Boolean?>(null, context) {
        val vault = withContext(Dispatchers.IO) { VaultHolder.get(context) }
        vault.state.collect { value = it != VaultState.NotSetUp }
    }
    return setUp
}

/** One part of a screen swapped for another: the old fades out as the new fades in (design 7, `effects`). */
fun MotionTokens.fadeThrough(): ContentTransform = fadeIn(effects()) togetherWith fadeOut(effects())

/** Scale an empty state or a newly shown part starts from as it appears. */
internal const val APPEAR_SCALE = 0.96f

/** Check marks pop in from half size (design 7.5). */
internal const val CHECK_FROM_SCALE = 0.5f

/**
 * Fades in and settles from [fromScale] when it first shows (empty states, a check mark, a section that was not
 * there): `effects` for the fade, `spatial` (or `spatialFast` for small parts) for the scale. Reduced motion keeps
 * only a short fade. Reads its values in the layer, so nothing recomposes per frame.
 */
@Composable
fun Modifier.appear(fromScale: Float = APPEAR_SCALE, small: Boolean = false): Modifier {
    val motion = LocalMotion.current
    val alpha = remember { Animatable(0f) }
    val scale = remember { Animatable(if (motion.reduced) 1f else fromScale) }
    LaunchedEffect(Unit) {
        launch { alpha.animateTo(1f, motion.effects()) }
        scale.animateTo(1f, if (small) motion.spatialFast() else motion.spatial())
    }
    return graphicsLayer {
        this.alpha = alpha.value
        scaleX = scale.value
        scaleY = scale.value
    }
}

/**
 * Fades the content in again each time [key] changes after the first show: a grid whose items were swapped (a chip,
 * a new query) arrives instead of cutting. Cancelled and restarted by the next change; never blocks input.
 */
@Composable
fun Modifier.fadeInOnChange(key: Any?): Modifier {
    val motion = LocalMotion.current
    val alpha = remember { Animatable(1f) }
    val first = remember { key }
    var changed by remember { mutableStateOf(false) }
    LaunchedEffect(key) {
        if (!changed && key == first) return@LaunchedEffect
        changed = true
        alpha.snapTo(0f)
        alpha.animateTo(1f, motion.effects())
    }
    return graphicsLayer { this.alpha = alpha.value }
}

/** Insert, remove and reorder motion for a lazy grid item (design 7.8): fade with `effects`, move with `spatial`. */
@Composable
fun LazyGridItemScope.itemMotion(): Modifier {
    val motion = LocalMotion.current
    return Modifier.animateItem(motion.effects(), motion.spatial(IntOffset.VisibilityThreshold), motion.effects())
}

/** The same for a lazy row or column item. */
@Composable
fun LazyItemScope.itemMotion(): Modifier {
    val motion = LocalMotion.current
    return Modifier.animateItem(motion.effects(), motion.spatial(IntOffset.VisibilityThreshold), motion.effects())
}

/**
 * A filter chip with a check while selected (design 5.19, 5.21, 5.22): the width eases as the check comes and goes,
 * and the check pops in.
 */
@Composable
fun CheckChip(selected: Boolean, onClick: () -> Unit, label: String, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = if (selected) {
            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize).appear(CHECK_FROM_SCALE, small = true)) }
        } else {
            null
        },
        shape = GalleryShape.m,
        modifier = modifier.animateContentSize(motion.spatialFast(IntSize.VisibilityThreshold)),
    )
}

/** Counters roll up when the number grows and down when it shrinks (design 7.8). */
internal fun rollsUp(from: Int, to: Int): Boolean = to > from

/**
 * A number that rolls when it changes (design 7.8: slide half a line plus a fade, `effects`); a plain fade under
 * reduced motion. [content] draws the text for a count.
 */
@Composable
fun RollingCount(count: Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    val motion = LocalMotion.current
    AnimatedContent(
        targetState = count,
        transitionSpec = {
            if (motion.reduced) {
                motion.fadeThrough()
            } else {
                val up = rollsUp(initialState, targetState)
                (slideInVertically(motion.spatialFast()) { if (up) it / 2 else -it / 2 } + fadeIn(motion.effects()))
                    .togetherWith(slideOutVertically(motion.spatialFast()) { if (up) -it / 2 else it / 2 } + fadeOut(motion.effects()))
                    .using(SizeTransform(clip = false))
            }
        },
        modifier = modifier,
        label = "rollingCount",
    ) { content(it) }
}
