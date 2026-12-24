package com.markfoundry.gallery.ui.albums

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Trash
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.TileShape
import com.markfoundry.gallery.ui.components.SelectionState
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.thumbs.MediaThumb

/** Days an item stays in the trash when the screen shows "x days" in red. */
private const val URGENT_DAYS = 3

/**
 * The trash: every item shows how long until the system deletes it. Restore or delete forever a selection,
 * or empty everything (always confirmed).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashScreen(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
) {
    val trashed by vm.trashed.collectAsStateWithLifecycle()
    val shown = remember(trashed) { Trash.order(trashed) }
    val now = remember(trashed) { System.currentTimeMillis() }
    val selection = rememberSelectionState()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val collapsed by remember { derivedStateOf { scroll.state.collapsedFraction > 0.6f } }
    var confirmDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val longPress = rememberLongPressHaptic(settings)
    BackHandler(enabled = selection.active) { selection.clear() }

    fun deleteForever(items: List<MediaItem>) {
        if (settings.confirmPermanentDelete) confirmDelete = items else actions.deletePermanently(items)
        selection.clear()
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            when {
                selection.active -> TrashSelectionBar(
                    selection = selection,
                    items = shown,
                    onRestore = {
                        actions.restore(it)
                        selection.clear()
                    },
                    onDelete = ::deleteForever,
                )
                shown.isEmpty() -> TopAppBar(
                    title = { Text("Trash") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                )
                else -> CollapsingHeader(
                    title = "Trash",
                    state = scroll.state,
                    onBack = onBack,
                    actions = {
                        AnimatedVisibility(collapsed, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                            IconButton(onClick = { confirmEmpty = true }) { Icon(Icons.Outlined.DeleteSweep, contentDescription = "Empty trash") }
                        }
                    },
                ) {
                    TrashHero(count = shown.size, bytes = shown.sumOf { it.sizeBytes }, onEmpty = { confirmEmpty = true })
                }
            }
        },
    ) { padding ->
        if (shown.isEmpty()) {
            EmptyState(
                Icons.Outlined.Delete,
                "Trash is empty",
                "Photos and videos you delete wait here for about 30 days, so you can bring them back.",
                modifier = Modifier.padding(top = padding.calculateTopPadding()),
            )
        } else {
            TrashGrid(
                items = shown,
                settings = settings,
                selection = selection,
                nowMs = now,
                onOpen = { onOpen(shown, it) },
                onLongPress = longPress,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 8.dp),
            )
        }
    }

    confirmDelete?.let { items ->
        ConfirmDialog(
            title = if (items.size == 1) "Delete forever?" else "Delete ${items.size} items forever?",
            body = "They will be removed from this phone. This can't be undone.",
            confirm = "Delete forever",
            onConfirm = { actions.deletePermanently(items) },
            onDismiss = { confirmDelete = null },
        )
    }
    if (confirmEmpty) {
        ConfirmDialog(
            title = "Empty trash?",
            body = "All ${SizeFormat.items(shown.size)} (${SizeFormat.bytes(shown.sumOf { it.sizeBytes })}) will be removed from this phone for good. This can't be undone.",
            confirm = "Empty trash",
            onConfirm = { actions.deletePermanently(shown) },
            onDismiss = { confirmEmpty = false },
        )
    }
}

@Composable
private fun TrashHero(count: Int, bytes: Long, onEmpty: () -> Unit) {
    Column(
        Modifier
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp).background(MaterialTheme.colorScheme.errorContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(28.dp))
            }
            Column(Modifier.padding(start = 16.dp)) {
                Text("Trash", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${SizeFormat.items(count)} · ${SizeFormat.bytes(bytes)}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Text(
                "Android deletes items for good about 30 days after they were moved here. Each photo shows the days it has left.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        OutlinedButton(
            onClick = onEmpty,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.padding(top = 12.dp).align(Alignment.End),
        ) {
            Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Empty trash")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrashSelectionBar(
    selection: SelectionState,
    items: List<MediaItem>,
    onRestore: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
) {
    TopAppBar(
        title = { Text("${selection.count} selected") },
        navigationIcon = {
            IconButton(onClick = { selection.clear() }) { Icon(Icons.Filled.Close, contentDescription = "Clear selection") }
        },
        actions = {
            IconButton(onClick = { selection.selectAll(items) }) { Icon(Icons.Outlined.SelectAll, contentDescription = "Select all") }
            IconButton(onClick = { onRestore(selection.selected(items)) }) {
                Icon(Icons.Outlined.RestoreFromTrash, contentDescription = "Restore")
            }
            IconButton(onClick = { onDelete(selection.selected(items)) }) {
                Icon(Icons.Outlined.DeleteForever, contentDescription = "Delete forever", tint = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
private fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Like the shared grid, plus a days-left label on every tile. Follows the grid settings. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashGrid(
    items: List<MediaItem>,
    settings: AppSettings,
    selection: SelectionState,
    nowMs: Long,
    onOpen: (Int) -> Unit,
    onLongPress: () -> Unit,
    contentPadding: PaddingValues,
) {
    val configuration = LocalConfiguration.current
    val columns = if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) settings.columnsLandscape else settings.columnsPortrait
    val gap = settings.spacingDp.dp
    val tilePx = with(LocalDensity.current) { (configuration.screenWidthDp.dp / columns).roundToPx() }.coerceAtLeast(96)
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(gap),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        itemsIndexed(items, key = { _, it -> it.id }) { index, item ->
            TrashTile(
                item = item,
                settings = settings,
                sizePx = tilePx,
                daysLeft = Trash.daysLeft(item.expiresSec, nowMs),
                selected = selection.contains(item.id),
                selecting = selection.active,
                onClick = { if (selection.active) selection.toggle(item.id) else onOpen(index) },
                onLongClick = {
                    onLongPress()
                    selection.toggle(item.id)
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashTile(
    item: MediaItem,
    settings: AppSettings,
    sizePx: Int,
    daysLeft: Int?,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(settings.tileCornerDp.dp)
    val inset by animateDpAsState(if (selected) 10.dp else 0.dp, label = "inset")
    val label = Trash.label(daysLeft)
    val urgent = daysLeft != null && daysLeft <= URGENT_DAYS
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .semantics {
                contentDescription = listOfNotNull(item.name, label?.let { "$it left" }).joinToString(", ")
                if (selecting) this.selected = selected
            },
    ) {
        AsyncImage(
            model = MediaThumb(item.uri, sizePx),
            contentDescription = null,
            contentScale = if (settings.tileShape == TileShape.ORIGINAL) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier.fillMaxSize().padding(inset).clip(shape),
        )
        if (label != null) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = if (urgent) MaterialTheme.colorScheme.onError else Color.White,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .background(if (urgent) MaterialTheme.colorScheme.error else Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (item.isVideo && settings.showVideoBadge) {
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                Text(duration(item.durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (selecting) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.7f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .background(if (selected) Color.White else Color.Black.copy(alpha = 0.2f), CircleShape),
            )
        }
    }
}

private fun duration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    return if (h > 0) "%d:%02d:%02d".format(h, total % 3600 / 60, total % 60) else "%d:%02d".format(total / 60, total % 60)
}
