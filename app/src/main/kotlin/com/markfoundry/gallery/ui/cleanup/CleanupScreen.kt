package com.markfoundry.gallery.ui.cleanup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.CleanupEngine
import com.markfoundry.gallery.data.CleanupReport
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.ScanPhase
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.ui.thumbs.MediaThumb

private enum class Category(val title: String) {
    DUPLICATES("Duplicates"), SIMILAR("Similar shots"), SCREENSHOTS("Screenshots"), LARGE("Large files"), BLURRY("Blurry"),
}

/**
 * Cleanup (5.34 to 5.36), plain lists for now; the designed overview and review screens follow the foundation.
 *
 * Entry point: `CleanupScreen(vm, actions, onBack)`.
 * - [vm]: the shared library; the analysis runs on its items (hidden folders left out) in a
 *   process-wide [CleanupEngine], so leaving and reopening the screen keeps the result.
 * - [actions]: removal only ever goes through [MediaActions.trash] (restorable from Trash).
 * - [onBack]: leave the screen. Opening it deletes and selects nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanupScreen(vm: LibraryViewModel, actions: MediaActions, onBack: () -> Unit) {
    val context = LocalContext.current
    val engine = remember { CleanupEngine.get(context) }
    val state by engine.state.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<Category?>(null) }
    LaunchedEffect(items) { items?.let { engine.start(it) } }
    BackHandler { if (open != null) open = null else onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(open?.title ?: "Cleanup") },
                navigationIcon = {
                    IconButton(onClick = { if (open != null) open = null else onBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val report = state.report
            val progress = state.progress
            when {
                state.error != null && report == null -> Message("Could not finish checking", "Try again") { items?.let { engine.start(it, force = true) } }
                report == null -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("Checking your library", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.size(12.dp))
                    if (progress != null && progress.total > 0) {
                        LinearProgressIndicator(progress = { progress.done.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
                        Text(
                            "${if (progress.phase == ScanPhase.EXACT) "Exact copies" else "Similar and blurry"}: ${progress.done} of ${progress.total}",
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                open == null -> Overview(report, running = state.running, onOpen = { open = it })
                else -> Detail(open!!, report, actions)
            }
        }
    }
}

@Composable
private fun Overview(report: CleanupReport, running: Boolean, onOpen: (Category) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("You could free up to", style = MaterialTheme.typography.bodySmall)
                    Text(MediaFormat.fileSize(report.upToBytes), style = MaterialTheme.typography.displaySmall)
                    Text(
                        "Nothing is removed until you review it. Removed items stay in Trash for 30 days.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
        val rows = listOf(
            Category.DUPLICATES to (report.duplicates.sumOf { it.items.size } to report.duplicates.sumOf { it.reclaimBytes }),
            Category.SIMILAR to (report.similar.size to report.similar.sumOf { it.reclaimBytes }),
            Category.SCREENSHOTS to (report.screenshots.size to report.screenshots.sumOf { it.sizeBytes }),
            Category.LARGE to (report.large.size to report.large.sumOf { it.sizeBytes }),
            Category.BLURRY to (report.blurry.size to report.blurry.sumOf { it.item.sizeBytes }),
        )
        items(rows, key = { it.first.name }) { (cat, numbers) ->
            val (count, bytes) = numbers
            val empty = count == 0
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(enabled = !empty) { onOpen(cat) }.padding(vertical = 12.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(cat.title, style = MaterialTheme.typography.titleMedium, color = if (empty) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                    Text(
                        if (empty) "Nothing found" else "${countLabel(cat, count)}, ${MediaFormat.fileSize(bytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!empty) Icon(Icons.Rounded.ChevronRight, contentDescription = null)
            }
        }
    }
}

private fun countLabel(cat: Category, n: Int): String = when (cat) {
    Category.SIMILAR -> if (n == 1) "1 set" else "$n sets"
    else -> if (n == 1) "1 item" else "%,d items".format(n)
}

@Composable
private fun Detail(cat: Category, report: CleanupReport, actions: MediaActions) {
    when (cat) {
        Category.DUPLICATES -> SetList(
            sets = report.duplicates.map { it.keeper to it.items },
            pill = "Keep",
            allLabel = { n, bytes -> "Keep best, trash the rest ($n, ${MediaFormat.fileSize(bytes)})" },
            onTrash = actions::trash,
        )
        Category.SIMILAR -> SetList(
            sets = report.similar.map { it.best to it.items },
            pill = "Best",
            allLabel = null,
            onTrash = actions::trash,
        )
        Category.SCREENSHOTS -> ItemList(report.screenshots, note = null, onTrash = { actions.trash(listOf(it)) })
        Category.LARGE -> ItemList(report.large, note = null, onTrash = { actions.trash(listOf(it)) })
        Category.BLURRY -> ItemList(report.blurry.map { it.item }, note = "Blur is estimated. Check before removing.", onTrash = { actions.trash(listOf(it)) })
    }
}

/** Sets with their suggested keeper first. Removing keeps the keeper: a whole set can never go at once. */
@Composable
private fun SetList(
    sets: List<Pair<MediaItem, List<MediaItem>>>,
    pill: String,
    allLabel: ((Int, Long) -> String)?,
    onTrash: (List<MediaItem>) -> Unit,
) {
    if (sets.isEmpty()) {
        Message("All reviewed", null, null)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (allLabel != null) {
            item {
                val rest = sets.flatMap { (keep, all) -> all.filter { it.id != keep.id } }
                FilledTonalButton(onClick = { onTrash(rest) }, modifier = Modifier.fillMaxWidth()) {
                    Text(allLabel(rest.size, rest.sumOf { it.sizeBytes }))
                }
            }
        }
        itemsIndexed(sets, key = { _, s -> s.first.id }) { i, (keep, all) ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Set ${i + 1} of ${sets.size}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    Text("${all.size} copies, ${MediaFormat.fileSize(all.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.bodySmall)
                }
                LazyRow(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf(keep) + all.filter { it.id != keep.id }, key = { it.id }) { item ->
                        Column(Modifier.size(width = 132.dp, height = 180.dp)) {
                            Box {
                                Thumb(item, Modifier.size(132.dp))
                                if (item.id == keep.id) {
                                    Text(
                                        pill,
                                        Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(50))
                                            .background(MaterialTheme.colorScheme.tertiaryContainer).padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                            }
                            Text(Albums.keyOf(item).trimEnd('/').substringAfterLast('/'), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(MediaFormat.resolution(item.width, item.height) ?: MediaFormat.fileSize(item.sizeBytes), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                FilledTonalButton(onClick = { onTrash(all.filter { it.id != keep.id }) }) { Text("Keep best, trash the rest") }
            }
        }
    }
}

@Composable
private fun ItemList(items: List<MediaItem>, note: String?, onTrash: (MediaItem) -> Unit) {
    if (items.isEmpty()) {
        Message("Nothing here", null, null)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (note != null) item { Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(items, key = { it.id }) { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumb(item, Modifier.size(72.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(MediaFormat.fileSize(item.sizeBytes), MediaFormat.resolution(item.width, item.height)).joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { onTrash(item) }) { Icon(Icons.Rounded.DeleteOutline, contentDescription = "Move ${item.name} to Trash") }
            }
        }
    }
}

@Composable
private fun Thumb(item: MediaItem, modifier: Modifier) {
    AsyncImage(
        model = MediaThumb(item.uri, 256),
        contentDescription = item.name,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(12.dp)),
    )
}

@Composable
private fun Message(title: String, action: String?, onAction: (() -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (action != null && onAction != null) FilledTonalButton(onClick = onAction, modifier = Modifier.padding(top = 16.dp)) { Text(action) }
    }
}
