package com.markfoundry.gallery.ui.components

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.request.ImageRequest
import com.markfoundry.gallery.ui.components.dot.rememberHeaderReveal
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.traced
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.domain.SectionText
import com.markfoundry.gallery.domain.ZoomLadder
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.isDot
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Actions TalkBack offers on every tile besides open and select (design 8: nothing needs a long press). */
@Immutable
class TileActions(
    val share: (MediaItem) -> Unit,
    val trash: (MediaItem) -> Unit,
    val setFavorite: (MediaItem, favorite: Boolean) -> Unit,
)

/**
 * Tiles of items that are not in the system library (the Vault, design 5.31): [image] points each tile's request at
 * its picture (instead of the system thumbnail), [describe] is what TalkBack says for it. [loader] is the loader that
 * draws them when the source keeps its pictures out of the app's shared thumbnail cache (the Cloud library: its own
 * memory cache, no disk cache); null is the app's own. [actions] are the source's own TalkBack actions for a tile (the Cloud
 * library's Restore and Info), added to the grid's.
 */
@Immutable
class TileSource(
    val image: ImageRequest.Builder.(item: MediaItem, sizePx: Int) -> ImageRequest.Builder,
    val describe: (MediaItem) -> String,
    val loader: ImageLoader? = null,
    val actions: (MediaItem) -> List<CustomAccessibilityAction> = { emptyList() },
)

/** Edge auto-scroll while drag-selecting (design 7.5): a 64 dp band, up to 1,600 dp/s. */
private val AutoScrollZone = 64.dp
private val AutoScrollMax = 1_600.dp
private const val PINNED_ALPHA = 0.94f

/**
 * The grid every screen uses (Photos, albums, collections, search, people, cleanup, vault, memories).
 *
 * [items] must be in display order; [onOpen] receives the index into that same list, so the viewer can page through
 * exactly what is on screen. Everything visual comes from `LocalLookTokens` (columns, gap, corner, edge, tile shape,
 * headers, badges), so a screen can give itself its own Look by providing other tokens. Headers appear when
 * [grouped] and the list really is sorted by a date; with `stickyHeaders` the current one stays pinned under the
 * top bar. [topContent] (memory strip, banners) scrolls with the grid above the first section, [endContent] (the Photos
 * tab's Albums) after the last; the lazy grid composes it only when it lays that line out, so what it reads is read then.
 *
 * Tap opens (or toggles while selecting); long press starts a selection and dragging after it selects a range,
 * scrolling near the bars (`dragSelect`). A long press on a header opens the grouping menu when [onSettings] is
 * given. Pinch steps through the zoom ladder; with [onSettings] the new count is saved for this window, without it
 * the change lasts for this screen. Back clears a selection first. A fast scroller appears on long lists
 * ([fastScroll] and `fastScroller`). [tileActions] adds Share, Move to Trash and favourite to TalkBack's actions.
 *
 * Cleanup review grids (design 5.36) add two things: [sectionRows] replaces the date sections with the screen's own
 * (headers and tiles in [items] order, header ranges indexing [items]), and [onLongPress] makes a long press open
 * the item (by index) instead of starting a selection.
 *
 * [direction] (callers pass `settings.gridDirection`; Trash and lists that are not a timeline keep the default):
 * BOTTOM_UP lays [items] out reversed (see [GridOrder]), opens on its newest end at the bottom and stays pinned there
 * while new photos arrive or the banners above the bar change, puts [topContent] at that end under the newest photos
 * and [endContent] below both, past the newest end (as in iOS Photos), and runs the scroller from the bottom. [start]
 * learns where that newest end is, for a caller that scrolls there itself. [onOpen] still gets an index into [items] either way;
 * [openInGridOrder] hands the viewer the order on screen. Changing [direction] keeps the photo in the middle of the view in view (cross-faded when it happens here,
 * restored by id when it happened while the screen was away). A new [startKey] (a new sort, a new search) sends the
 * grid to its start edge: the top, or the newest end at the bottom.
 *
 * [tileSource] gives tiles their pictures and labels when the items are not library items (the Vault).
 */
@Composable
fun MediaGrid(
    items: List<MediaItem>,
    settings: AppSettings,
    onOpen: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
    selection: SelectionState = rememberSelectionState(),
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(),
    grouped: Boolean = true,
    showFavoriteBadge: Boolean = LocalLookTokens.current.showFavoriteBadge,
    onSettings: (((AppSettings) -> AppSettings) -> Unit)? = null,
    fastScroll: Boolean = true,
    topContent: (@Composable () -> Unit)? = null,
    tileActions: TileActions? = null,
    sectionRows: List<Row>? = null,
    onLongPress: ((index: Int) -> Unit)? = null,
    direction: GridDirection = GridDirection.TOP_DOWN,
    startKey: Any? = null,
    tileSource: TileSource? = null,
    endContent: (@Composable () -> Unit)? = null,
    start: GridStart? = null,
    // Which files are backed up (Photos, with the switch on): the tiles read it while drawing. Null: no backup marks in this grid.
    backupMarks: androidx.compose.runtime.State<com.markfoundry.gallery.cloudgrid.BackupMarks>? = null,
) {
    val tokens = LocalLookTokens.current
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    // statsblur: read here, so marking a folder (or lifting the blur) draws the tiles again; null when nothing is blurred.
    val privateFolders = PrivateBlur.current.takeIf { it.any && tileSource == null }
    val width = LocalWidthClass.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val ladder = remember(landscape, width) { pinchLadder(landscape, width) }
    val zoom = remember { GridZoom() }
    // A pinched count stands in until the saved setting catches up (it never does without onSettings); it belongs to
    // one orientation, so a rotation drops it.
    LaunchedEffect(tokens.columns) { if (!zoom.pinching && zoom.pinched == tokens.columns) zoom.pinched = null }
    LaunchedEffect(ladder) { if (!zoom.pinching) zoom.pinched = null }
    val columns = zoom.pinched ?: tokens.columns

    // The order on screen. A flip made here keeps the old order until its picture for the cross-fade is taken.
    val placement = rememberGridPlacement(startKey?.toString())
    val flip = remember { GridFlip() }
    val switching = placement.live && placement.applied.let { it != null && it != direction }
    val shownDirection = if (switching) placement.applied ?: direction else direction
    val bottomUp = shownDirection == GridDirection.BOTTOM_UP

    val sortKey = settings.sortKey
    val grouping = ZoomLadder.grouping(settings.grouping, columns, ladder, settings.autoGroupingOnZoom)
    // From GridRowsMemo: the same library list gets the same rows back after the screen was away (docs/PERFORMANCE.md).
    val sections = remember(items, shownDirection, sortKey, grouped) { GridRowsMemo.of(items, shownDirection, sortKey, grouped, keep = tileSource == null) }
    val shown = sections.items
    // The coarser groupings a pinch can reach are built in the background, so a regroup mid-pinch costs no frame.
    val prebuild = settings.autoGroupingOnZoom && settings.pinchToZoomColumns
    LaunchedEffect(sections, prebuild, settings.grouping) {
        if (prebuild && sections.dated) {
            withContext(Dispatchers.Default) { Granularity.entries.filter { it > settings.grouping }.forEach { sections.rows(it) } }
        }
    }
    val base = sectionRows ?: traced("GridRows.rows") { sections.rows(grouping) }
    // Top content sits at the start edge, so a bottom-up grid has it after the newest photos; end content comes last either way.
    val hasTop = topContent != null
    val hasEnd = endContent != null
    val rows = remember(base, hasTop, hasEnd, bottomUp) { if (hasTop || hasEnd) RowsWithEnds(base, hasTop, hasEnd, bottomUp) else base }
    // The configuration's locale, read here so a language change (the system's per-app language) rebuilds the labels, which hold their formatters (core-10).
    val locale = LocalConfiguration.current.locales[0]
    val sectionText = remember(sections, locale) { SectionText(locale) }

    BackHandler(enabled = selection.active) { selection.clear() }
    LaunchedEffect(items, selection) { selection.retain(items) }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val typography = MaterialTheme.typography
    val surface = MaterialTheme.colorScheme.surface
    val scope = rememberCoroutineScope()
    val gapPx = with(density) { tokens.gap.roundToPx() }
    val edgePx = with(density) { tokens.gridEdge.roundToPx() }
    val style = tokens.headerStyle
    val headerPx = remember(style, density, typography) { HeaderMetrics.heightPx(style, density, typography) }
    val headerReveal = rememberHeaderReveal() // Dot: headers ripple in once per grid, never while scrolling (7.D1)
    // Kept while the screen is away like the end content's, so coming back puts a bottom-up grid's newest end where it was.
    var topPx by rememberSaveable { mutableIntStateOf(0) }
    // Unknown (-1) until the end content is first laid out: the grid's height stands in, so a scroll to the far end
    // (the fast scroller's) brings it on screen, where it is measured. Kept while the screen is away, so coming back
    // builds the geometry once, with the height it had.
    var endContentPx by rememberSaveable { mutableIntStateOf(-1) }
    val corner = rememberUpdatedState(tokens.tileCorner)
    val selectingState = remember(selection) { derivedStateOf { selection.active } }
    val selecting by selectingState
    // Check rings fade in together when a selection starts; tiles read this only while drawing.
    val checks = animateFloatAsState(if (selecting) 1f else 0f, motion.effects(), label = "checks")
    val measurer = rememberTextMeasurer()
    val badges = rememberTileBadges(tokens.showVideoBadge, showFavoriteBadge, tokens.badgeStyle, measurer, density.fontScale)
    val labels = remember(locale) { ScrollLabels(locale) }
    val press = remember(scope) { PressFeedback(scope) }
    val touch = remember(state, selection, zoom, press) { GridTouch(state, selection, zoom, press) }
    // One of each per grid, shared by every tile (docs/PERFORMANCE.md, round 4).
    val a11y = remember(selection, touch) { TileA11y(selection, selectingState, touch::onTap) }
    val loads = remember(scope) { ThumbLoads(scope) }
    val dot = LocalUiStyle.current.isDot
    val tileShared = remember(corner, checks, press, a11y, loads, scope, tokens.tileFit, tileSource, dot, motion, backupMarks) {
        TileShared(corner, checks, press, a11y, loads, scope, tokens.tileFit, tileSource, dot, motion, backupMarks)
    }
    val target = LocalSharedMediaTarget.current
    // Set when a tile here opens the viewer; read once when the grid comes back, to bring the photo the viewer
    // ended on into view before the shared element flies back to it (design 7.1).
    val opened = rememberSaveable { mutableStateOf(false) }
    val returning = remember { booleanArrayOf(opened.value) }
    var menuRow by remember { mutableIntStateOf(-1) }
    var menuPinned by remember { mutableStateOf(false) }
    val flipLayer = rememberGraphicsLayer()

    // A direction changed while this grid is on screen: picture the old order, reorder under the picture keeping the
    // photo in the middle of the view in place, then fade the picture out (reduced motion: a short fade).
    LaunchedEffect(direction) {
        val from = placement.applied
        if (!placement.live || from == null || from == direction) return@LaunchedEffect
        try {
            val picture = flip.snapshot(flipLayer)
            flip.pending = placement.capture()
            flip.active = true
            flip.picture = picture
            flip.alpha.snapTo(1f)
            placement.applied = direction
            // Without a picture the reorder still skips the tile springs (two frames: compose, then lay out).
            if (picture != null) flip.alpha.animateTo(0f, motion.effectsSlow()) else repeat(2) { withFrameNanos {} }
        } finally {
            flip.clear()
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().flipCrossfade(flip, flipLayer)) {
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        val startPx = with(density) { contentPadding.calculateStartPadding(layoutDirection).roundToPx() } + edgePx
        val endPx = with(density) { contentPadding.calculateEndPadding(layoutDirection).roundToPx() } + edgePx
        val innerPx = (widthPx - startPx - endPx).coerceAtLeast(1)
        val endLinePx = if (endContentPx < 0) heightPx else endContentPx
        val geometry = remember(rows, columns, innerPx, gapPx, headerPx, topPx, tokens.tileAspect, endLinePx) {
            traced("GridGeometry.build") { GridGeometry.build(rows, columns, innerPx, gapPx, headerPx, topPx, tokens.tileAspect, endLinePx) }
        }
        val padTop = contentPadding.calculateTopPadding()
        val padBottom = contentPadding.calculateBottomPadding()
        val padTopPx = with(density) { padTop.toPx() }
        val padBottomPx = with(density) { padBottom.toPx() }
        val viewportPx = (heightPx - padTopPx - padBottomPx).roundToInt().coerceAtLeast(1)
        val sticky = tokens.stickyHeaders && geometry.headerCount > 0
        val pinned = remember(state, geometry, headerPx, sticky) { PinnedHeader(state, geometry, headerPx, sticky) }
        // 1 while the pinned copy shows; mid-pinch it fades out and the real header (hidden while pinned) fades back.
        val pinnedShown = animateFloatAsState(if (zoom.pinching) 0f else 1f, motion.effectsFast(), label = "pinned")
        val cellPx = GridGeometry.cellPx(innerPx, geometry.columns, gapPx)
        val roomyPx = with(density) { ROOMY_TILE.roundToPx() }
        val fadeSpec = remember(motion) { motion.effects<Float>() }
        val placementSpec = remember(motion) { motion.tilePlacement() }

        fun zoomStep(zoomIn: Boolean): Boolean {
            val next = ZoomLadder.step(ladder, columns, zoomIn) ?: return false
            zoom.pinched = next
            touch.persistColumns(next)
            return true
        }

        SideEffect {
            press.spec = motion.spatialFast()
            a11y.items = shown
            a11y.actions = tileActions
            a11y.source = tileSource
            a11y.marks = backupMarks
            touch.rows = rows
            touch.items = shown
            touch.geometry = geometry
            touch.baseColumns = tokens.columns
            touch.ladder = ladder
            touch.open = { index ->
                opened.value = true
                target.id = shown[index].id
                onOpen(GridOrder.sourceIndex(index, shown.size, shownDirection))
            }
            touch.topEdge = padTopPx
            touch.bottomEdge = heightPx - padBottomPx
            touch.viewport = viewportPx
            touch.haptics = haptics
            touch.dragSelect = settings.dragSelect
            touch.longPress = onLongPress
            touch.pinned = pinned
            touch.headerMenu = if (onSettings == null) null else { row, onPinned ->
                menuRow = row
                menuPinned = onPinned
            }
            touch.persistColumns = { c ->
                if (c == tokens.columns) zoom.pinched = null else onSettings?.invoke { it.withShownColumns(landscape, width, c) }
            }
            touch.settle = { from -> scope.launch { animate(from, 1f, animationSpec = motion.spatial()) { v, _ -> zoom.scale = v } } }
            // Read at save time (leaving for Settings, say): the photo in the middle of the view, in this order.
            placement.capture = {
                val scroll = geometry.scrollOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
                GridOrder.anchorAt(geometry, scroll, viewportPx)?.takeIf { it.item in shown.indices }?.let {
                    SavedAnchor(shown[it.item].id, it.y, GridOrder.isAtStart(geometry, scroll, viewportPx, shownDirection))
                }
            }

            // At most one scroll per frame, the first that applies: the pinch anchor, a new start key, a flip of
            // direction (or the first placement), coming back from the viewer, then staying pinned to the newest end.
            var plan: GridPlan? = null
            // After a mid-pinch column change, keep the item that was under the fingers under them.
            val anchor = zoom.anchor
            if (anchor != null && anchor.columns == geometry.columns && anchor.item in shown.indices) {
                zoom.anchor = null
                val row = geometry.rowOfItem(anchor.item)
                plan = GridPlan.To(geometry.targetPutting(row, (anchor.y - anchor.fraction * geometry.height(row)).roundToInt()))
            }
            val key = startKey?.toString()
            if (key != placement.startKey) {
                placement.startKey = key
                if (plan == null) plan = GridPlan.Start
            }

            fun kept(a: SavedAnchor): GridPlan {
                if (a.atStart) return GridPlan.Start
                val index = shown.indexOfFirst { it.id == a.id }
                return if (index < 0) GridPlan.Start else GridPlan.To(GridOrder.keep(geometry, index, a.y))
            }
            val lastGeometry = placement.lastGeometry
            var restoredAtEnd = false
            if (rows.isNotEmpty()) {
                val pending = flip.pending
                if (pending != null) {
                    flip.pending = null
                    if (plan == null) plan = kept(pending)
                } else if (!switching && placement.applied != direction) {
                    // The first placement (a bottom-up grid opens at its newest end), or a flip made while away.
                    val from = placement.applied
                    placement.applied = direction
                    val saved = placement.saved
                    if (plan == null) plan = when {
                        from == null -> if (bottomUp) GridPlan.End else null
                        saved == null -> GridPlan.Start
                        else -> kept(saved)
                    }
                } else if (lastGeometry == null) {
                    // Back on screen in the same direction: it was at the newest end, so new photos keep it there.
                    restoredAtEnd = bottomUp && placement.saved?.atStart == true
                }
                placement.saved = null
            }
            // Pinned to the newest end: new photos, a taller banner or a new padding keep a bottom-up grid there
            // (GridOrder.keepsStart: not a padding that changes while selecting, and never a top-down grid).
            if (plan == null && rows.isNotEmpty() && !zoom.pinching) {
                val wasAtStart = restoredAtEnd || lastGeometry != null && GridOrder.isAtStart(
                    lastGeometry,
                    lastGeometry.scrollOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset),
                    placement.lastViewport,
                    shownDirection,
                )
                if (GridOrder.keepsStart(shownDirection, wasAtStart, geometry !== lastGeometry, viewportPx != placement.lastViewport, selecting)) plan = GridPlan.End
            }
            if (returning[0]) {
                returning[0] = false
                opened.value = false
                val id = target.id
                val index = if (id == null) -1 else shown.indexOfFirst { it.id == id }
                val planned = plan
                if (index >= 0 && (planned == null || planned == GridPlan.End)) {
                    val row = geometry.rowOfItem(index)
                    val scroll = if (planned == GridPlan.End) {
                        GridOrder.startScroll(geometry, viewportPx, GridDirection.BOTTOM_UP)
                    } else {
                        geometry.scrollOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
                    }
                    val covered = if (sticky) headerPx else 0
                    if (!geometry.isWithin(row, scroll + covered, scroll + viewportPx)) {
                        plan = GridPlan.To(geometry.targetAt(GridOrder.revealScroll(geometry.topOf(row), geometry.height(row), viewportPx, shownDirection)))
                    }
                }
            }
            placement.lastGeometry = geometry
            placement.lastViewport = viewportPx
            start?.find = { if (bottomUp) GridOrder.newestEnd(geometry, viewportPx) else null }
            placement.live = true
            when (val p = plan) {
                null -> Unit
                is GridPlan.To -> state.requestScrollToItem(p.target.row, p.target.offset)
                GridPlan.Start, GridPlan.End -> if (rows.isNotEmpty()) {
                    // A bottom-up grid with end content stops above it; without, the lazy grid stops at its last row.
                    val newest = if (bottomUp) GridOrder.newestEnd(geometry, viewportPx) else null
                    val row = if (p == GridPlan.End) rows.lastIndex else GridOrder.startRow(rows.size, shownDirection)
                    if (newest != null) state.requestScrollToItem(newest.row, newest.offset) else state.requestScrollToItem(row, 0)
                }
            }
        }

        @Composable
        fun Header(index: Int, header: Row.Header, onPinned: Boolean, modifier: Modifier) {
            val videos = remember(header, shown, style) { if (style == HeaderStyle.LARGE) countVideos(shown, header.range) else 0 }
            val text = remember(header, style, videos, sectionText) { sectionText.header(header, style, videos) }
            val sectionSelected by remember(header, selection, shown) { derivedStateOf { selection.isRangeSelected(shown, header.range) } }
            SectionHeader(
                text = text,
                style = style,
                serif = tokens.headerSerif,
                height = with(density) { headerPx.toDp() },
                selecting = selecting,
                sectionSelected = sectionSelected,
                modifier = modifier,
                onToggle = { selection.toggleRange(shown, header.range) },
                reveal = headerReveal,
                menu = {
                    if (onSettings != null) {
                        HeaderMenu(expanded = menuRow == index && menuPinned == onPinned, settings = settings, onSettings = onSettings) { menuRow = -1 }
                    }
                },
            )
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(geometry.columns),
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("Zoom in") { zoomStep(zoomIn = true) },
                        CustomAccessibilityAction("Zoom out") { zoomStep(zoomIn = false) },
                    )
                }
                .pinchToColumns(settings.pinchToZoomColumns, zoom, touch)
                .graphicsLayer {
                    val s = zoom.scale
                    scaleX = s
                    scaleY = s
                    if (size.width > 0f && size.height > 0f) {
                        transformOrigin = TransformOrigin(
                            (zoom.origin.x / size.width).coerceIn(0f, 1f),
                            (zoom.origin.y / size.height).coerceIn(0f, 1f),
                        )
                    }
                }
                .selectionGestures(
                    state,
                    touch,
                    scope,
                    zonePx = with(density) { AutoScrollZone.toPx() },
                    maxSpeedPx = with(density) { AutoScrollMax.toPx() },
                ),
            state = state,
            contentPadding = with(density) { PaddingValues(start = startPx.toDp(), end = endPx.toDp(), top = padTop, bottom = padBottom) },
            verticalArrangement = Arrangement.spacedBy(with(density) { gapPx.toDp() }),
            horizontalArrangement = Arrangement.spacedBy(with(density) { gapPx.toDp() }),
        ) {
            items(
                count = rows.size,
                key = { rows[it].key },
                span = { GridItemSpan(geometry.span(it)) },
                contentType = { i ->
                    when (rows[i]) {
                        Row.Top -> 0
                        is Row.Header -> 1
                        is Row.Tile -> 2
                        Row.End -> 3
                    }
                },
            ) { index ->
                // No placement springs mid-pinch (the column steps are anchored, not animated), and nothing moves or
                // fades under a flip's cross-fade.
                val still = flip.active
                val animated = Modifier.animateItem(
                    fadeInSpec = if (still) null else fadeSpec,
                    placementSpec = if (zoom.pinching || still) null else placementSpec,
                    fadeOutSpec = if (still) null else fadeSpec,
                )
                when (val row = rows[index]) {
                    Row.Top -> Box(animated.fillMaxWidth().bleed(startPx, endPx).onSizeChanged { topPx = it.height }) { topContent?.invoke() }
                    Row.End -> Box(animated.fillMaxWidth().bleed(startPx, endPx).onSizeChanged { endContentPx = it.height }) { endContent?.invoke() }
                    // While its copy is pinned on the translucent strip, the real header is hidden so it never shows through.
                    is Row.Header -> Header(
                        index,
                        row,
                        onPinned = false,
                        modifier = animated.bleed(startPx, endPx).graphicsLayer { alpha = if (pinned.row == index) 1f - pinnedShown.value else 1f },
                    )
                    is Row.Tile -> {
                        val item = row.item
                        val id = item.id
                        val selected by remember(selection, id) { derivedStateOf { selection.contains(id) } }
                        val tilePx = geometry.height(index)
                        val thumbPx = GridMath.thumbBucket(maxOf(cellPx, tilePx))
                        // A source that does not know a video's length (the Cloud library's list has none) shows the badge without "0:00".
                        val duration = if (showsLength(item, fromSource = tileSource != null)) {
                            remember(item.durationMs, badges, tilePx >= roomyPx) { badges.durationLayout(item.durationMs, tilePx >= roomyPx) }
                        } else {
                            null
                        }
                        MediaTile(
                            item = item,
                            row = index,
                            itemIndex = geometry.itemIndex(index),
                            height = with(density) { tilePx.toDp() },
                            thumbPx = thumbPx,
                            selected = selected,
                            badges = badges,
                            duration = duration,
                            shared = tileShared,
                            modifier = animated,
                            blurred = privateFolders?.isBlurred(item) == true,
                        )
                    }
                }
            }
        }

        // The pinned header: drawn over the grid (design 10.4.3), pushed up by the next one, faded out mid-pinch (the
        // fade is read in the layer only). It reads the pinned row in its own scope, so a new section recomposes only
        // this strip. It has no pointer input; the grid's gesture handler maps touches on it to its header row.
        Scoped {
            val pinnedRow = pinned.row
            (rows.getOrNull(pinnedRow) as? Row.Header)?.let { header ->
                Box(Modifier.padding(top = padTop).fillMaxWidth().clipToBounds()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                translationY = pinned.push().toFloat()
                                alpha = pinnedShown.value
                            }
                            .background(surface.copy(alpha = PINNED_ALPHA))
                            .clearAndSetSemantics {},
                    ) {
                        Header(pinnedRow, header, onPinned = true, modifier = Modifier)
                    }
                }
            }
        }

        if (fastScroll && settings.fastScroller && geometry.contentHeight >= viewportPx * SCROLLER_SCREENS) {
            FastScroller(
                state = state,
                geometry = geometry,
                viewportPx = viewportPx,
                topPadding = padTop,
                bottomPadding = padBottom,
                direction = shownDirection,
                keepsFarEnd = hasEnd,
                label = { i -> labels.bubble(shown[i], sortKey, grouping) },
                yearMarks = { gap -> labels.yearMarks(shown, sortKey, geometry, viewportPx, gap, GridOrder.probePx(viewportPx, shownDirection)) },
                // Release on a period: its first row at the top, or (bottom-up) its last row at the bottom.
                landing = { i ->
                    if (bottomUp) {
                        GridOrder.bottomLanding(geometry, labels.periodEnd(shown, sortKey, i, grouping), viewportPx)
                    } else {
                        ScrollTarget(landingRow(geometry, labels.periodStart(shown, sortKey, i, grouping)), 0)
                    }
                },
                months = remember(shown, sortKey) {
                    val starts by lazy { labels.monthStarts(shown, sortKey) }
                    ScrollerMonths(starts = { starts }, spoken = { i -> shown.getOrNull(i)?.let { labels.spokenMonth(it, sortKey) } })
                },
                loads = loads,
            )
        }
    }
}

/** Gives [content] its own recompose scope, so the state it reads does not recompose the caller. */
@Composable
private fun Scoped(content: @Composable () -> Unit) = content()

/** The scroller shows only when the content is at least this many screens tall (design 5.5). */
private const val SCROLLER_SCREENS = 4

/** Tiles at least this tall have room for a video's duration. */
private val ROOMY_TILE = 72.dp

/** The row to put at the top for the period starting at [item]: its section header when the period starts one. */
private fun landingRow(geometry: GridGeometry, item: Int): Int {
    val row = geometry.rowOfItem(item)
    return if (row > 0 && geometry.headerFor(row - 1) == row - 1) row - 1 else row
}

private fun countVideos(items: List<MediaItem>, range: IntRange): Int {
    var n = 0
    for (i in range.first.coerceAtLeast(0)..range.last.coerceAtMost(items.lastIndex)) if (items[i].isVideo) n++
    return n
}

/**
 * Whether a tile's badge shows the video's length: a library video always (its row has one), a source's tile and a photo moved to the cloud
 * only when a length is known (their lists have none, and "0:00" would be a wrong one).
 */
internal fun showsLength(item: MediaItem, fromSource: Boolean): Boolean = item.isVideo && (item.durationMs > 0 || !fromSource && !item.isCloudOnly)

/** The custom actions TalkBack lists on a tile (design 5.6 and 8). */
internal fun tileAccessibilityActions(
    item: MediaItem,
    index: Int,
    items: List<MediaItem>,
    selection: SelectionState,
    actions: TileActions?,
): List<CustomAccessibilityAction> = buildList {
    val id = item.id
    add(CustomAccessibilityAction(if (selection.contains(id)) "Deselect" else "Select") { selection.toggle(id); true })
    val anchor = selection.anchor
    if (selection.active && anchor != null && anchor != id) {
        add(
            CustomAccessibilityAction("Select range to here") {
                val from = items.indexOfFirst { it.id == anchor }
                if (from >= 0 && index >= 0) selection.selectRange(items, from, index)
                true
            },
        )
    }
    // A photo that is only in the bucket has no file here to share, trash or mark: it is opened, or chosen for "Remove from Photos".
    if (actions != null && !item.isCloudOnly) {
        add(CustomAccessibilityAction("Share") { actions.share(item); true })
        add(CustomAccessibilityAction("Move to Trash") { actions.trash(item); true })
        add(
            CustomAccessibilityAction(if (item.favorite) "Remove from Favourites" else "Add to Favourites") {
                actions.setFavorite(item, !item.favorite)
                true
            },
        )
    }
}

/** Lets a full-width row (header, top content) reach past the grid's edge padding to the screen edges. */
private fun Modifier.bleed(startPx: Int, endPx: Int): Modifier = if (startPx == 0 && endPx == 0) this else layout { measurable, constraints ->
    val wide = constraints.maxWidth + startPx + endPx
    val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(-startPx, 0) }
}

/**
 * The section rows of one item list for each grouping, each built once (design 7.4: the coarser ones off the main
 * thread). Without a date order (or when the list is not really in that order, as search results may be) every
 * grouping is the plain list of tiles.
 */
@Stable
internal class GridRows(val items: List<MediaItem>, private val date: ((MediaItem) -> Long)?) {
    private val built = ConcurrentHashMap<Granularity, List<Row>>(4)
    private val plain: List<Row> by lazy { items.map { Row.Tile(it) } }

    /** True when the list is in [date] order, so it has headers. */
    val dated: Boolean by lazy { date != null && items.isNotEmpty() && Grouping.isOrderedBy(items, date) }

    fun rows(granularity: Granularity): List<Row> {
        if (!dated) return plain
        return built.computeIfAbsent(granularity) { Grouping.rows(items, it, date = date!!) }
    }
}

/**
 * [rows] with [Row.Top] ([top]) in front and [Row.End] ([end]) after them, or for [bottomUp] both after them (the top
 * content under the newest photos at the bottom, the end content below it), without copying a 50,000-row list.
 */
internal class RowsWithEnds(private val rows: List<Row>, top: Boolean, end: Boolean, bottomUp: Boolean) : AbstractList<Row>(), RandomAccess {
    private val shift = if (top && !bottomUp) 1 else 0
    private val tail: List<Row> = buildList {
        if (top && bottomUp) add(Row.Top)
        if (end) add(Row.End)
    }
    override val size: Int = rows.size + shift + tail.size
    override fun get(index: Int): Row = when {
        index < shift -> Row.Top
        index - shift < rows.size -> rows[index - shift]
        else -> tail[index - shift - rows.size]
    }
}

/** Which header is pinned at the top, and how far the next one has pushed it, all from the geometry (no measuring). */
@Stable
internal class PinnedHeader(
    private val state: LazyGridState,
    private val geometry: GridGeometry,
    private val headerPx: Int,
    private val enabled: Boolean,
) {
    /** The header row pinned at the top, or -1 (none, or the real header is still at the very top). */
    val row: Int by derivedStateOf {
        if (enabled) geometry.pinnedHeader(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) else -1
    }

    /** 0, or how far up (negative) the next section's header has pushed the pinned one. Read while drawing. */
    fun push(): Int =
        geometry.pinnedPush(row, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, headerPx)

    /** The pinned header's bottom, below the content top. */
    fun bottom(): Int = headerPx + push()
}

/** Latest grid values for the gesture handlers, which are installed once and outlive recompositions. */
@Stable
private class GridTouch(
    private val state: LazyGridState,
    private val selection: SelectionState,
    private val zoom: GridZoom,
    private val press: PressFeedback,
) : GridTouchTarget, PinchTarget {
    var rows: List<Row> = emptyList()
    var items: List<MediaItem> = emptyList()
    var geometry: GridGeometry = GridGeometry.EMPTY
    var baseColumns = 4
    override var ladder: List<Int> = ZoomLadder.PORTRAIT
    var open: (Int) -> Unit = {}
    var haptics: Haptics = Haptics.Off
    var dragSelect = true
    var longPress: ((Int) -> Unit)? = null
    var pinned: PinnedHeader? = null
    var headerMenu: ((row: Int, onPinned: Boolean) -> Unit)? = null
    var persistColumns: (Int) -> Unit = {}
    var settle: (Float) -> Job? = { null }
    override var topEdge = 0f
    override var bottomEdge = 0f
    var viewport = 1

    // Never past the last photo line: a finger held at the bottom does not carry the grid into the Albums.
    override fun autoScrollStep(delta: Float): Float =
        GridMath.autoScrollStep(delta, geometry.scrollOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset), GridOrder.autoScrollEnd(geometry, viewport))

    private var settling: Job? = null
    private var hitPinned = false
    private var anchorItem = -1
    private var lastItem = -1
    private var adding = true
    private var base: Set<Long> = emptySet()

    override val columns: Int get() = zoom.pinched ?: baseColumns
    override val pinching: Boolean get() = zoom.pinching

    override fun rowAt(position: Offset): Int {
        val p = pinned
        val pinnedRow = p?.row ?: -1
        hitPinned = p != null && pinnedRow >= 0 && position.y >= topEdge && position.y < topEdge + p.bottom()
        return if (hitPinned) pinnedRow else visibleRowAt(position)
    }

    private fun visibleRowAt(position: Offset): Int {
        val info = state.layoutInfo
        // Item offsets are relative to the content start; the content padding sits above it.
        val dy = -info.viewportStartOffset
        for (item in info.visibleItemsInfo) {
            val top = item.offset.y + dy
            val left = item.offset.x
            if (position.y >= top && position.y < top + item.size.height && position.x >= left && position.x < left + item.size.width) {
                return item.index
            }
        }
        return -1
    }

    override fun onPress(row: Int) {
        press.press((rows.getOrNull(row) as? Row.Tile)?.item?.id)
    }

    override fun onTap(row: Int) {
        when (val r = rows.getOrNull(row)) {
            is Row.Header -> if (selection.active) selection.toggleRange(items, r.range)
            is Row.Tile -> if (selection.active) selection.toggle(r.item.id) else geometry.itemIndex(row).takeIf { it >= 0 }?.let(open)
            else -> Unit
        }
    }

    override fun onDragStart(row: Int): Boolean {
        when (val r = rows.getOrNull(row)) {
            is Row.Header -> {
                val menu = headerMenu ?: return false
                haptics.perform(HapticFeedbackType.LongPress)
                menu(row, hitPinned)
                return false
            }
            is Row.Tile -> {
                val index = geometry.itemIndex(row)
                if (index < 0) return false
                val id = r.item.id
                haptics.perform(HapticFeedbackType.LongPress)
                longPress?.let { open ->
                    open(index)
                    return false
                }
                if (!dragSelect) {
                    selection.add(id)
                    return false
                }
                base = selection.ids
                adding = id !in base
                anchorItem = index
                lastItem = index
                selection.set(GridMath.selectRange(base, ::idAt, index, index, adding))
                if (adding) selection.add(id)
                return true
            }
            else -> return false
        }
    }

    override fun onDragTo(row: Int) {
        if (anchorItem < 0 || row >= geometry.rowCount) return
        val index = geometry.itemIndex(row)
        if (index < 0 || index == lastItem) return
        lastItem = index
        selection.set(GridMath.selectRange(base, ::idAt, anchorItem, index, adding))
        haptics.perform(HapticFeedbackType.TextHandleMove)
    }

    override fun onDragEnd() {
        haptics.perform(HapticFeedbackType.GestureEnd)
        anchorItem = -1
    }

    private fun idAt(i: Int): Long = items[i].id

    override fun onPinchStart() {
        settling?.cancel()
    }

    override fun onPinchColumns(from: Int, to: Int, centroid: Offset) {
        val info = state.layoutInfo
        val dy = -info.viewportStartOffset
        val tiles = info.visibleItemsInfo.filter { it.index < geometry.rowCount && geometry.itemIndex(it.index) >= 0 }
        // The tile under the fingers, or the nearest visible one when they are over a gap or a header.
        val under = visibleRowAt(centroid)
        val hit = tiles.firstOrNull { it.index == under } ?: tiles.minByOrNull { abs(it.offset.y + dy + it.size.height / 2f - centroid.y) }
        if (hit != null) {
            val top = hit.offset.y + dy
            val fraction = ((centroid.y - top) / hit.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
            zoom.anchor = PinchAnchor(geometry.itemIndex(hit.index), fraction, centroid.y - topEdge, to)
        }
        haptics.perform(HapticFeedbackType.GestureThresholdActivate)
    }

    override fun onPinchEnd() {
        persistColumns(columns)
        settling = settle(zoom.scale)
    }
}
