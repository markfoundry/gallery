package com.markfoundry.gallery.ui.cleanup

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.CleanupReport
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.domain.LargeSort
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.albums.CheckChip
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.ScrolledSurface
import com.markfoundry.gallery.ui.albums.aboveBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.FilterChip
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.theme.isDot

/**
 * Screenshots, Large files and Blurry (design 5.36): three review lists on one layout. Screenshots and Blurry are
 * [MediaGrid]s with 3 columns on a phone (screenshots fit, not cropped, on `surfaceContainer`), in the design's groups
 * ("Older than a year", "This year", "This month"; "Very blurry", "Slightly blurry"), whose header circles select a
 * group; Large files is a list of 88 dp rows with a sort chip and type chips. Nothing is pre-selected. Tap toggles;
 * long press opens the compare view. The selection works as in every grid (5.6: the bar becomes "{n} selected",
 * Back clears it), and the floating button moves the selection to Trash with Undo. Blurry keeps its disclaimer
 * pinned under the title.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReviewListScreen(
    kind: CleanupKind,
    report: CleanupReport?,
    settings: AppSettings,
    actions: MediaActions,
    library: () -> List<MediaItem>?,
    onPlay: ((MediaItem) -> Unit)?,
    onBack: () -> Unit,
) {
    val ready = report != null && kind in report.ready
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val undo = rememberCleanupUndo(snackbar, actions, library)
    val haptics = LocalHaptics.current
    val selection = rememberSelectionState()
    var sortName by rememberSaveable { mutableStateOf(LargeSort.LARGEST.name) }
    var videos by rememberSaveable { mutableStateOf(false) }
    var photos by rememberSaveable { mutableStateOf(false) }
    val filter = LargeFilter(LargeSort.valueOf(sortName), videos, photos)
    val now = remember(report) { System.currentTimeMillis() }

    // Everything this kind lists, and what is on screen (the type chips narrow Large files).
    val all = remember(report, kind) {
        when {
            report == null -> emptyList()
            kind == CleanupKind.SCREENSHOTS -> report.screenshots
            kind == CleanupKind.LARGE -> report.large
            else -> report.blurry.map { it.item }
        }
    }
    val sections = remember(report, kind, now) {
        when {
            report == null || kind == CleanupKind.LARGE -> null
            kind == CleanupKind.SCREENSHOTS -> CleanupSections.screenshots(report.screenshots, now)
            else -> CleanupSections.blurry(report.blurry)
        }
    }
    val shown = remember(all, sections, filter) { sections?.items ?: filter.apply(all) }
    // A selection survives a chip change, but the button moves only what is on screen.
    LaunchedEffect(all) { selection.retain(all) }
    val chosen by remember(selection, shown) { derivedStateOf { selection.selected(shown) } }
    var compareAt by rememberSaveable { mutableIntStateOf(-1) }
    val toolbarKey = remember { Any() }

    // MediaGrid clears its selection on Back by itself; the Large files list does it here (4.4).
    BackHandler(enabled = kind == CleanupKind.LARGE && selection.active) { selection.clear() }

    fun trash(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val before = selection.ids
        actions.trash(items)
        undo.onTrashed(items) { selection.set(before) }
    }

    fun compare(index: Int) {
        compareAt = index
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            ScrolledSurface(scroll) {
                BarOrSelection(selection, shown) {
                    PushedTopBar(
                        kind.title,
                        onBack,
                        scroll,
                        subtitle = if (ready && all.isNotEmpty()) CleanupText.listSubtitle(all) else null,
                        actions = {
                            if (shown.isNotEmpty()) {
                                Menu(
                                    listOf(
                                        ToolbarAction("Select all", Icons.Outlined.DoneAll, { selection.selectAll(shown) }),
                                        ToolbarAction("Clear selection", Icons.Outlined.ClearAll, selection::clear, enabled = selection.active),
                                    ),
                                )
                            }
                        },
                    )
                }
                // Under the bar whether or not anything is selected (5.36: the disclaimer must stay visible).
                if (kind == CleanupKind.BLURRY) Disclaimer()
                // How the list is used, until the first photo is chosen: a tap selects, a long press looks closer.
                if (ready && all.isNotEmpty() && !selection.active) SelectHint()
                if (kind == CleanupKind.LARGE && ready && all.isNotEmpty()) {
                    LargeChips(
                        filter,
                        onSort = { sortName = it.name },
                        onVideos = { videos = !videos },
                        onPhotos = { photos = !photos },
                    )
                }
            }
        },
    ) { padding ->
        val motion = LocalMotion.current
        val bottom = barClearance() + Spacing.m
        AnimatedContent(
            targetState = when {
                !ready -> ListState.LOADING
                all.isEmpty() -> ListState.EMPTY
                else -> ListState.ITEMS
            },
            transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
            label = "list",
        ) { state ->
            when (state) {
                ListState.LOADING -> ListSkeleton(kind, Modifier.padding(top = padding.calculateTopPadding()))
                ListState.EMPTY -> EmptyState(
                    when (kind) {
                        CleanupKind.SCREENSHOTS -> Icons.Outlined.Screenshot
                        CleanupKind.LARGE -> Icons.Outlined.VideoFile
                        else -> Icons.Outlined.BlurOn
                    },
                    when (kind) {
                        CleanupKind.SCREENSHOTS -> "No screenshots"
                        CleanupKind.LARGE -> "No large files"
                        else -> "No blurry photos found"
                    },
                    Modifier.padding(padding).appear(),
                    body = if (kind == CleanupKind.LARGE) THRESHOLDS else null,
                )
                ListState.ITEMS -> if (sections != null) {
                    ReviewTokens(kind) {
                        MediaGrid(
                            items = sections.items,
                            settings = settings,
                            // 5.36: tap toggles (MediaGrid toggles by itself once something is selected).
                            onOpen = { i -> sections.items.getOrNull(i)?.let { selection.toggle(it.id) } },
                            selection = selection,
                            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = bottom),
                            grouped = false,
                            sectionRows = sections.rows,
                            onLongPress = ::compare,
                        )
                    }
                } else {
                    LargeList(
                        items = shown,
                        isSelected = { selection.contains(it) },
                        onToggle = { selection.toggle(it.id) },
                        onCompare = { i ->
                            haptics.perform(HapticFeedbackType.LongPress)
                            compare(i)
                        },
                        contentPadding = PaddingValues(
                            start = Spacing.screenMargin,
                            end = Spacing.screenMargin,
                            top = padding.calculateTopPadding() + Spacing.s,
                            bottom = bottom,
                        ),
                    )
                }
            }
        }
    }

    BarToolbar(toolbarKey, visible = chosen.isNotEmpty() && compareAt < 0) {
        MoveToTrashToolbar(chosen.size, chosen.sumOf { it.sizeBytes }) { trash(chosen) }
    }

    ComparePager(
        request = if (compareAt in shown.indices) CompareRequest(shown, compareAt) else null,
        onClose = { compareAt = -1 },
        onPlay = onPlay,
    ) { item ->
        CompareSelectButton(selection.contains(item.id)) { selection.toggle(item.id) }
    }
}

/**
 * The button under a photo in the compare view: "Select for Trash", or once it is selected "Selected for Trash".
 * Standard: a tonal button when selected, a filled one when not. Dot: the filled (inverted) button says it is
 * selected and the outlined one says it can be, since Dot's tonal button is outlined too.
 */
@Composable
private fun CompareSelectButton(on: Boolean, onClick: () -> Unit) {
    val dot = LocalUiStyle.current.isDot
    val padding = ButtonDefaults.ButtonWithIconContentPadding
    val content: @Composable RowScope.() -> Unit = {
        Icon(if (on && !dot) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Text(dotCase(if (on) "Selected for Trash" else "Select for Trash"), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
    }
    when {
        on && dot -> Button(onClick = onClick, contentPadding = padding, content = content)
        on -> FilledTonalButton(onClick = onClick, contentPadding = padding, content = content)
        dot -> OutlinedButton(onClick = onClick, contentPadding = padding, content = content)
        else -> Button(onClick = onClick, contentPadding = padding, content = content)
    }
}

private enum class ListState { LOADING, EMPTY, ITEMS }

/** 5.36's thresholds, said where the list is empty. */
private const val THRESHOLDS = "Videos over 100 MB and photos over 15 MB show here."

/**
 * The review grids' own Look: 3 columns on a phone held upright (two more on wider windows), no Magazine lead photo,
 * and screenshots fit inside their cells on `surfaceContainer` instead of being cropped (5.36).
 */
@Composable
private fun ReviewTokens(kind: CleanupKind, content: @Composable () -> Unit) {
    val tokens = LocalLookTokens.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val wide = landscape || LocalWidthClass.current != WidthClass.COMPACT
    val review = remember(tokens, kind, wide) {
        tokens.copy(
            columns = if (wide) REVIEW_COLUMNS + 2 else REVIEW_COLUMNS,
            tileFit = kind == CleanupKind.SCREENSHOTS || tokens.tileFit,
            tileAspect = 1f,
            sectionLead = false,
        )
    }
    CompositionLocalProvider(LocalLookTokens provides review, content = content)
}

private const val REVIEW_COLUMNS = 3

/** "Tap to select. Press and hold to look closer." under the title while nothing is selected: the lists have no checkboxes to say it. */
@Composable
private fun SelectHint() {
    Text(
        CleanupText.SELECT_HINT,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.s),
    )
}

/** "Blur is estimated. Check before removing." under the title (5.36). */
@Composable
private fun Disclaimer() {
    Row(
        Modifier.fillMaxWidth().padding(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(Spacing.m + Spacing.xs / 2))
        Text("Blur is estimated. Check before removing.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "Largest first" / "Oldest first" and the [Videos] [Photos] chips (5.36); the row scrolls at large text sizes. */
@Composable
private fun LargeChips(filter: LargeFilter, onSort: (LargeSort) -> Unit, onVideos: () -> Unit, onPhotos: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FilterChip(
                selected = false,
                onClick = { menu = true },
                label = { Text(dotCase(filter.sort.label), maxLines = 1) },
                trailingIcon = { Icon(if (LocalUiStyle.current.isDot) Icons.Outlined.ArrowDropDown else Icons.Filled.ArrowDropDown, contentDescription = null) },
                shape = GalleryShape.m,
                modifier = Modifier.semantics { stateDescription = "Sorted ${filter.sort.label.lowercase()}" },
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (sort in LargeSort.entries) {
                    DropdownMenuItem(
                        text = { Text(sort.label) },
                        leadingIcon = if (sort == filter.sort) {
                            { Icon(if (LocalUiStyle.current.isDot) Icons.Outlined.CheckCircle else Icons.Filled.CheckCircle, contentDescription = null) }
                        } else {
                            null
                        },
                        onClick = {
                            menu = false
                            onSort(sort)
                        },
                    )
                }
            }
        }
        CheckChip(filter.videos, onVideos, "Videos")
        CheckChip(filter.photos, onPhotos, "Photos")
    }
}

/** Large files rows: rows leaving the list collapse with `animateItem` (5.36). */
@Composable
private fun LargeList(
    items: List<MediaItem>,
    isSelected: (Long) -> Boolean,
    onToggle: (MediaItem) -> Unit,
    onCompare: (Int) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        itemsIndexed(items, key = { _, it -> it.id }, contentType = { _, _ -> "large" }) { i, item ->
            LargeRow(
                item = item,
                shape = segmentShape(i, items.size),
                selected = isSelected(item.id),
                onToggle = { onToggle(item) },
                onCompare = { onCompare(i) },
                modifier = itemMotion(),
            )
        }
    }
}

/**
 * An 88 dp row (5.36): 72 dp thumbnail with 12 dp corners, the name, "412 MB, 3:41, 4K", "11 Aug 2026, Camera" and a
 * trailing check circle. The whole row is one checkbox for TalkBack with everything on it in its description.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LargeRow(
    item: MediaItem,
    shape: androidx.compose.ui.graphics.Shape,
    selected: Boolean,
    onToggle: () -> Unit,
    onCompare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val description = CleanupText.largeRow(item, selected)
    // Dot: a row of one outlined group (no fill, the group's outline and a dotted divider above), not a tonal row.
    val dot = LocalUiStyle.current.isDot
    val rowShape = if (dot) shape.forDot() else shape
    Surface(
        shape = rowShape,
        color = if (dot) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .then(if (dot) Modifier.dotSegmentOutline(shape) else Modifier)
            .pressScale(interaction)
            .clip(rowShape)
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(),
                onLongClickLabel = "Compare",
                onClick = onToggle,
                onLongClick = onCompare,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = description
                role = Role.Checkbox
                toggleableState = ToggleableState(selected)
            },
    ) {
        Row(
            Modifier
                .heightIn(min = CleanupSpec.largeRow)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.s)
                .clearAndSetSemantics {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            CleanupThumb(item, CleanupSpec.rowThumb, RoundedCornerShape(Corners.s))
            Column(Modifier.weight(1f)) {
                // Dot: the file name and its numbers are values, so mono.
                Text(item.name, style = MaterialTheme.typography.bodyLarge.monoIfDot(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(CleanupText.largeDetails(item), style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(CleanupText.largeWhere(item), style = MaterialTheme.typography.bodySmall.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            RowCheck(selected, Modifier.padding(Spacing.sm))
        }
    }
}

/** Placeholders in the final layout while the category is still being checked (5.36: "Loading: skeletons"). */
@Composable
private fun ListSkeleton(kind: CleanupKind, modifier: Modifier = Modifier) {
    if (kind == CleanupKind.LARGE) {
        Column(modifier.fillMaxSize().padding(horizontal = Spacing.screenMargin, vertical = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
            val dot = LocalUiStyle.current.isDot
            repeat(SKELETON_ROWS) { i ->
                val rowShape = segmentShape(i, SKELETON_ROWS)
                val row = Modifier.fillMaxWidth().heightIn(min = CleanupSpec.largeRow)
                // Dot: the final layout is an outlined group, so the skeleton is its outline.
                if (dot) Box(row.dotSegmentOutline(rowShape)) else Placeholder(row, rowShape)
            }
        }
    } else {
        val tokens = LocalLookTokens.current
        LazyVerticalGrid(
            GridCells.Fixed(REVIEW_COLUMNS),
            modifier.fillMaxSize(),
            contentPadding = PaddingValues(tokens.gridEdge),
            verticalArrangement = Arrangement.spacedBy(tokens.gap),
            horizontalArrangement = Arrangement.spacedBy(tokens.gap),
            userScrollEnabled = false,
        ) {
            items(SKELETON_TILES) { Placeholder(Modifier.aspectRatio(1f), RoundedCornerShape(tokens.tileCorner)) }
        }
    }
}

private const val SKELETON_ROWS = 6
private const val SKELETON_TILES = 18
