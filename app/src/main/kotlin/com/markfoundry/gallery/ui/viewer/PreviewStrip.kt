package com.markfoundry.gallery.ui.viewer

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.GridMath
import com.markfoundry.gallery.ui.components.LocalNavAnimatedVisibilityScope
import com.markfoundry.gallery.ui.components.REST_MS
import com.markfoundry.gallery.ui.components.ThumbLoads
import com.markfoundry.gallery.ui.components.drawGlyph
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.theme.BadgeSizes
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LookTokens
import com.markfoundry.gallery.ui.theme.StripSizes
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/*
 * The preview strip (owner, 12-25: "preview strip for photos while going through them"): a row of thumbnails above the
 * toolbar over the same list the pager pages through. The item in the middle, under a fixed ring, is the page shown.
 *
 * The pager leads (a swipe): the strip follows its position, read in a snapshotFlow, so a swipe recomposes no strip
 * item; only the list scrolls. The strip leads (a drag or fling on it, [StripScrub]): the big area previews the middle
 * item from its thumbnail while the pager holds still, then the pager lands after a 150 ms rest or when the strip
 * stops, so only that page decodes its full-size picture. Items ask for the grid's thumbnail size and key
 * ([StripMath.gridBucket], `MediaThumb.cacheKey`): around the opened photo they are memory hits, and the ones the strip
 * loads are the ones the grid shows on the way back. A fling fast enough to blur pauses the strip's own loads
 * ([ThumbLoads], as the grid's fast scroller). Nothing is composed for the strip until it shows; a 60,000 item list
 * costs the visible items only.
 */

/**
 * What the strip draws, one item per page of the pager over it, by index: the phone's library here ([MediaStripItems]),
 * the Cloud library's own thumbnails in its viewer. [request] is a thumbnail at about [bucket] pixels and never an
 * original; null draws the plain square and asks nothing. Implementations are read in composition, item by item.
 */
internal interface StripItems {
    val size: Int
    fun key(index: Int): Any
    fun isVideo(index: Int): Boolean

    @Composable
    fun request(index: Int, bucket: Int): ImageRequest?

    /** The loader of [request]: its memory answers while loads wait. */
    val loader: ImageLoader
}

/** The phone's items: the grid's request for each (same data, same memory key). */
private class MediaStripItems(private val items: List<MediaItem>, private val context: PlatformContext) : StripItems {
    override val size get() = items.size
    override fun key(index: Int): Any = items[index].id
    override fun isVideo(index: Int) = items[index].isVideo
    override val loader: ImageLoader get() = SingletonImageLoader.get(context)

    @Composable
    override fun request(index: Int, bucket: Int): ImageRequest {
        val item = items[index]
        // Asked here, not inside remember: a folder blurred (or shown) while the viewer is open must not keep its old request.
        val blurred = PrivateBlur.current.isBlurred(item)
        return remember(item.uri, bucket, blurred) { thumbRequest(context, item, bucket, blurred) }
    }
}

/** Width of a strip item for the Look: 4:5 where tiles are tall or uncropped, else square. */
internal fun stripItemWidth(tokens: LookTokens): Dp = if (tokens.tileAspect < 1f || tokens.tileFit) StripSizes.itemTall else StripSizes.item

@Stable
internal class PreviewStripState(
    internal val pager: PagerState,
    internal val list: LazyListState,
    internal val loads: ThumbLoads,
    private val scope: CoroutineScope,
) {
    internal val scrub = StripScrub()

    /** The item the big area previews while the strip leads (an index into the viewer's list), else null. */
    var preview by mutableStateOf<Int?>(null)
        internal set

    /** The grid's thumbnail size in this window; the strip and the preview ask for it, so they hit the grid's cache. */
    var bucket by mutableIntStateOf(GridMath.THUMB_BUCKETS[1])
        internal set

    internal var pitchPx = 1

    /** The strip's list is in the layout (it shows); only then can its items be moved without a new measure. */
    internal var attached = false

    /**
     * Puts the pager's [position] (page plus offset fraction) under the ring. A frame of a swipe moves the laid-out
     * items, as a finger scroll does (`dispatchRawDelta`: no measure, no scroll in progress, so no scrub); a jump, a list
     * not in the layout or the end of the list asks for the new scroll position instead.
     */
    internal fun follow(position: Float) {
        val target = StripMath.scrollFor(position, pitchPx, pager.pageCount)
        val step = StripMath.followStep(target, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, pitchPx)
        if (step == 0) return
        if (step != null && attached && abs(list.dispatchRawDelta(step.toFloat()) - step) < 0.5f) return
        list.requestScrollToItem(target.index, target.offset)
    }

    internal fun centredNow(): Int =
        StripMath.centred(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, pitchPx, pager.pageCount)

    /** The strip's own thumbnails load again, the ones on screen first. */
    internal fun resumeLoads() = loads.resume { list.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let { it.first().index..it.last().index } }

    /** A tap or a TalkBack action on item [to]: a near one animates the pager there, a far one snaps. */
    fun jump(to: Int, reduced: Boolean) {
        val from = pager.currentPage
        if (to == from || to !in 0 until pager.pageCount) return
        if (StripMath.animatesJump(from, to, reduced)) scope.launch { pager.animateScrollToPage(to) } else pager.requestScrollToPage(to)
    }

    internal fun land(page: Int?) {
        preview = null
        if (page != null && page != pager.currentPage && page in 0 until pager.pageCount) pager.requestScrollToPage(page)
    }
}

/** The strip's state and its two-way sync with [pager], over the same list (the pager's pages). */
@Composable
internal fun rememberPreviewStrip(pager: PagerState): PreviewStripState {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val itemPx = with(density) { stripItemWidth(LocalLookTokens.current).roundToPx() }
    val pitchPx = StripMath.pitch(itemPx, with(density) { StripSizes.gap.roundToPx() })
    val state = remember(pager) { PreviewStripState(pager, LazyListState(pager.currentPage), ThumbLoads(scope), scope) }
    SideEffect { state.pitchPx = pitchPx }

    // The pager leads: the strip follows its position (no strip item recomposes for it).
    LaunchedEffect(state, pitchPx) {
        snapshotFlow { pager.currentPage + pager.currentPageOffsetFraction }
            .distinctUntilChanged()
            .collect { position -> if (!state.scrub.driving) state.follow(position) }
    }
    // The strip leads from a drag until its fling and snap stop; the pager lands where it stopped.
    LaunchedEffect(state, pitchPx) {
        snapshotFlow { state.list.isScrollInProgress }.collect { scrolling ->
            val now = SystemClock.uptimeMillis()
            if (scrolling) {
                state.scrub.begin(pager.currentPage, now)
                state.scrub.move(state.centredNow(), now)
            } else if (state.scrub.driving) {
                state.scrub.move(state.centredNow(), now)
                state.land(state.scrub.end(pager.currentPage))
                state.resumeLoads()
            }
        }
    }
    // While it leads: preview the middle item, pause the strip's loads during a fast fling, land after a rest.
    LaunchedEffect(state, pitchPx) {
        var last = -1
        snapshotFlow { state.centredNow() }.collectLatest { index ->
            val step = if (last < 0) 0 else index - last
            last = index
            if (!state.scrub.driving) return@collectLatest
            if (StripMath.flinging(step)) state.loads.pause() else state.resumeLoads()
            state.scrub.move(index, SystemClock.uptimeMillis())
            state.preview = state.scrub.preview(pager.currentPage)
            delay(REST_MS)
            state.resumeLoads()
            state.scrub.rested(pager.currentPage, SystemClock.uptimeMillis())?.let(state::land)
        }
    }
    return state
}

/**
 * The strip's place above the toolbar pill. Its room is kept while it fades in and out (a fade only), so the chrome
 * around it is not laid out again on each frame of the fade. It shows once the viewer's open is over, so its thumbnails
 * never cost the hero flight's frames, and while [shown].
 */
@Composable
internal fun PreviewStripSlot(state: PreviewStripState, shown: () -> Boolean, items: List<MediaItem>, colors: ViewerColors) {
    val context = LocalPlatformContext.current
    PreviewStripSlot(state, shown, remember(items, context) { MediaStripItems(items, context) }, colors)
}

@Composable
internal fun PreviewStripSlot(state: PreviewStripState, shown: () -> Boolean, items: StripItems, colors: ViewerColors) {
    val motion = LocalMotion.current
    val nav = LocalNavAnimatedVisibilityScope.current
    val entered by remember(nav) {
        derivedStateOf { nav == null || (nav.transition.currentState == EnterExitState.Visible && !nav.transition.isRunning) }
    }
    Box(Modifier.fillMaxWidth().height(StripSizes.strip)) {
        // Read here, so the strip showing (the end of the open, a zoom) recomposes this slot and not the viewer.
        AnimatedVisibility(visible = entered && shown(), enter = fadeIn(motion.effects()), exit = fadeOut(motion.effectsFast())) {
            PreviewStrip(state, items, colors)
        }
    }
}

/**
 * The strip itself (inside the viewer's bottom chrome). Tap an item to jump to it; drag or fling to scrub. Dot: square
 * photos and a white frame; other Looks: the tile corner (at most [Corners.thumb]) and an accent ring. TalkBack hears
 * one node, "Preview strip, Photo 12 of 340", with Previous and Next; the pager stays the main way to move.
 */
@Composable
private fun PreviewStrip(state: PreviewStripState, items: StripItems, colors: ViewerColors) {
    val tokens = LocalLookTokens.current
    val dot = LocalUiStyle.current.isDot
    val reduced by rememberUpdatedState(LocalMotion.current.reduced)
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val itemW = stripItemWidth(tokens)
    val corner = if (dot) Corners.none else minOf(tokens.tileCorner, Corners.thumb)
    val shape: Shape = if (dot) RectangleShape else RoundedCornerShape(corner)
    val ring = if (dot) Color.White else stripRingColor(colors)
    val placeholder = colors.content.copy(alpha = PLACEHOLDER_ALPHA)
    val play = rememberVectorPainter(Icons.Filled.PlayArrow)
    DisposableEffect(state) {
        state.attached = true
        onDispose { state.attached = false }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widthPx = constraints.maxWidth
        val itemPx = with(density) { itemW.roundToPx() }
        val sidePx = StripMath.sidePadding(widthPx, itemPx)
        val bucket = with(density) {
            StripMath.gridBucket(widthPx, tokens.columns, tokens.gap.roundToPx(), tokens.gridEdge.roundToPx(), tokens.tileAspect)
        }
        SideEffect { state.bucket = bucket }
        val fling = rememberSnapFlingBehavior(state.list, SnapPosition.Center)
        Box(
            Modifier
                .fillMaxWidth()
                .pointerInput(state, widthPx, itemPx, rtl) {
                    detectTapGestures { p ->
                        val x = if (rtl) widthPx - p.x else p.x
                        StripMath.tapped(x, widthPx, itemPx, state.list.firstVisibleItemIndex, state.list.firstVisibleItemScrollOffset, state.pitchPx, state.pager.pageCount)
                            ?.let { state.jump(it, reduced) }
                    }
                }
                // One ring, still, in the middle: the items slide under it, so a page change redraws nothing else.
                .drawWithCache {
                    val stroke = Stroke(StripSizes.ring.toPx())
                    val left = if (rtl) size.width - sidePx - itemPx else sidePx.toFloat()
                    onDrawWithContent {
                        drawContent()
                        drawRing(left, StripSizes.padding.toPx(), itemPx.toFloat(), StripSizes.item.toPx(), corner.toPx(), ring, stroke)
                    }
                },
        ) {
            LazyRow(
                state = state.list,
                contentPadding = with(density) { PaddingValues(horizontal = sidePx.toDp(), vertical = StripSizes.padding) },
                horizontalArrangement = Arrangement.spacedBy(StripSizes.gap),
                flingBehavior = fling,
                // Its items are not separate TalkBack stops: StripA11y speaks for the strip.
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
            ) {
                items(items.size, key = { items.key(it) }, contentType = { 0 }) { i ->
                    StripThumb(items, i, bucket, state.loads, shape, itemW, placeholder, play)
                }
            }
            StripA11y(state, items, Modifier.matchParentSize())
        }
    }
}

/**
 * The accent of the ring, readable on the viewer's background: the light accent on a dark viewer, the theme's own on a
 * light one. A light app theme's `primary` is dark (navy with wallpaper colours) and vanishes on the black viewer, so
 * there the ring takes `inversePrimary`, the light tone of the same accent.
 */
@Composable
private fun stripRingColor(colors: ViewerColors): Color {
    val cs = MaterialTheme.colorScheme
    return if (colors.lightIcons != LocalThemeFlags.current.dark) cs.inversePrimary else cs.primary
}

/** The ring around the middle slot: square under Dot ([corner] 0), else the item's corner plus the outset. */
private fun DrawScope.drawRing(left: Float, top: Float, width: Float, height: Float, corner: Float, color: Color, stroke: Stroke) {
    val o = StripSizes.ringOutset.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(left - o, top - o),
        size = Size(width + o * 2, height + o * 2),
        cornerRadius = CornerRadius(if (corner > 0f) corner + o else 0f),
        style = stroke,
    )
}

/** One node for TalkBack; it reads the page in its own scope, so only it recomposes when the page changes. */
@Composable
private fun StripA11y(state: PreviewStripState, items: StripItems, modifier: Modifier) {
    if (items.size == 0) return
    val page = state.pager.currentPage.coerceIn(0, items.size - 1)
    val reduced by rememberUpdatedState(LocalMotion.current.reduced)
    val position = StripText.position(page, items.size, items.isVideo(page))
    // Built once: they read the page when used, so a page change rebuilds only the position text.
    val actions = remember(state) {
        listOf(
            CustomAccessibilityAction("Previous") { state.jump(state.pager.currentPage - 1, reduced); true },
            CustomAccessibilityAction("Next") { state.jump(state.pager.currentPage + 1, reduced); true },
        )
    }
    Box(
        modifier.semantics {
            contentDescription = "Preview strip"
            stateDescription = position
            customActions = actions
        },
    )
}

/**
 * One item, cropped: its thumbnail request, with no size (`MediaTile`'s `Thumb`). While the strip's loads wait (a fast
 * fling) only a thumbnail already in memory shows. Videos carry a play mark.
 */
@Composable
private fun StripThumb(items: StripItems, index: Int, bucket: Int, loads: ThumbLoads, shape: Shape, width: Dp, placeholder: Color, play: Painter) {
    val request = items.request(index, bucket)
    val waits by remember(loads, index) { derivedStateOf { loads.waits(index) } }
    val box = Modifier
        .size(width, StripSizes.item)
        .clip(shape)
        .background(placeholder)
        .then(if (items.isVideo(index)) Modifier.drawWithContent { drawContent(); drawPlayMark(play) } else Modifier)
    if (request == null || (waits && !inMemory(items.loader, request))) {
        Spacer(box)
        return
    }
    AsyncImage(model = request, imageLoader = items.loader, contentDescription = null, contentScale = ContentScale.Crop, modifier = box)
}

private fun DrawScope.drawPlayMark(play: Painter) {
    val disc = StripSizes.glyphDisc.toPx()
    val inset = StripSizes.glyphInset.toPx()
    val c = Offset(inset + disc / 2, size.height - inset - disc / 2)
    drawCircle(PlayDisc, disc / 2, c)
    // The badge size, but never more than three fifths of the disc: the strip's disc is smaller than the grid's.
    val g = minOf(BadgeSizes.playGlyph.toPx(), disc * 0.6f)
    drawGlyph(play, c.x - g / 2, c.y - g / 2, g, Color.White)
}

/**
 * While the strip leads: the middle item's thumbnail fitted over the page, until the pager lands on it. The last one
 * stays under the next while it loads, so a fast scrub never flashes black. Decorative for TalkBack.
 */
@Composable
internal fun ScrubPreview(state: PreviewStripState, items: List<MediaItem>, background: Color) {
    val item = state.preview?.let { items.getOrNull(it) } ?: return
    val context = LocalPlatformContext.current
    val bucket = state.bucket
    // A new blur state starts from no placeholder: the last picture may be a sharp one of a folder blurred since.
    val blurred = PrivateBlur.current.isBlurred(item)
    val last = remember(PrivateBlur.current) { arrayOfNulls<MemoryCache.Key>(1) }
    val request = remember(item.uri, bucket, blurred) {
        val thumb = MediaThumb.of(item, bucket, blurred)
        ImageRequest.Builder(context).data(thumb).memoryCacheKey(thumb.cacheKey).placeholderMemoryCacheKey(last[0]).build()
    }
    Box(Modifier.fillMaxSize().background(background).clearAndSetSemantics {}) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { last[0] = it.result.memoryCacheKey },
        )
    }
}

private fun thumbRequest(context: PlatformContext, item: MediaItem, bucket: Int, blurred: Boolean): ImageRequest {
    val thumb = MediaThumb.of(item, bucket, blurred)
    return ImageRequest.Builder(context).data(thumb).memoryCacheKey(thumb.cacheKey).crossfade(THUMB_FADE_MS).build()
}

private fun inMemory(loader: ImageLoader, request: ImageRequest): Boolean {
    val key = request.memoryCacheKey ?: return false
    return loader.memoryCache?.get(MemoryCache.Key(key)) != null
}

private const val PLACEHOLDER_ALPHA = 0.12f
/** As the grid's tiles: thumbnails not already in memory fade in this fast. */
private const val THUMB_FADE_MS = 120
/** As the grid's badge pill: the lightest backing white may sit on over any photo (design 2.9). */
private val PlayDisc = Color.Black.copy(alpha = 0.55f)
