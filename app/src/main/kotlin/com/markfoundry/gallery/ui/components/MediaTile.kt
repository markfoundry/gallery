package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.ui.theme.Spacing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import com.markfoundry.gallery.cloudgrid.BackupMarks
import com.markfoundry.gallery.ui.cloudgrid.CloudGridRules
import androidx.compose.ui.graphics.toArgb
import coil3.request.CachePolicy
import com.markfoundry.gallery.ui.cloudgrid.CloudGridSession
import com.markfoundry.gallery.ui.cloudgrid.CloudGridText
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.DatePatterns
import com.markfoundry.gallery.domain.DateSkeleton
import com.markfoundry.gallery.ui.components.dot.dotPickSpec
import com.markfoundry.gallery.ui.components.dot.dotTileLayer
import com.markfoundry.gallery.ui.components.dot.drawDotSelection
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope

/** A selected tile shrinks to this, inside its ring (design 2.9). */
internal const val SELECTED_SCALE = 0.84f
private val RingWidth = 3.dp
private val RingOffset = 3.dp
private val CheckInset = 6.dp
/** The selection check circle, on tiles and on section headers. */
internal val CheckSize = 22.dp
private val CheckGlyph = 16.dp
private val OpenRingSize = 20.dp
private val OpenRingStroke = 2.dp
private val OpenRingOutline = 1.dp
private val OpenRingShade = Color.Black.copy(alpha = 0.25f)

/** Thumbnails that were not already in memory fade in this fast (design 2.9); cached ones appear at once. */
private const val THUMB_FADE_MS = 120

/**
 * What every tile of one grid shares, built once per grid (docs/PERFORMANCE.md, round 4): composing a tile then
 * allocates almost nothing besides its own state. [corner] and [checks] are read while drawing; [press] is the grid's
 * one press animation; [loads] pauses thumbnail loads while the fast scroller is dragged; [scope] runs the tile
 * animations that do start (selection, favourite).
 */
@Stable
internal class TileShared(
    val corner: State<Dp>,
    val checks: State<Float>,
    val press: PressFeedback,
    val a11y: TileA11y,
    val loads: ThumbLoads,
    val scope: CoroutineScope,
    val fit: Boolean,
    val source: TileSource?,
    val dot: Boolean,
    motion: MotionTokens,
    /** Which files are backed up, or null for a grid that shows no backup marks. **Read only while drawing**: a change draws tiles again, it composes none. */
    val marks: State<BackupMarks>? = null,
) {
    val pickSpec: AnimationSpec<Float> = if (dot) dotPickSpec(motion.reduced) else motion.spatialFast()
    val heartSpec: AnimationSpec<Float> = motion.tweenOrFade(HEART_POP_MS, easing = LinearEasing)
    val reduced: Boolean = motion.reduced
}

/**
 * What TalkBack gets from the tiles of one grid (design 8): descriptions, what a tap does, the custom actions. Built
 * only when accessibility asks; [selecting] is read inside the semantics block, so starting a selection does not
 * recompose the tiles. [items], [actions] and [source] are snapshot state for the same reason: a tile that does not
 * recompose when the grid's list or actions change still gets its semantics built again.
 */
@Stable
internal class TileA11y(
    private val selection: SelectionState,
    private val selecting: State<Boolean>,
    private val tap: (row: Int) -> Unit,
) {
    var items: List<MediaItem> by mutableStateOf(emptyList(), referentialEqualityPolicy())
    var actions: TileActions? by mutableStateOf(null, referentialEqualityPolicy())
    var source: TileSource? by mutableStateOf(null, referentialEqualityPolicy())

    /** Which files are backed up (null: this grid shows no backup marks): said after a marked tile's words. */
    var marks: State<BackupMarks>? by mutableStateOf(null, referentialEqualityPolicy())

    fun describe(item: MediaItem): String =
        source?.describe?.invoke(item) ?: (tileDescription(item) + if (CloudGridRules.marked(marks?.value, item.id)) ", ${CloudGridText.SPOKEN_BACKED_UP}" else "")

    fun clickLabel(selected: Boolean): String = when {
        !selecting.value -> "Open"
        selected -> "Deselect"
        else -> "Select"
    }

    fun onClick(row: Int) = tap(row)

    fun onLongClick(id: Long) = selection.toggle(id)

    fun customActions(item: MediaItem, itemIndex: Int): List<CustomAccessibilityAction> =
        tileAccessibilityActions(item, itemIndex, items, selection, actions) + (source?.actions?.invoke(item) ?: emptyList())
}

/**
 * One photo or video in a grid (design 2.9 and 7.5). Tiles have no pointer input of their own: the grid's single
 * gesture handler drives the press, taps and long presses, so a long press never also counts as a tap. Everything
 * that changes often is read while drawing: the corner token, the shared checks fade, the press, the selection.
 *
 * Selected: the photo scales to 0.84 with 16 dp corners inside a 3 dp `primary` ring and gets a filled check;
 * the other tiles in selection mode show an open white ring. The tile whose id is the shared target (the one being
 * opened, or the one the viewer is returning to) registers the shared bounds with the viewer page (design 7.1).
 * Dot draws its own selection instead (`drawDotSelection`, DESIGN-DOT 7.D4): no scale, the photo steps inward.
 *
 * One layout node (the image) carries the whole tile; [row] is its lazy-grid row and [itemIndex] its index in the
 * grid's items.
 */
@Composable
internal fun MediaTile(
    item: MediaItem,
    row: Int,
    itemIndex: Int,
    height: Dp,
    thumbPx: Int,
    selected: Boolean,
    badges: TileBadges,
    duration: TextLayoutResult?,
    shared: TileShared,
    modifier: Modifier = Modifier,
    // statsblur: the item's folder is blurred (docs/PRIVATE-BLUR.md), so its thumbnail is the blurred tile.
    blurred: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val dot = shared.dot
    val picked = rememberTileFloat(if (selected) 1f else 0f, shared.pickSpec, shared.scope)
    val heart = rememberTileFloat(if (item.favorite) 1f else 0f, shared.heartSpec, shared.scope)
    val id = item.id
    val corner = shared.corner
    val checks = shared.checks
    val press = shared.press
    val a11y = shared.a11y
    // Read while drawing: the photo shrinks and its corner rounds to Corners.m as it is selected.
    fun tileScale() = lerp(1f, SELECTED_SCALE, picked.value) * press.scaleOf(id)
    fun tileCorner() = lerp(corner.value, Corners.m, picked.value)
    val primary = scheme.primary
    val onPrimary = scheme.onPrimary
    val onSurface = scheme.onSurface
    val surface = scheme.surface
    val reduced = shared.reduced

    val tile = modifier
        .fillMaxWidth()
        .height(height)
        .semantics(mergeDescendants = true) {
            contentDescription = a11y.describe(item)
            role = Role.Image
            this.selected = selected
            onClick(label = a11y.clickLabel(selected)) { a11y.onClick(row); true }
            onLongClick(label = "Select") { a11y.onLongClick(id); true }
            customActions = a11y.customActions(item, itemIndex)
        }
        .drawWithContent {
            drawContent()
            val p = picked.value
            if (dot) {
                drawDotSelection(p, checks.value, onSurface, surface, badges.check)
                return@drawWithContent
            }
            val box = scaledBox(tileScale())
            val c = tileCorner().toPx()
            if (p > 0f) {
                val o = (RingOffset + RingWidth / 2).toPx()
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(box.left - o, box.top - o),
                    size = Size(box.width + o * 2, box.height + o * 2),
                    cornerRadius = CornerRadius(c + o),
                    style = Stroke(RingWidth.toPx()),
                    alpha = p,
                )
            }
            val shown = checks.value
            if (shown > 0f) {
                val inset = CheckInset.toPx()
                val start = if (layoutDirection == LayoutDirection.Rtl) box.right - inset else box.left + inset
                val open = OpenRingSize.toPx()
                val cy = box.top + inset + CheckSize.toPx() / 2
                val cx = if (layoutDirection == LayoutDirection.Rtl) start - CheckSize.toPx() / 2 else start + CheckSize.toPx() / 2
                val openAlpha = shown * (1f - p)
                if (openAlpha > 0f) {
                    drawCircle(OpenRingShade, open / 2 + OpenRingOutline.toPx() / 2 + OpenRingStroke.toPx() / 2, Offset(cx, cy), alpha = openAlpha, style = Stroke(OpenRingOutline.toPx()))
                    drawCircle(Color.White, open / 2, Offset(cx, cy), alpha = openAlpha, style = Stroke(OpenRingStroke.toPx()))
                }
                if (p > 0f) {
                    // The check pops in from half size (design 7.5).
                    val r = CheckSize.toPx() / 2 * (0.5f + 0.5f * p)
                    drawCircle(primary, r, Offset(cx, cy), alpha = p)
                    val g = CheckGlyph.toPx() * (0.5f + 0.5f * p)
                    drawGlyph(badges.check, cx - g / 2, cy - g / 2, g, onPrimary, alpha = p)
                }
            }
        }
        .sharedTile(id, corner)
        .graphicsLayer {
            if (dot) {
                dotTileLayer(picked.value, press.scaleOf(id), corner.value)
                return@graphicsLayer
            }
            val s = tileScale()
            scaleX = s
            scaleY = s
            shape = RoundedCornerShape(tileCorner())
            clip = true
        }
        .background(scheme.surfaceContainer)
        .drawWithContent {
            drawContent()
            val full = Rect(Offset.Zero, size)
            val h = heart.value
            drawTileBadges(full, badges, item.isVideo, h, heartPop(h, reduced), duration, gif = item.mime == "image/gif") // formats
            if (CloudGridRules.marked(shared.marks?.value, id)) drawBackedUpMark(full, badges)
        }
    Thumb(item, row, thumbPx, shared, tile, blurred)
}

/** The photo's rectangle after scaling about its centre. */
private fun DrawScope.scaledBox(scale: Float): Rect {
    val w = size.width * scale
    val h = size.height * scale
    return Rect(Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h))
}

/**
 * The tile side of the grid-to-viewer contract (BUILDERS3): only the tile whose id is `LocalSharedMediaTarget.current.id`
 * registers shared bounds, under the key the viewer page uses, and only when both scopes exist (not in previews or
 * tests) and motion is not reduced (7.10: then the open is a cross-fade).
 */
@Composable
private fun Modifier.sharedTile(id: Long, corner: State<Dp>): Modifier {
    val target = LocalSharedMediaTarget.current
    val isTarget by remember(target, id) { derivedStateOf { target.id == id } }
    val transition = LocalSharedTransitionScope.current
    val visibility = LocalNavAnimatedVisibilityScope.current
    val motion = LocalMotion.current
    if (!isTarget || transition == null || visibility == null || motion.reduced) return this
    return with(transition) {
        this@sharedTile.sharedBounds(
            sharedContentState = rememberSharedContentState(sharedMediaKey(id)),
            animatedVisibilityScope = visibility,
            boundsTransform = remember(motion) { BoundsTransform { _, _ -> motion.hero(Rect.VisibilityThreshold) } },
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(corner.value)),
        )
    }
}

/**
 * The thumbnail, drawn by the tile's own node ([tile] is the tile's whole modifier chain). While a new size loads
 * (after a column change) the previous bitmap stays as the placeholder, so zooming never flashes empty tiles. ORIGINAL
 * tiles ([TileShared.fit]) show the whole photo inside the cell. A [TileShared.source] (the Vault) supplies the
 * picture instead of the system thumbnail. While loads are paused a picture that is not in memory leaves the
 * placeholder.
 */
@Composable
private fun Thumb(item: MediaItem, row: Int, sizePx: Int, shared: TileShared, modifier: Modifier, blurred: Boolean) {
    val context = LocalPlatformContext.current
    val source = shared.source
    // A new blur state starts from no placeholder: the previous picture may be the sharp (or the blurred) one. So does a new source: the
    // Cloud library hands the grid a new one whenever its list changes, and an entry that turned private must not show its sharp tile meanwhile.
    val last = remember(blurred, source) { arrayOfNulls<MemoryCache.Key>(1) }
    // A photo this phone moved to the cloud (docs/CLOUD_GRID.md): its tile is the kept thumbnail, opened in memory by the cloud fetcher.
    val moved = item.isCloudOnly && source == null
    // While its file is still in this phone's Trash, the tile is that file's own thumbnail (as the Trash screen draws it): no network, no
    // kept preview needed. If the file is gone after all (Trash was emptied), the load fails and the tile falls back to the kept preview.
    val ownFailed = if (moved && item.cloud?.inTrashUntilSec.let { it != null && it > 0 }) remember(item.id) { mutableStateOf(false) } else null
    val own = if (moved) CloudGridRules.ownThumb(item, ownFailed?.value ?: true) else null
    val paper = if (moved) MaterialTheme.colorScheme.surfaceContainerHigh.toArgb() else 0
    val ink = if (moved) MaterialTheme.colorScheme.onSurfaceVariant.toArgb() else 0
    val wake = if (moved) CloudGridSession.epoch.intValue else 0
    val request = remember(item.id, item.isVideo, sizePx, source, blurred, moved, paper, ink, wake, own != null) {
        ImageRequest.Builder(context)
            .let { b ->
                if (source != null) {
                    source.image(b, item, sizePx)
                } else if (own != null) {
                    val thumb = MediaThumb.of(own, sizePx, blurred)
                    b.data(thumb).memoryCacheKey(thumb.cacheKey)
                } else if (moved) {
                    val thumb = CloudGridSession.thumbOf(item, sizePx, blurred, paper, ink, wake)
                    // Never a disk cache for a decrypted picture.
                    b.data(thumb).memoryCacheKey(thumb.cacheKey).diskCachePolicy(CachePolicy.DISABLED)
                } else {
                    val thumb = MediaThumb.of(item, sizePx, blurred)
                    // No .size(sizePx): with it Coil starts the request in onRemembered, which moved the work into
                    // the node's first apply without saving any (docs/PERFORMANCE.md, round 4). The key lets a paused
                    // tile look the thumbnail up.
                    b.data(thumb).memoryCacheKey(thumb.cacheKey)
                }
            }
            .placeholderMemoryCacheKey(last[0])
            .crossfade(THUMB_FADE_MS)
            .build()
    }
    val loads = shared.loads
    val waits by remember(loads, row) { derivedStateOf { loads.waits(row) } }
    if (source == null && waits && !inMemory(context, request)) {
        Spacer(modifier)
        return
    }
    if (own != null) {
        // The phone's own thumbnail has no cloud mark in it (the kept preview's is drawn into its picture): it is drawn over it here.
        Box(modifier) {
            AsyncImage(
                model = request,
                contentDescription = null,
                imageLoader = SingletonImageLoader.get(context),
                contentScale = if (shared.fit) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { last[0] = it.result.memoryCacheKey },
                onError = { ownFailed?.value = true },
            )
            Box(
                Modifier.align(Alignment.BottomStart).padding(Spacing.xs).size(Spacing.l).background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.Cloud, contentDescription = null, tint = Color.White, modifier = Modifier.size(Spacing.m)) }
        }
        return
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        imageLoader = source?.loader ?: SingletonImageLoader.get(context),
        contentScale = if (shared.fit) ContentScale.Fit else ContentScale.Crop,
        modifier = modifier,
        onSuccess = { last[0] = it.result.memoryCacheKey },
    )
}

private fun inMemory(context: coil3.PlatformContext, request: ImageRequest): Boolean {
    val key = request.memoryCacheKey ?: return false
    return SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(key)) != null
}

/** "Photo, 24 Dec 2026", "Video, 42 seconds, 24 Dec 2026, favorite" (design 5.4). */
internal fun tileDescription(item: MediaItem, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    // A moved video's record has no length: it is said as a video, not as one of no seconds.
    val kind = if (!item.isVideo) "Photo" else if (item.isCloudOnly && item.durationMs <= 0) "Video" else "Video, ${spokenDuration(item.durationMs)}"
    val date = if (item.takenMs > 0) Instant.ofEpochMilli(item.takenMs).atZone(zone).format(DatePatterns.formatter(DateSkeleton.DAY_MONTH_YEAR, locale)) else null
    val fav = if (item.favorite) ", favourite" else ""
    val cloud = item.cloud?.let { ", " + CloudGridText.spoken(it.inTrashUntilSec, it.lost, zone, locale) }.orEmpty()
    return if (date != null) "$kind, $date$fav$cloud" else "$kind$fav$cloud"
}

/** "42 seconds", "1 minute 5 seconds", "1 hour 2 minutes". */
internal fun spokenDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    fun unit(n: Long, word: String) = "$n $word${if (n == 1L) "" else "s"}"
    return when {
        h > 0 -> listOfNotNull(unit(h, "hour"), m.takeIf { it > 0 }?.let { unit(it, "minute") }).joinToString(" ")
        m > 0 -> listOfNotNull(unit(m, "minute"), s.takeIf { it > 0 }?.let { unit(it, "second") }).joinToString(" ")
        else -> unit(s, "second")
    }
}

fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Placement springs for tiles moving in a grid (design 7.8). */
internal fun MotionTokens.tilePlacement() = spatial(IntOffset.VisibilityThreshold)
