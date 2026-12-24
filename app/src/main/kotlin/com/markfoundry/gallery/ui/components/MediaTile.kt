package com.markfoundry.gallery.ui.components

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.dot.dotPickSpec
import com.markfoundry.gallery.ui.components.dot.dotTileLayer
import com.markfoundry.gallery.ui.components.dot.drawDotSelection
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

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
private val LeadScrim = Color.Black.copy(alpha = 0.62f)
/** The lead photo's text inset; the grid measures the text to fit inside it. */
internal val LEAD_PAD = 14.dp
private val LeadPadBottom = 10.dp

/** Thumbnails that were not already in memory fade in this fast (design 2.9); cached ones appear at once. */
private const val THUMB_FADE_MS = 120

/** The text drawn on a Magazine lead photo, laid out by the grid. */
internal class LeadText(val layout: TextLayoutResult)

/**
 * One photo or video in a grid (design 2.9 and 7.5). Tiles have no pointer input of their own: the grid's single
 * gesture handler drives [pressed], taps and long presses, so a long press never also counts as a tap. Everything
 * that changes often is read while drawing: the [corner] token, the shared [checks] fade, the selection spring.
 *
 * Selected: the photo scales to 0.84 with 16 dp corners inside a 3 dp `primary` ring and gets a filled check;
 * the other tiles in selection mode show an open white ring. The tile whose id is the shared target (the one being
 * opened, or the one the viewer is returning to) registers the shared bounds with the viewer page (design 7.1).
 * Dot draws its own selection instead (`drawDotSelection`, DESIGN-DOT 7.D4): no scale, the photo steps inward.
 */
@Composable
internal fun MediaTile(
    item: MediaItem,
    height: Dp,
    thumbPx: Int,
    corner: State<Dp>,
    fit: Boolean,
    selected: Boolean,
    checks: State<Float>,
    pressed: Boolean,
    badges: TileBadges,
    duration: TextLayoutResult?,
    lead: LeadText?,
    semantics: TileSemantics,
    modifier: Modifier = Modifier,
    source: TileSource? = null,
) {
    val motion = LocalMotion.current
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val picked by animateFloatAsState(if (selected) 1f else 0f, if (dot) dotPickSpec(motion.reduced) else motion.spatialFast(), label = "picked")
    val press by animateFloatAsState(if (pressed) PRESS_SCALE_CARD else 1f, motion.spatialFast(), label = "press")
    // Read while drawing: the photo shrinks and its corner rounds to Corners.m as it is selected.
    fun tileScale() = lerp(1f, SELECTED_SCALE, picked) * press
    fun tileCorner() = lerp(corner.value, Corners.m, picked)
    val heart = animateFloatAsState(if (item.favorite) 1f else 0f, motion.tweenOrFade(HEART_POP_MS, easing = LinearEasing), label = "heart")
    val primary = scheme.primary
    val onPrimary = scheme.onPrimary
    val onSurface = scheme.onSurface
    val surface = scheme.surface

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .semantics(mergeDescendants = true) {
                contentDescription = semantics.description()
                role = Role.Image
                this.selected = selected
                onClick(label = semantics.clickLabel) { semantics.onClick(); true }
                onLongClick(label = "Select") { semantics.onLongClick(); true }
                customActions = semantics.actions()
            }
            .drawWithContent {
                drawContent()
                if (dot) {
                    drawDotSelection(picked, checks.value, onSurface, surface, badges.check)
                    return@drawWithContent
                }
                val box = scaledBox(tileScale())
                val c = tileCorner().toPx()
                if (picked > 0f) {
                    val o = (RingOffset + RingWidth / 2).toPx()
                    drawRoundRect(
                        color = primary,
                        topLeft = Offset(box.left - o, box.top - o),
                        size = Size(box.width + o * 2, box.height + o * 2),
                        cornerRadius = CornerRadius(c + o),
                        style = Stroke(RingWidth.toPx()),
                        alpha = picked,
                    )
                }
                val shown = checks.value
                if (shown > 0f) {
                    val inset = CheckInset.toPx()
                    val start = if (layoutDirection == LayoutDirection.Rtl) box.right - inset else box.left + inset
                    val open = OpenRingSize.toPx()
                    val cy = box.top + inset + CheckSize.toPx() / 2
                    val cx = if (layoutDirection == LayoutDirection.Rtl) start - CheckSize.toPx() / 2 else start + CheckSize.toPx() / 2
                    val openAlpha = shown * (1f - picked)
                    if (openAlpha > 0f) {
                        drawCircle(OpenRingShade, open / 2 + OpenRingOutline.toPx() / 2 + OpenRingStroke.toPx() / 2, Offset(cx, cy), alpha = openAlpha, style = Stroke(OpenRingOutline.toPx()))
                        drawCircle(Color.White, open / 2, Offset(cx, cy), alpha = openAlpha, style = Stroke(OpenRingStroke.toPx()))
                    }
                    if (picked > 0f) {
                        // The check pops in from half size (design 7.5).
                        val r = CheckSize.toPx() / 2 * (0.5f + 0.5f * picked)
                        drawCircle(primary, r, Offset(cx, cy), alpha = picked)
                        val g = CheckGlyph.toPx() * (0.5f + 0.5f * picked)
                        drawGlyph(badges.check, cx - g / 2, cy - g / 2, g, onPrimary, alpha = picked)
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .sharedTile(item.id, corner)
                .graphicsLayer {
                    if (dot) {
                        dotTileLayer(picked, press, corner.value)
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
                    if (lead != null) drawLead(lead)
                    drawTileBadges(full, badges, item.isVideo, heart.value, heartPop(heart.value, motion.reduced), duration)
                },
        ) {
            Thumb(item, thumbPx, fit, source)
        }
    }
}

/** The photo's rectangle after scaling about its centre. */
private fun DrawScope.scaledBox(scale: Float): Rect {
    val w = size.width * scale
    val h = size.height * scale
    return Rect(Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h))
}

/** The day on a lead photo: white text on a bottom gradient, black 0 to 62% over the bottom 45% (design 2.9). */
private fun DrawScope.drawLead(lead: LeadText) {
    val top = size.height * 0.55f
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, LeadScrim), startY = top, endY = size.height), topLeft = Offset(0f, top))
    val h = lead.layout.size.height
    drawText(lead.layout, topLeft = Offset(LEAD_PAD.toPx(), size.height - LeadPadBottom.toPx() - h))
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
 * The thumbnail. While a new size loads (after a column change) the previous bitmap stays as the placeholder,
 * so zooming never flashes empty tiles. [fit] (ORIGINAL tiles) shows the whole photo inside the cell. A [source]
 * (the Vault) supplies the picture instead of the system thumbnail.
 */
@Composable
private fun Thumb(item: MediaItem, sizePx: Int, fit: Boolean, source: TileSource?) {
    val context = LocalPlatformContext.current
    val last = remember { arrayOfNulls<MemoryCache.Key>(1) }
    val request = remember(item.id, item.isVideo, sizePx, source) {
        ImageRequest.Builder(context)
            .let { b -> if (source != null) source.image(b, item, sizePx) else b.data(MediaThumb(item.uri, sizePx)) }
            .placeholderMemoryCacheKey(last[0])
            .crossfade(THUMB_FADE_MS)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
        onSuccess = { last[0] = it.result.memoryCacheKey },
    )
}

/** What TalkBack gets from a tile (design 8): its description, what a tap does, and the custom actions. */
internal class TileSemantics(
    /** Built only when accessibility asks for it. */
    val description: () -> String,
    val clickLabel: String,
    val onClick: () -> Unit,
    val onLongClick: () -> Unit,
    val actions: () -> List<CustomAccessibilityAction>,
)

private val describeDate: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/** "Photo, 24 Dec 2026", "Video, 42 seconds, 24 Dec 2026, favorite" (design 5.4). */
internal fun tileDescription(item: MediaItem, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val kind = if (item.isVideo) "Video, ${spokenDuration(item.durationMs)}" else "Photo"
    val date = if (item.takenMs > 0) Instant.ofEpochMilli(item.takenMs).atZone(zone).format(describeDate.withLocale(locale)) else null
    val fav = if (item.favorite) ", favorite" else ""
    return if (date != null) "$kind, $date$fav" else "$kind$fav"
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
