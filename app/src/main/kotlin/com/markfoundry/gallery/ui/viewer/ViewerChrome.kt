package com.markfoundry.gallery.ui.viewer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.settings.ViewerBackground
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged

/** Colours for the viewer: white on black over photos, or the theme's surface colours. */
internal data class ViewerColors(val background: Color, val content: Color, val scrim: Color, val lightIcons: Boolean)

@Composable
internal fun viewerColors(background: ViewerBackground): ViewerColors {
    val cs = MaterialTheme.colorScheme
    return when (background) {
        ViewerBackground.BLACK -> ViewerColors(Color.Black, Color.White, Color.Black, lightIcons = true)
        ViewerBackground.THEME -> ViewerColors(cs.surface, cs.onSurface, cs.surface, lightIcons = cs.surface.luminance() < 0.5f)
    }
}

/** A soft fade behind the bars so white text stays readable over bright photos. */
internal fun Modifier.scrim(colors: ViewerColors, top: Boolean): Modifier {
    val strong = colors.scrim.copy(alpha = 0.55f)
    val clear = colors.scrim.copy(alpha = 0f)
    return background(Brush.verticalGradient(if (top) listOf(strong, clear) else listOf(clear, strong)))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ViewerTopBar(
    title: String,
    subtitle: String,
    colors: ViewerColors,
    isImage: Boolean,
    onBack: () -> Unit,
    onInfo: () -> Unit,
    onShare: () -> Unit,
    onOpenWith: () -> Unit,
    onSetAs: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        modifier = Modifier.scrim(colors, top = true),
        // Not the live insets: the bar must not jump while the system bars hide with it.
        windowInsets = WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        title = {
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.content.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        },
        actions = {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More options") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(16.dp)) {
                MenuRow("Info", Icons.Outlined.Info) { menu = false; onInfo() }
                MenuRow("Share", Icons.Outlined.Share) { menu = false; onShare() }
                MenuRow("Open with", Icons.AutoMirrored.Outlined.OpenInNew) { menu = false; onOpenWith() }
                if (isImage) MenuRow("Set as wallpaper", Icons.Outlined.Wallpaper) { menu = false; onSetAs() }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            titleContentColor = colors.content,
            navigationIconContentColor = colors.content,
            actionIconContentColor = colors.content,
        ),
    )
}

@Composable
private fun MenuRow(text: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, contentDescription = null) }, onClick = onClick)
}

@Composable
internal fun ViewerActionBar(
    colors: ViewerColors,
    favorite: Boolean,
    onShare: () -> Unit,
    onFavorite: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        ActionButton("Share", colors.content, onShare) { Icon(Icons.Outlined.Share, null, tint = colors.content) }
        ActionButton(if (favorite) "Favorited" else "Favorite", colors.content, onFavorite) { Heart(favorite, colors.content) }
        ActionButton("Edit", colors.content, onEdit) { Icon(Icons.Outlined.Edit, null, tint = colors.content) }
        ActionButton("Info", colors.content, onInfo) { Icon(Icons.Outlined.Info, null, tint = colors.content) }
        ActionButton("Delete", colors.content, onDelete) { Icon(Icons.Outlined.Delete, null, tint = colors.content) }
    }
}

/** The heart pops when it changes (not on first show). */
@Composable
private fun Heart(favorite: Boolean, tint: Color) {
    val scale = remember { Animatable(1f) }
    var seen by remember { mutableStateOf(favorite) }
    LaunchedEffect(favorite) {
        if (seen == favorite) return@LaunchedEffect
        seen = favorite
        scale.snapTo(if (favorite) 0.6f else 0.85f)
        scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessMediumLow))
    }
    AnimatedContent(
        targetState = favorite,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
        label = "heart",
        modifier = Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        },
    ) { fav ->
        Icon(if (fav) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, contentDescription = null, tint = tint)
    }
}

@Composable
private fun ActionButton(label: String, content: Color, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .sizeIn(minWidth = 64.dp, minHeight = 56.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        icon()
        Text(label, style = MaterialTheme.typography.labelSmall, color = content, maxLines = 1)
    }
}

/** Bottom bar for an item in the trash: when it goes, and the two things you can do about it. */
@Composable
internal fun TrashBar(expiresSec: Long, colors: ViewerColors, onRestore: () -> Unit, onDeleteForever: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            MediaFormat.deletesIn(expiresSec, System.currentTimeMillis()),
            style = MaterialTheme.typography.labelLarge,
            color = colors.content.copy(alpha = 0.85f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(onClick = onRestore) {
                Icon(Icons.Outlined.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Restore")
            }
            Button(
                onClick = onDeleteForever,
                colors = ButtonDefaults.buttonColors(containerColor = cs.errorContainer, contentColor = cs.onErrorContainer),
            ) {
                Icon(Icons.Outlined.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Delete forever")
            }
        }
    }
}

/**
 * Thumbnails of the neighbours. Follows the pager; dragging it scrubs through the photos, tapping jumps.
 */
@Composable
internal fun Filmstrip(
    items: List<MediaItem>,
    current: Int,
    colors: ViewerColors,
    onSelect: (Int) -> Unit,
) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = current.coerceAtLeast(0))
    val dragged by state.interactionSource.collectIsDraggedAsState()
    var scrubbing by remember { mutableStateOf(false) }
    val select by rememberUpdatedState(onSelect)
    val currentIndex by rememberUpdatedState(current)
    val density = LocalDensity.current

    val currentId = items.getOrNull(current)?.id
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // The shown thumbnail is the wide one: centre that width.
        val side = (maxWidth - ITEM_H) / 2
        // The user moves the strip: the photo in the middle becomes the shown one.
        LaunchedEffect(dragged) { if (dragged) scrubbing = true }
        LaunchedEffect(state) {
            snapshotFlow { state.isScrollInProgress }.collect { if (!it && !dragged) scrubbing = false }
        }
        LaunchedEffect(state, scrubbing) {
            if (!scrubbing) return@LaunchedEffect
            snapshotFlow {
                val info = state.layoutInfo
                val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2
                info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - mid) }?.index
            }.distinctUntilChanged().collect { i -> if (i != null && i != currentIndex) select(i) }
        }
        // The pager moved, or the list changed around the same index (delete, undo): bring the current one to the middle.
        LaunchedEffect(currentId, current, scrubbing) {
            if (!scrubbing && current >= 0) state.animateScrollToItem(current)
        }
        LazyRow(
            state = state,
            flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
            contentPadding = PaddingValues(horizontal = side),
            horizontalArrangement = Arrangement.spacedBy(GAP),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(ITEM_H + 8.dp),
        ) {
            itemsIndexed(items, key = { _, it -> it.id }) { i, item ->
                val selected = i == current
                val w by animateDpAsState(if (selected) ITEM_H else ITEM_W, tween(180), label = "strip")
                AsyncImage(
                    model = MediaThumb(item.uri, with(density) { ITEM_H.roundToPx() }),
                    contentDescription = if (selected) "${item.name}, shown" else item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(w, ITEM_H)
                        .clip(RoundedCornerShape(8.dp))
                        .then(if (selected) Modifier.border(2.dp, colors.content, RoundedCornerShape(8.dp)) else Modifier)
                        .clickable(role = Role.Button) { select(i) },
                )
            }
        }
    }
}

private val ITEM_W = 36.dp
private val ITEM_H = 52.dp
private val GAP = 3.dp
