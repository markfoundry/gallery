package com.markfoundry.gallery.ui.albums

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.AlbumSort
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.domain.CollectionSummary
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.launch

private val CardShape = RoundedCornerShape(20.dp)

/** Collections (favorites, videos, ...) as a row of rich cards, then every device folder as a grid. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsTab(
    vm: LibraryViewModel,
    settings: AppSettings,
    onOpenAlbum: (key: String) -> Unit,
    onOpenCollection: (CollectionKind) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { OrganizeStores.albumPrefs(context) }
    val prefs by store.flow.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val all by vm.items.collectAsStateWithLifecycle()
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val summaries = remember(all, trashed) { Albums.summaries(all.orEmpty(), trashed) }
    val arranged = remember(albums, prefs) { Albums.arrange(albums, prefs) }
    var sheetKey by remember { mutableStateOf<String?>(null) }
    var showHidden by remember { mutableStateOf(false) }
    val longPress = rememberLongPressHaptic(settings)
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { LargeTopAppBar(title = { Text("Albums") }, scrollBehavior = scroll) },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            fullSpan("collections-title") { SectionTitle("Collections") }
            fullSpan("collections") { CollectionsRow(summaries, bleed = 16.dp, onOpen = onOpenCollection) }
            fullSpan("folders-title") {
                SectionTitle("Folders", Modifier.padding(top = 8.dp)) {
                    if (albums.isNotEmpty()) {
                        Text(
                            "${arranged.visible.size}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SortButton(prefs.sort) { sort -> store.update { it.copy(sort = sort) } }
                    }
                }
            }
            if (arranged.visible.isEmpty()) {
                fullSpan("folders-empty") {
                    if (albums.isEmpty()) {
                        EmptyState(
                            Icons.Outlined.FolderOpen,
                            "No folders yet",
                            "Folders appear here when you take, download or save photos and videos.",
                        )
                    } else {
                        EmptyState(
                            Icons.Outlined.VisibilityOff,
                            "All folders are hidden",
                            "They are still on your phone and in search.",
                            actionLabel = "Show hidden folders",
                            onAction = { showHidden = true },
                        )
                    }
                }
            }
            items(arranged.visible, key = { it.key }, contentType = { "album" }) { album ->
                AlbumCard(
                    album = album,
                    pinned = prefs.isPinned(album.key),
                    showSize = prefs.sort == AlbumSort.SIZE,
                    onClick = { onOpenAlbum(album.key) },
                    onLongClick = {
                        longPress()
                        sheetKey = album.key
                    },
                    modifier = Modifier.animateItem(),
                )
            }
            if (arranged.hidden.isNotEmpty() && arranged.visible.isNotEmpty()) {
                fullSpan("hidden-entry") { HiddenEntry(arranged.hidden.size) { showHidden = true } }
            }
        }
    }

    val sheetAlbum = sheetKey?.let { key -> albums.firstOrNull { it.key == key } }
    if (sheetAlbum != null) {
        AlbumActionsSheet(
            album = sheetAlbum,
            prefs = prefs,
            onDismiss = { sheetKey = null },
            onOpen = { onOpenAlbum(sheetAlbum.key) },
            onChange = { change -> store.update(change) },
        )
    }
    if (showHidden) {
        HiddenFoldersSheet(
            hidden = arranged.hidden,
            onDismiss = { showHidden = false },
            onOpen = onOpenAlbum,
            onChange = { change -> store.update(change) },
        )
    }
}

private fun LazyGridScope.fullSpan(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

fun CollectionKind.icon(): ImageVector = when (this) {
    CollectionKind.FAVORITES -> Icons.Filled.Favorite
    CollectionKind.VIDEOS -> Icons.Outlined.Videocam
    CollectionKind.SCREENSHOTS -> Icons.Outlined.Screenshot
    CollectionKind.RECENT -> Icons.Outlined.Schedule
    CollectionKind.TRASH -> Icons.Outlined.Delete
}

/** A horizontal row that reaches the screen edges although the grid around it is padded by [bleed]. */
@Composable
private fun CollectionsRow(summaries: List<CollectionSummary>, bleed: Dp, onOpen: (CollectionKind) -> Unit) {
    LazyRow(
        modifier = Modifier.layout { measurable, constraints ->
            val extra = bleed.roundToPx() * 2
            val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + extra, maxWidth = constraints.maxWidth + extra))
            layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
        },
        contentPadding = PaddingValues(horizontal = bleed),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(summaries, key = { it.kind.name }) { CollectionCard(it, onClick = { onOpen(it.kind) }) }
    }
}

@Composable
private fun CollectionCard(summary: CollectionSummary, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val scale = rememberPressScale(source)
    val cover = summary.cover
    val countText = if (summary.count == 0) "Empty" else SizeFormat.items(summary.count)
    Box(
        Modifier
            .width(140.dp)
            .aspectRatio(0.8f)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CardShape)
            .graphicsLayer { clip = true; shape = CardShape }
            .clickable(interactionSource = source, indication = ripple(), onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "${summary.kind.title}, $countText" },
    ) {
        if (cover != null) {
            AsyncImage(
                model = MediaThumb(cover.uri, 420),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.72f)),
                ),
            )
        }
        val onPhoto = cover != null
        Box(
            Modifier
                .padding(12.dp)
                .size(36.dp)
                .background(
                    if (onPhoto) Color.Black.copy(alpha = 0.35f) else MaterialTheme.colorScheme.primaryContainer,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                summary.kind.icon(),
                contentDescription = null,
                tint = if (onPhoto) Color.White else MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Text(
                summary.kind.title,
                style = MaterialTheme.typography.titleSmall,
                color = if (onPhoto) Color.White else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                countText,
                style = MaterialTheme.typography.labelMedium,
                color = if (onPhoto) Color.White.copy(alpha = 0.82f) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumCard(
    album: Album,
    pinned: Boolean,
    showSize: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = remember { MutableInteractionSource() }
    val scale = rememberPressScale(source)
    val subtitle = if (showSize) "${SizeFormat.items(album.count)} · ${SizeFormat.bytes(album.totalBytes)}" else SizeFormat.items(album.count)
    Column(
        modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .graphicsLayer { clip = true; shape = CardShape }
            .combinedClickable(
                interactionSource = source,
                indication = ripple(),
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = "Folder options",
            )
            .semantics(mergeDescendants = true) {
                contentDescription = buildString {
                    append(album.name).append(", ").append(subtitle)
                    if (pinned) append(", pinned")
                }
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            CoverImage(album.cover, 512, CardShape, Modifier.fillMaxSize())
            if (pinned) {
                Icon(
                    Icons.Filled.PushPin,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(28.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                        .padding(6.dp),
                )
            }
        }
        Text(
            album.name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun SortButton(sort: AlbumSort, onSort: (AlbumSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = "Sort folders by ${sort.label}" },
        ) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(sort.label)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(16.dp)) {
            for (option in AlbumSort.entries) {
                DropdownMenuItem(
                    text = { Text(option.menuLabel()) },
                    onClick = {
                        onSort(option)
                        open = false
                    },
                    leadingIcon = {
                        if (option == sort) Icon(Icons.Filled.Check, contentDescription = "Selected") else Spacer(Modifier.size(24.dp))
                    },
                )
            }
        }
    }
}

private fun AlbumSort.menuLabel() = when (this) {
    AlbumSort.RECENT -> "Most recent photo"
    AlbumSort.NAME -> "Name"
    AlbumSort.SIZE -> "Size on phone"
}

@Composable
private fun HiddenEntry(count: Int, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CardShape, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.VisibilityOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text("Hidden folders", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (count == 1) "1 folder" else "$count folders",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumActionsSheet(
    album: Album,
    prefs: AlbumPrefs,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onChange: ((AlbumPrefs) -> AlbumPrefs) -> Unit,
) {
    val state = rememberFullSheetState()
    val scope = rememberCoroutineScope()
    fun close(then: () -> Unit) {
        then()
        scope.launch { state.hide() }.invokeOnCompletion { onDismiss() }
    }
    val pinned = prefs.isPinned(album.key)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverImage(album.cover, 256, RoundedCornerShape(16.dp), Modifier.size(64.dp))
            Column(Modifier.padding(start = 16.dp)) {
                Text(album.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${SizeFormat.items(album.count)} · ${SizeFormat.bytes(album.totalBytes)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(album.path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp, horizontal = 24.dp))
        SheetAction(Icons.Outlined.PhotoLibrary, "Open") {
            onDismiss()
            onOpen()
        }
        SheetAction(
            if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
            if (pinned) "Unpin" else "Pin to top",
            if (pinned) null else "Keep it first in the list",
        ) { close { onChange { if (pinned) it.unpin(album.key) else it.pin(album.key) } } }
        SheetAction(Icons.Outlined.VisibilityOff, "Hide from Albums", "It stays on your phone and in search") {
            close { onChange { it.hide(album.key) } }
        }
        Spacer(Modifier.size(16.dp))
    }
}

@Composable
private fun SheetAction(icon: ImageVector, label: String, supporting: String? = null, onClick: () -> Unit) {
    SheetRow(label, onClick, supporting = supporting, leading = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HiddenFoldersSheet(
    hidden: List<Album>,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
    onChange: ((AlbumPrefs) -> AlbumPrefs) -> Unit,
) {
    val state = rememberFullSheetState()
    val scope = rememberCoroutineScope()
    // The list empties as folders are shown again: close with it.
    LaunchedEffect(hidden.isEmpty()) { if (hidden.isEmpty()) onDismiss() }
    if (hidden.isEmpty()) return
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Hidden folders", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Not listed in Albums. Their photos stay on your phone, in Photos and in search.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (hidden.size > 1) {
                TextButton(onClick = { onChange { p -> hidden.fold(p) { acc, a -> acc.unhide(a.key) } } }) { Text("Show all") }
            }
        }
        LazyColumn(Modifier.padding(top = 8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(hidden, key = { it.key }) { album ->
                SheetRow(
                    headline = album.name,
                    supporting = SizeFormat.items(album.count),
                    modifier = Modifier.animateItem(),
                    onClick = {
                        scope.launch { state.hide() }.invokeOnCompletion {
                            onDismiss()
                            onOpen(album.key)
                        }
                    },
                    leading = { CoverImage(album.cover, 192, RoundedCornerShape(12.dp), Modifier.size(48.dp)) },
                    trailing = {
                        TextButton(onClick = { onChange { it.unhide(album.key) } }) {
                            Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Show")
                        }
                    },
                )
            }
        }
    }
}
