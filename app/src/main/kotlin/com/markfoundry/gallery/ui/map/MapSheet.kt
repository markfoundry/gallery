package com.markfoundry.gallery.ui.map

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.MapSizes
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.thumbs.MediaThumb

/** What the cluster sheet says about a dot: how many photos, where (rounded to a tenth of a degree), and when. */
internal data class ClusterInfo(val count: Int, val place: String, val dates: String?)

/**
 * The sheet a tap on a dot opens: "128 photos", where and when, a strip of the newest ones (a tap opens the photo),
 * and "Open all 128". [items] is null while the photos are being looked up (the strip shows empty tiles). "Zoom in"
 * pulls a big cluster apart on the map; it is not offered once the map cannot zoom further. The sheet is the app's
 * `ModalBottomSheet` (its Dot form under Dot), so back, a drag down and a tap outside close it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClusterSheet(
    info: ClusterInfo,
    items: List<MediaItem>?,
    canZoomIn: Boolean,
    onOpenAll: () -> Unit,
    onOpenItem: (Int) -> Unit,
    onZoomIn: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.m).padding(bottom = Spacing.l)) {
            DotHeading(MapText.photos(info.count), style = MaterialTheme.typography.titleLarge)
            Text(
                listOfNotNull(info.place, info.dates).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall.monoIfDot(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Spacing.xs),
            )
            ThumbStrip(items, info.count, onOpenItem, Modifier.padding(top = Spacing.m))
            Row(Modifier.fillMaxWidth().padding(top = Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Button(onClick = onOpenAll, modifier = Modifier.weight(1f)) {
                    Text(dotCase(if (info.count == 1) "Open photo" else "Open all ${com.markfoundry.gallery.domain.SizeFormat.count(info.count)}"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (canZoomIn && info.count > 1) {
                    OutlinedButton(onClick = onZoomIn) { Text(dotCase("Zoom in")) }
                }
            }
        }
    }
}

/** The newest photos of the cluster, a strip of squares: a tap opens that photo in the viewer. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThumbStrip(items: List<MediaItem>?, total: Int, onOpen: (Int) -> Unit, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { MapSizes.sheetThumbPx.roundToPx() }
    val shape = photoShape(GalleryShape.m)
    val shown = items?.take(MAX_THUMBS)
    LazyRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        if (shown == null) {
            // Looking the photos up: as many empty tiles as there will be (at most a screenful).
            items(minOf(total, PLACEHOLDERS)) {
                Box(Modifier.size(MapSizes.sheetThumb).clip(shape).background(MaterialTheme.colorScheme.surfaceContainer))
            }
        } else {
            itemsIndexed(shown, key = { _, item -> item.id }) { index, item ->
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .size(MapSizes.sheetThumb)
                        .pressScale(interaction)
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable(interaction, androidx.compose.material3.ripple(), onClickLabel = "Open", role = Role.Button) { onOpen(index) }
                        .semantics { contentDescription = if (item.isVideo) "Video ${index + 1} of $total" else "Photo ${index + 1} of $total" },
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(model = MediaThumb(item.uri, px), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                }
            }
        }
    }
}

/** The strip stops here; "Open all" is for the rest. */
internal const val MAX_THUMBS = 30
private const val PLACEHOLDERS = 6
