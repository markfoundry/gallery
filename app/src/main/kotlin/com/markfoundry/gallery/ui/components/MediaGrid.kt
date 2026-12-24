package com.markfoundry.gallery.ui.components

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.TileShape
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The grid every screen uses (Photos, folders, collections, search results).
 *
 * [items] must be in display order; [onOpen] receives the index into that same list, so the viewer can
 * page through exactly what is on screen. Headers appear when [grouped] and the list is sorted by a date.
 *
 * Tap opens (or toggles while selecting); long press starts a selection and dragging after it selects
 * a range, scrolling at the edges. Pinch changes the column count (2 to 8) when the setting allows it;
 * with [onSettings] the new count is saved for this orientation, without it the change lasts for this screen.
 * Back clears a selection first. A fast scroller appears on long lists ([fastScroll]).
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
    showFavoriteBadge: Boolean = settings.showFavoriteBadge,
    onSettings: (((AppSettings) -> AppSettings) -> Unit)? = null,
    fastScroll: Boolean = true,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val savedColumns = (if (landscape) settings.columnsLandscape else settings.columnsPortrait)
        .coerceIn(AppSettings.MIN_COLUMNS, AppSettings.MAX_COLUMNS)
    val zoom = remember { GridZoom(savedColumns) }
    LaunchedEffect(savedColumns) { if (!zoom.pinching) zoom.columns = savedColumns }

    val sortKey = settings.sortKey
    val headers = grouped && Grouping.dateOf(sortKey) != null
    val rows = remember(items, settings.grouping, headers, sortKey) {
        val date = Grouping.dateOf(sortKey)
        if (headers && date != null) Grouping.rows(items, settings.grouping, date = date) else items.map { Row.Tile(it) }
    }

    BackHandler(enabled = selection.active) { selection.clear() }
    LaunchedEffect(items, selection) { selection.retain(items) }

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val gap = settings.spacingDp.dp
    val gapPx = with(density) { gap.roundToPx() }
    val headerPx = with(density) { (48.dp * max(1f, fontScale)).roundToPx() }
    val justified = settings.tileShape == TileShape.ORIGINAL
    val shape = remember(settings.tileCornerDp) { RoundedCornerShape(settings.tileCornerDp.dp) }
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val touch = remember(state) { GridTouch(state) }
    val labels = remember { ScrollLabels() }
    var scrollerDragging by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        val geometry = remember(rows, zoom.columns, widthPx, gapPx, headerPx, justified) {
            GridGeometry.build(rows, zoom.columns, widthPx, gapPx, headerPx, justified)
        }
        val padTop = contentPadding.calculateTopPadding()
        val padBottom = contentPadding.calculateBottomPadding()
        val padTopPx = with(density) { padTop.toPx() }
        val viewportPx = (heightPx - padTopPx - with(density) { padBottom.toPx() }).roundToInt().coerceAtLeast(1)

        SideEffect {
            touch.rows = rows
            touch.items = items
            touch.geometry = geometry
            touch.selection = selection
            touch.zoom = zoom
            touch.open = onOpen
            touch.topEdge = padTopPx
            touch.bottomEdge = heightPx - with(density) { padBottom.toPx() }
            touch.haptic = { type -> if (settings.haptics) haptic.performHapticFeedback(type) }
            touch.persistColumns = { columns ->
                if (columns != savedColumns) {
                    onSettings?.invoke { if (landscape) it.copy(columnsLandscape = columns) else it.copy(columnsPortrait = columns) }
                }
            }
            touch.settle = { from ->
                scope.launch {
                    animate(from, 1f, animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f)) { v, _ -> zoom.scale = v }
                }
            }
            // After a mid-pinch column change, keep the row that was under the fingers under them.
            val anchor = zoom.anchor
            if (anchor != null && anchor.columns == geometry.columns && anchor.row < geometry.rowCount) {
                zoom.anchor = null
                val wantedTop = anchor.y - anchor.fraction * geometry.height(anchor.row)
                val target = geometry.targetAt((geometry.topOf(anchor.row) - wantedTop).roundToInt())
                state.requestScrollToItem(target.row, target.offset)
            }
        }

        val squareThumb = GridMath.thumbBucket(if (geometry.rowCount > 0) (widthPx - gapPx * (geometry.columns - 1)) / geometry.columns else 256)
        val halfGap = if (justified) gap / 2 else 0.dp
        val placement = remember { spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold) }

        LazyVerticalGrid(
            columns = GridCells.Fixed(geometry.slots),
            modifier = Modifier
                .fillMaxSize()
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
                .selectionGestures(state, touch, scope, edgePx = with(density) { 72.dp.toPx() }, maxSpeedPx = with(density) { 22.dp.toPx() }),
            state = state,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(gap),
            horizontalArrangement = Arrangement.spacedBy(if (justified) 0.dp else gap),
        ) {
            items(
                count = rows.size,
                key = { rows[it].key },
                span = { GridItemSpan(geometry.span(it)) },
                contentType = { if (rows[it] is Row.Tile) 1 else 0 },
            ) { index ->
                val row = rows[index]
                val height = with(density) { geometry.height(index).toDp() }
                val animated = Modifier.animateItem(fadeInSpec = tween(220), placementSpec = placement, fadeOutSpec = tween(150))
                when (row) {
                    is Row.Header -> {
                        val sectionSelected by remember(row, selection, items) {
                            derivedStateOf {
                                val s = selection.ids
                                val end = (row.first + row.count).coerceAtMost(items.size)
                                s.isNotEmpty() && row.count > 0 && (row.first until end).all { items[it].id in s }
                            }
                        }
                        SectionHeader(
                            label = row.label,
                            height = height,
                            selecting = selecting,
                            sectionSelected = sectionSelected,
                            onToggle = { touch.toggleSection(row) },
                            modifier = animated,
                        )
                    }
                    is Row.Tile -> {
                        val id = row.item.id
                        val selected by remember(selection, id) { derivedStateOf { selection.contains(id) } }
                        val pressed by remember(touch, id) { derivedStateOf { touch.pressedKey == id } }
                        val thumbPx = if (justified) {
                            GridMath.thumbBucket(max(geometry.span(index) * widthPx / geometry.slots, geometry.height(index)))
                        } else {
                            squareThumb
                        }
                        MediaTile(
                            item = row.item,
                            height = height,
                            thumbPx = thumbPx,
                            shape = shape,
                            horizontalPadding = halfGap,
                            selected = selected,
                            selecting = selecting,
                            pressed = pressed,
                            showVideoBadge = settings.showVideoBadge,
                            showFavoriteBadge = showFavoriteBadge,
                            onClick = { touch.onTap(index) },
                            onLongClick = { selection.toggle(id) },
                            modifier = animated,
                        )
                    }
                }
            }
        }

        val bubbleLabel = remember(items, sortKey) { { i: Int -> labels.bubble(items[i], sortKey) } }
        val chipLabel = remember(items, sortKey) { { i: Int -> labels.chip(items[i], sortKey) } }
        val yearMarks = remember(items, sortKey, geometry, viewportPx) {
            { gap: Float -> labels.yearMarks(items, sortKey, geometry, viewportPx, gap) }
        }
        if (fastScroll && geometry.contentHeight > viewportPx * 2.5f) {
            FastScroller(
                state = state,
                geometry = geometry,
                viewportPx = viewportPx,
                topPadding = padTop,
                bottomPadding = padBottom,
                itemLabel = bubbleLabel,
                yearMarks = yearMarks,
                haptics = settings.haptics,
                onDragging = { scrollerDragging = it },
            )
        }
        ScrollDateChip(
            state = state,
            geometry = geometry,
            // Day headers already say the day; the scroller bubble says it while dragging.
            suppressed = scrollerDragging || touch.dragging || zoom.pinching || (headers && settings.grouping == Granularity.DAY),
            topPadding = padTop,
            label = chipLabel,
        )
    }
}

/** Latest grid values for the gesture handlers, which are installed once and outlive recompositions. */
@Stable
private class GridTouch(private val state: LazyGridState) : GridTouchTarget, PinchTarget {
    var rows: List<Row> = emptyList()
    var items: List<MediaItem> = emptyList()
    var geometry: GridGeometry = GridGeometry.EMPTY
    var selection: SelectionState? = null
    var zoom: GridZoom? = null
    var open: (Int) -> Unit = {}
    var haptic: (HapticFeedbackType) -> Unit = {}
    var persistColumns: (Int) -> Unit = {}
    var settle: (Float) -> Job? = { null }
    override var topEdge = 0f
    override var bottomEdge = 0f

    var pressedKey by mutableStateOf<Any?>(null)
        private set
    var dragging by mutableStateOf(false)
        private set

    private var settling: Job? = null
    private var anchorItem = -1
    private var lastItem = -1
    private var adding = true
    private var base: Set<Long> = emptySet()

    override val pinching: Boolean get() = zoom?.pinching == true

    override fun rowAt(position: Offset): Int {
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

    override fun isHeader(row: Int): Boolean = rows.getOrNull(row) !is Row.Tile

    override fun keyOf(row: Int): Any? = rows.getOrNull(row)?.key

    override fun onPress(key: Any?) {
        pressedKey = key
    }

    override fun onTap(row: Int) {
        val sel = selection ?: return
        when (val r = rows.getOrNull(row)) {
            is Row.Header -> if (sel.active) toggleSection(r)
            is Row.Tile -> if (sel.active) sel.toggle(r.item.id) else geometry.itemIndex(row).takeIf { it >= 0 }?.let(open)
            null -> Unit
        }
    }

    fun toggleSection(header: Row.Header) {
        val sel = selection ?: return
        val end = (header.first + header.count).coerceAtMost(items.size)
        if (header.first >= end) return
        val ids = (header.first until end).map { items[it].id }
        sel.set(if (ids.all { it in sel.ids }) sel.ids - ids.toSet() else sel.ids + ids)
        haptic(HapticFeedbackType.TextHandleMove)
    }

    override fun onDragStart(row: Int): Boolean {
        val sel = selection ?: return false
        val tile = rows.getOrNull(row) as? Row.Tile ?: return false
        val index = geometry.itemIndex(row)
        if (index < 0) return false
        base = sel.ids
        adding = tile.item.id !in base
        anchorItem = index
        lastItem = index
        sel.set(GridMath.selectRange(base, ::idAt, index, index, adding))
        dragging = true
        haptic(HapticFeedbackType.LongPress)
        return true
    }

    override fun onDragTo(row: Int) {
        if (anchorItem < 0 || row >= geometry.rowCount) return
        val index = geometry.itemIndex(row)
        if (index < 0 || index == lastItem) return
        lastItem = index
        selection?.set(GridMath.selectRange(base, ::idAt, anchorItem, index, adding))
    }

    override fun onDragEnd() {
        dragging = false
        anchorItem = -1
    }

    private fun idAt(i: Int): Long = items[i].id

    override fun onPinchStart() {
        settling?.cancel()
    }

    override fun onPinchColumns(from: Int, to: Int, centroid: Offset) {
        val z = zoom ?: return
        val info = state.layoutInfo
        val dy = -info.viewportStartOffset
        // The row under the fingers, or the nearest visible tile when they are over a gap or header.
        val hit = info.visibleItemsInfo.firstOrNull { it.index == rowAt(centroid) }
            ?: info.visibleItemsInfo.filter { !isHeader(it.index) }.minByOrNull {
                val cy = it.offset.y + dy + it.size.height / 2f
                kotlin.math.abs(cy - centroid.y)
            }
        if (hit != null) {
            val top = hit.offset.y + dy
            val fraction = ((centroid.y - top) / hit.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
            z.anchor = PinchAnchor(hit.index, fraction, centroid.y - topEdge, to)
        }
        haptic(HapticFeedbackType.SegmentTick)
    }

    override fun onPinchEnd() {
        val z = zoom ?: return
        persistColumns(z.columns)
        settling = settle(z.scale)
    }
}

@Composable
private fun SectionHeader(
    label: String,
    height: Dp,
    selecting: Boolean,
    sectionSelected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .semantics(mergeDescendants = true) {
                if (selecting) onClick(label = if (sectionSelected) "Deselect $label" else "Select $label") { onToggle(); true }
            }
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        AnimatedVisibility(
            visible = selecting,
            enter = fadeIn(tween(150)) + scaleIn(tween(200), initialScale = 0.6f),
            exit = fadeOut(tween(120)) + scaleOut(tween(150), targetScale = 0.6f),
        ) {
            val tint by animateColorAsState(
                if (sectionSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                label = "sectionTint",
            )
            Icon(
                imageVector = if (sectionSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun MediaTile(
    item: MediaItem,
    height: Dp,
    thumbPx: Int,
    shape: Shape,
    horizontalPadding: Dp,
    selected: Boolean,
    selecting: Boolean,
    pressed: Boolean,
    showVideoBadge: Boolean,
    showFavoriteBadge: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val inset by animateFloatAsState(
        targetValue = when {
            selected -> 0.84f
            pressed -> 0.95f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
        label = "inset",
    )
    val well by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = tween(180),
        label = "well",
    )
    val small = height < 72.dp
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .padding(horizontal = horizontalPadding)
            .semantics(mergeDescendants = true) {
                contentDescription = describe(item)
                role = Role.Image
                this.selected = selected
                onClick(label = if (selecting) "Toggle selection" else "Open") { onClick(); true }
                onLongClick(label = "Select") { onLongClick(); true }
            }
            .background(well, shape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = inset
                    scaleY = inset
                    this.shape = shape
                    clip = true
                }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Thumb(item, thumbPx)
            if (item.isVideo && showVideoBadge) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))
                        .padding(start = 3.dp, end = if (small) 3.dp else 6.dp, top = 1.dp, bottom = 1.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                    if (!small) Text(formatDuration(item.durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
            if (item.favorite && showFavoriteBadge) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(28.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.35f)))),
                )
                Icon(
                    Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).size(if (small) 12.dp else 15.dp),
                )
            }
        }
        AnimatedVisibility(
            visible = selecting,
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
            enter = fadeIn(tween(150)) + scaleIn(tween(200), initialScale = 0.5f),
            exit = fadeOut(tween(120)) + scaleOut(tween(150), targetScale = 0.5f),
        ) {
            CheckMark(selected)
        }
    }
}

/** An empty ring while selecting; it fills with a check and a little bounce when picked. */
@Composable
private fun CheckMark(selected: Boolean) {
    val fill by animateFloatAsState(
        if (selected) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 800f),
        label = "check",
    )
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(22.dp)) {
        Box(
            Modifier
                .size(22.dp)
                .background(Color.Black.copy(alpha = 0.2f), CircleShape)
                .border(1.5.dp, Color.White, CircleShape),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer {
                    scaleX = fill
                    scaleY = fill
                    alpha = fill.coerceIn(0f, 1f)
                }
                .background(MaterialTheme.colorScheme.primary, CircleShape)
                .border(1.5.dp, MaterialTheme.colorScheme.onPrimary, CircleShape),
        ) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(15.dp))
        }
    }
}

/**
 * The thumbnail. While a new size loads (after a column change) the previous bitmap stays as the
 * placeholder, so zooming never flashes empty tiles.
 */
@Composable
private fun Thumb(item: MediaItem, sizePx: Int) {
    val context = LocalPlatformContext.current
    val last = remember { arrayOfNulls<MemoryCache.Key>(1) }
    val request = remember(item.id, item.isVideo, sizePx) {
        ImageRequest.Builder(context)
            .data(MediaThumb(item.uri, sizePx))
            .placeholderMemoryCacheKey(last[0])
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
        onSuccess = { last[0] = it.result.memoryCacheKey },
    )
}

private val describeDate: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

private fun describe(item: MediaItem): String {
    val kind = if (item.isVideo) "Video, ${formatDuration(item.durationMs)}" else "Photo"
    val date = if (item.takenMs > 0) Instant.ofEpochMilli(item.takenMs).atZone(ZoneId.systemDefault()).format(describeDate) else null
    val fav = if (item.favorite) ", favorite" else ""
    return if (date != null) "$kind, $date$fav" else "$kind$fav"
}

fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
