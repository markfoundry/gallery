package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.CoverSubtitleSize
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.HeaderSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** Where the label gradient starts (top of the bottom 45%) and how dark it ends (design 2.9). */
internal const val COVER_SCRIM_START = 0.55f
internal const val COVER_SCRIM_ALPHA = 0.62f

/**
 * A photo cover with its title written on it (design 6.5 and 2.9): collections, memories, places, trips, album covers.
 * [image] is a Coil model (for example `MediaThumb(uri, px)`); null shows the tonal placeholder. The label sits on a
 * black gradient over the bottom 45%; [badge] is a small pill at the top end ("Pinned", a count). Presses scale to
 * 0.97. Pass [corner] = `LocalLookTokens.current.albumCorner` in the Library album grid.
 * Dot (DESIGN-DOT 5, "cover cards"): a square-cut photo with the caption UNDER it in mono, no gradient, and the
 * badge as a mono pill on the photo. The card then grows by the caption, so give it a width rather than a size.
 */
@Composable
fun CoverCard(
    title: String,
    image: Any?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badge: String? = null,
    corner: Dp = Corners.l,
    aspectRatio: Float = 1f,
    /** The caller ticks through LocalHaptics (the Haptics setting rules); the card's own long press stays silent. */
    onLongClick: (() -> Unit)? = null,
    /** What TalkBack calls the long press ("Album options"); null leaves it unnamed. */
    onLongClickLabel: String? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val interaction = remember { MutableInteractionSource() }
    if (LocalUiStyle.current.isDot) {
        DotCoverCard(title, image, onClick, modifier, subtitle, badge, aspectRatio, onLongClick, onLongClickLabel, interaction, overlay)
        return
    }
    val shape = RoundedCornerShape(corner)
    Box(
        modifier
            .pressScale(interaction)
            .aspectRatio(aspectRatio)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(interaction, ripple(), role = Role.Button, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, hapticFeedbackEnabled = false, onClick = onClick)
                } else {
                    Modifier.clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
                },
            )
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(title, subtitle, badge).joinToString(", ") },
    ) {
        if (image != null) {
            AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val scrim = Brush.verticalGradient(
                    0f to Color.Transparent,
                    COVER_SCRIM_START to Color.Transparent,
                    1f to Color.Black.copy(alpha = COVER_SCRIM_ALPHA),
                )
                onDrawBehind { drawRect(scrim) }
            },
        )
        Column(Modifier.align(Alignment.BottomStart).padding(Spacing.sm)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = CoverSubtitleSize),
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (badge != null) {
            Text(
                badge,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(Spacing.s)
                    .background(Color.Black.copy(alpha = 0.55f), GalleryShape.full)
                    .padding(horizontal = Spacing.s, vertical = HeaderSizes.coverLabelPadVertical),
            )
        }
        overlay()
    }
}

@Composable
private fun DotCoverCard(
    title: String,
    image: Any?,
    onClick: () -> Unit,
    modifier: Modifier,
    subtitle: String?,
    badge: String?,
    aspectRatio: Float,
    onLongClick: (() -> Unit)?,
    onLongClickLabel: String?,
    interaction: MutableInteractionSource,
    overlay: @Composable BoxScope.() -> Unit,
) {
    Column(
        modifier
            .pressScale(interaction)
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(interaction, ripple(), role = Role.Button, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, hapticFeedbackEnabled = false, onClick = onClick)
                } else {
                    Modifier.clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
                },
            )
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(title, subtitle, badge).joinToString(", ") },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(aspectRatio).background(MaterialTheme.colorScheme.surfaceContainer)) {
            if (image != null) {
                AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (badge != null) {
                Text(
                    badge.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(Spacing.s)
                        .background(Color.Black.copy(alpha = DOT_PILL_ALPHA), GalleryShape.full)
                        .padding(horizontal = Spacing.s, vertical = HeaderSizes.coverLabelPadVertical),
                )
            }
            overlay()
        }
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Spacing.s),
        )
        if (subtitle != null) {
            Text(subtitle.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The black of Dot pills over photos (badges, chips: DESIGN-DOT 5). */
internal const val DOT_PILL_ALPHA = 0.7f
