package com.markfoundry.gallery.ui.privacy

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.thumbs.MediaThumb

/**
 * A viewer page that is still covered (`ViewerVeil`, "Blur also in the viewer until tapped"): the blurred tile of the
 * photo or video fills the page and a tap shows it. Nothing of the real file is loaded or played until then.
 * [picture] draws the blurred tile; the library's own by default (a drive's files draw theirs).
 */
@Composable
fun BlurredViewerPage(
    item: MediaItem,
    onReveal: () -> Unit,
    modifier: Modifier = Modifier,
    picture: @Composable (Modifier) -> Unit = { m ->
        AsyncImage(model = MediaThumb.of(item, VEIL_PX), contentDescription = null, contentScale = ContentScale.Fit, modifier = m)
    },
) {
    val kind = if (item.isVideo) "video" else "photo"
    val none = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxSize()
            .clickable(interactionSource = none, indication = null, onClickLabel = "Show $kind", role = Role.Button, onClick = onReveal)
            .semantics(mergeDescendants = true) {
                contentDescription = "Blurred $kind"
                role = Role.Button
                onClick(label = "Show $kind") { onReveal(); true }
            },
    ) {
        picture(Modifier.fillMaxSize())
        // White over a photo, on a dark pill: the same as the badges on a tile.
        Row(
            Modifier
                .align(Alignment.Center)
                .widthIn(max = PILL_MAX)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = PILL_ALPHA))
                .padding(horizontal = Spacing.m, vertical = Spacing.s)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.VisibilityOff, contentDescription = null, tint = Color.White)
            Text(dotCase("Blurred. Tap to show"), style = MaterialTheme.typography.labelLarge.monoIfDot(), color = Color.White)
        }
    }
}

/** Only the key of the blurred tile depends on it; the fetcher makes the small picture whatever the size. */
const val VEIL_PX = 256
private const val PILL_ALPHA = 0.6f
private val PILL_MAX = Spacing.xxl * 6
