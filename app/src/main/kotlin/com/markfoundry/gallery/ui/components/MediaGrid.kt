package com.markfoundry.gallery.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.settings.TileShape
import com.markfoundry.gallery.ui.thumbs.MediaThumb

/**
 * The grid every screen uses (Photos, folders, collections, search results).
 *
 * [items] must be in display order; [onOpen] receives the index into that same list, so the viewer can
 * page through exactly what is on screen. Headers (month/day/year) appear when [grouped] and sorting by date taken.
 * Tapping opens, or toggles when a selection is active; long press starts a selection.
 */
@OptIn(ExperimentalFoundationApi::class)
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
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val columns = if (landscape) settings.columnsLandscape else settings.columnsPortrait
    val headers = grouped && settings.sortKey == SortKey.TAKEN
    val rows = remember(items, settings.grouping, headers) {
        if (headers) Grouping.rows(items, settings.grouping) else items.map { Row.Tile(it) }
    }
    val indexById = remember(items) { items.withIndex().associate { it.value.id to it.index } }
    val gap = settings.spacingDp.dp
    // A thumbnail a little larger than the tile stays sharp after rounding.
    val tilePx = with(LocalDensity.current) { (LocalConfiguration.current.screenWidthDp.dp / columns).roundToPx() }

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier.fillMaxSize(),
        state = state,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(gap),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(
            items = rows,
            key = { it.key },
            span = { if (it is Row.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
            contentType = { if (it is Row.Header) "header" else "tile" },
        ) { row ->
            when (row) {
                is Row.Header -> Text(
                    text = row.label,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                )
                is Row.Tile -> GridTile(
                    item = row.item,
                    settings = settings,
                    sizePx = tilePx,
                    selected = selection.contains(row.item.id),
                    selecting = selection.active,
                    showFavoriteBadge = showFavoriteBadge,
                    onClick = {
                        if (selection.active) selection.toggle(row.item.id) else onOpen(indexById[row.item.id] ?: 0)
                    },
                    onLongClick = { selection.toggle(row.item.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridTile(
    item: MediaItem,
    settings: AppSettings,
    sizePx: Int,
    selected: Boolean,
    selecting: Boolean,
    showFavoriteBadge: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(settings.tileCornerDp.dp)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        AsyncImage(
            model = MediaThumb(item.uri, sizePx.coerceAtLeast(96)),
            contentDescription = item.name,
            contentScale = if (settings.tileShape == TileShape.ORIGINAL) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier.fillMaxSize().padding(if (selected) 10.dp else 0.dp).clip(shape),
        )
        if (item.isVideo && settings.showVideoBadge) {
            Row2(Modifier.align(Alignment.BottomEnd)) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                Text(formatDuration(item.durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (item.favorite && showFavoriteBadge) {
            Icon(
                Icons.Filled.Favorite,
                contentDescription = "Favorite",
                tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).size(14.dp),
            )
        }
        if (selecting) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = if (selected) "Selected" else "Not selected",
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .background(if (selected) Color.White else Color(0x33000000), CircleShape),
            )
        }
    }
}

@Composable
private fun Row2(modifier: Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    androidx.compose.foundation.layout.Row(
        modifier = modifier
            .padding(4.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0x99000000))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
