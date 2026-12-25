package com.markfoundry.gallery.ui.memories

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope.OverlayClip
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Memory
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.LocalSharedTransitionScope
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.CoverSubtitleSize
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.thumbs.MediaThumb

/** The sizes of design 5.4 and 5.37, from the spacing grid (no raw dp in screens). */
internal object MemorySizes {
    /** Strip and Recent days cards: 118 dp wide at 3:4. */
    val stripWidth: Dp = Spacing.xxl * 2 + Spacing.l - Spacing.xs / 2
    const val STRIP_ASPECT = 3f / 4f
    const val GRID_ASPECT = 4f / 5f
    const val WIDE_ASPECT = 16f / 9f
    const val HERO_ASPECT = 3f / 2f

    /** 10 dp between cards. */
    val gap: Dp = Spacing.s + Spacing.xs / 2

    /** How far a strip cover drifts while the row scrolls (design 5.37: 8 dp). */
    val parallax: Dp = Spacing.s
}

/** Where a card goes on screen. */
internal enum class CardStyle(val aspect: Float) { STRIP(MemorySizes.STRIP_ASPECT), GRID(MemorySizes.GRID_ASPECT), WIDE(MemorySizes.WIDE_ASPECT) }

/** A shared-bounds pair (card and hero): the key both sides use and the transition scope that runs it. */
@Immutable
internal class SharedMemory(val key: String, val scope: AnimatedVisibilityScope)

/**
 * Card to hero and back (design 7.1: "memory card to memory hero" with `spatial`). Nothing under reduced motion
 * (the screens cross-fade instead) or outside the shell's shared-transition scope.
 */
@Composable
internal fun Modifier.memoryBounds(shared: SharedMemory?): Modifier {
    val transition = LocalSharedTransitionScope.current
    val motion = LocalMotion.current
    if (shared == null || transition == null || motion.reduced) return this
    return with(transition) {
        this@memoryBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(shared.key),
            animatedVisibilityScope = shared.scope,
            boundsTransform = remember(motion) { BoundsTransform { _, _ -> motion.spatial(Rect.VisibilityThreshold) } },
            clipInOverlayDuringTransition = OverlayClip(GalleryShape.l),
        )
    }
}

/** A thumbnail request about [widthPx] wide (see [thumbSize]). */
internal fun thumbFor(item: MediaItem, widthPx: Int): MediaThumb = MediaThumb(item.uri, thumbSize(widthPx))

/** Rounded up to a 256 px step (256 to 1280), so the strip and the Memories screen share cached thumbnails. */
internal fun thumbSize(widthPx: Int): Int = ((widthPx + 255) / 256 * 256).coerceIn(256, 1280)

@Composable
internal fun cardThumbPx(style: CardStyle): Int {
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize.width
    return when (style) {
        CardStyle.STRIP -> with(density) { MemorySizes.stripWidth.roundToPx() }
        CardStyle.GRID -> window / 2
        CardStyle.WIDE -> window
    }
}

/**
 * A memory card (design 5.37): the cover cropped to [style]'s shape with 20 dp corners, the title and subtitle on the
 * bottom gradient (2.9), press scale 0.97, a long press menu with "Hide this memory" (also a TalkBack action, so
 * nothing needs the long press). [parallax] (strip only) is the card's position in its row, -1 to 1, read while
 * drawing; the cover drifts up to 8 dp against the scroll.
 */
@Composable
internal fun MemoryCard(
    memory: Memory,
    style: CardStyle,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    spoken: String = memory.spoken,
    subtitle: String = if (style == CardStyle.STRIP) memory.shortSubtitle else memory.subtitle,
    onHide: (() -> Unit)? = null,
    parallax: (() -> Float)? = null,
    shared: SharedMemory? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHaptics.current
    val reduced = LocalMotion.current.reduced
    var menu by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val shiftPx = with(density) { MemorySizes.parallax.toPx() }
    val px = cardThumbPx(style)
    Box(modifier.pressScale(interaction)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(style.aspect)
                .memoryBounds(shared)
                .clip(GalleryShape.l)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = ripple(),
                    onLongClick = onHide?.let {
                        {
                            haptics.perform(HapticFeedbackType.LongPress)
                            menu = true
                        }
                    },
                    onClick = onClick,
                )
                .clearAndSetSemantics {
                    contentDescription = spoken
                    role = Role.Button
                    onClick { onClick(); true }
                    if (onHide != null) customActions = listOf(CustomAccessibilityAction(HIDE) { onHide(); true })
                },
        ) {
            AsyncImage(
                model = thumbFor(memory.cover, px),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (parallax == null || reduced) Modifier else Modifier.graphicsLayer {
                            // Wide enough that the drift never shows an edge.
                            val scale = 1f + 2 * shiftPx / size.width.coerceAtLeast(1f)
                            scaleX = scale
                            scaleY = scale
                            translationX = -parallax().coerceIn(-1f, 1f) * shiftPx
                        },
                    ),
            )
            CoverLabel(memory.title, subtitle, wide = style == CardStyle.WIDE, modifier = Modifier.align(Alignment.BottomStart))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(HIDE) },
                leadingIcon = { Icon(Icons.Outlined.VisibilityOff, contentDescription = null) },
                onClick = {
                    menu = false
                    onHide?.invoke()
                },
            )
        }
    }
}

internal const val HIDE = "Hide this memory"

/**
 * The black gradient over the bottom 45% and the white title and subtitle on it (design 2.9). At large font scales
 * the label can grow past that, so the gradient starts a little above the label instead (read in the draw phase).
 */
@Composable
private fun CoverLabel(title: String, subtitle: String?, wide: Boolean, modifier: Modifier = Modifier) {
    var labelPx by remember { mutableIntStateOf(0) }
    Box(
        Modifier.fillMaxSize().drawWithCache {
            val start = minOf(SCRIM_START, 1f - (labelPx + Spacing.s.toPx()) / size.height).coerceAtLeast(0f)
            val scrim = Brush.verticalGradient(0f to Color.Transparent, start to Color.Transparent, 1f to Color.Black.copy(alpha = SCRIM_ALPHA))
            onDrawBehind { drawRect(scrim) }
        },
    )
    Column(modifier.onSizeChanged { labelPx = it.height }.padding(if (wide) Spacing.m else Spacing.sm)) {
        Text(
            title,
            style = if (wide) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
            color = Color.White,
            // One line with an ellipsis at any font size (design 8).
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = if (wide) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelSmall.copy(fontSize = CoverSubtitleSize),
                color = Color.White.copy(alpha = SUBTITLE_ALPHA),
                // Supporting text wraps to two lines before it ellipsizes (design 8).
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val SCRIM_START = 0.55f
private const val SCRIM_ALPHA = 0.62f
private const val SUBTITLE_ALPHA = 0.85f

/** The tonal last card of the strip (design 5.4): an arrow in a circle and "See all". */
@Composable
internal fun SeeAllCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .pressScale(interaction)
            .width(MemorySizes.stripWidth)
            .aspectRatio(MemorySizes.STRIP_ASPECT)
            .clip(GalleryShape.l)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .combinedClickable(interactionSource = interaction, indication = ripple(), onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = "See all memories"
                role = Role.Button
                onClick { onClick(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Box(
                Modifier.background(MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = WELL_ALPHA), GalleryShape.full).padding(Spacing.sm),
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Text("See all", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

private const val WELL_ALPHA = 0.12f

/** A card-shaped placeholder in `surfaceContainer` (design 5.46: loading shows the final layout, no spinner). */
@Composable
internal fun CardPlaceholder(style: CardStyle, modifier: Modifier = Modifier) {
    Box(modifier.aspectRatio(style.aspect).background(MaterialTheme.colorScheme.surfaceContainer, GalleryShape.l))
}

/** A section heading of the Memories screen (titleMedium, a heading for TalkBack). */
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(top = Spacing.s).semantics { heading() },
    )
}

/** The placeholder of a section title. */
@Composable
internal fun TitlePlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(top = Spacing.sm, bottom = Spacing.xs)
            .width(Spacing.xxl * 2)
            .height(Spacing.m)
            .background(MaterialTheme.colorScheme.surfaceContainer, GalleryShape.full),
    )
}
