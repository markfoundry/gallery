package com.markfoundry.gallery.ui.people

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FaceRetouchingOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ml.BannerAction
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.ml.ScanBannerModel
import java.text.NumberFormat

/** DESIGN 5.24, plain: banner, 3-column grid, select to merge or hide. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PeopleGridScreen(
    controller: PeopleController,
    state: PeopleState,
    onBack: () -> Unit,
    onPerson: (id: Long, focusName: Boolean) -> Unit,
    onHidden: () -> Unit,
    onSettings: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var menu by remember { mutableStateOf(false) }
    var confirmMerge by remember { mutableStateOf(false) }
    val people = state.people.orEmpty().let { list ->
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) list else list.filter { it.name?.contains(q, ignoreCase = true) == true }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(if (selected.isEmpty()) "People" else "${selected.size} selected") },
            navigationIcon = {
                if (selected.isEmpty()) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
                } else {
                    IconButton(onClick = { selected = emptyList() }) { Icon(Icons.Outlined.Close, contentDescription = "Clear selection") }
                }
            },
            actions = {
                if (selected.isNotEmpty()) {
                    if (selected.size >= 2) TextButton(onClick = { confirmMerge = true }) { Text("Merge") }
                    TextButton(onClick = {
                        selected.forEach { controller.setHidden(it, true) }
                        selected = emptyList()
                    }) { Text("Hide") }
                } else {
                    IconButton(onClick = { query = if (query == null) "" else null }) { Icon(Icons.Outlined.Search, contentDescription = "Search people") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More options") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Select") }, onClick = {
                                menu = false
                                people.firstOrNull()?.let { selected = listOf(it.id) }
                            })
                            DropdownMenuItem(text = { Text("Hidden people") }, onClick = { menu = false; onHidden() })
                            DropdownMenuItem(text = { Text("People settings") }, onClick = { menu = false; onSettings() })
                        }
                    }
                }
            },
        )
        query?.let { q ->
            OutlinedTextField(
                value = q, onValueChange = { query = it }, singleLine = true, label = { Text("Search names") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        state.banner?.let { ScanBanner(it, onScanNow = controller::scanNow, onPause = controller::pause) }
        when {
            state.people == null -> Unit
            people.isEmpty() && state.people.isEmpty() -> if (state.scanComplete && state.banner == null) {
                PeopleEmpty(Icons.Outlined.People, "No people found", "Photos with faces will be grouped here.")
            } else {
                PeopleEmpty(Icons.Outlined.People, "Looking through your photos", "People appear here as they are found. You can keep using the app.")
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(people, key = { it.id }) { p ->
                    PersonCell(
                        controller, p, p.id in selected,
                        onClick = {
                            when {
                                selected.isNotEmpty() -> selected = if (p.id in selected) selected - p.id else selected + p.id
                                else -> onPerson(p.id, p.name == null)
                            }
                        },
                        onLongClick = { selected = if (p.id in selected) selected - p.id else selected + p.id },
                    )
                }
            }
        }
    }

    if (confirmMerge) {
        val chosen = state.people.orEmpty().filter { it.id in selected }
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text("Merge these ${chosen.size} people?") },
            text = { Text("Their photos will be shown together. You can undo this from the person's page.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmMerge = false
                    val target = chosen.firstOrNull { it.name != null } ?: chosen.maxByOrNull { it.photoCount }
                    if (target != null) controller.merge(target.id, chosen.map { it.id } - target.id, target.name)
                    selected = emptyList()
                }) { Text("Merge") }
            },
            dismissButton = { TextButton(onClick = { confirmMerge = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PersonCell(controller: PeopleController, p: PersonSummary, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val count = NumberFormat.getIntegerInstance().format(p.photoCount)
    val label = if (p.name != null) "${p.name}, $count photos" else "Unnamed person, $count photos, add name"
    val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { controller.face(it) } }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics(mergeDescendants = true) { contentDescription = label },
    ) {
        Box {
            FaceCrop(face, 92.dp, CircleShape)
            if (selected) Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd))
        }
        Text(
            p.name ?: "Add name",
            style = MaterialTheme.typography.titleSmall,
            color = if (p.name == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp),
        )
        Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ScanBanner(b: ScanBannerModel, onScanNow: () -> Unit, onPause: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer),
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(b.title, style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(progress = { b.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(b.body, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                when (b.action) {
                    BannerAction.SCAN_NOW -> TextButton(onClick = onScanNow) { Text("Scan now") }
                    BannerAction.PAUSE -> TextButton(onClick = onPause) { Text("Pause") }
                    BannerAction.CANCEL -> TextButton(onClick = onPause) { Text("Cancel") }
                }
            }
        }
    }
}

/** Icon + title + one sentence + optional actions (until the foundation's EmptyState lands). */
@Composable
fun PeopleEmpty(icon: ImageVector, title: String, body: String, actions: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    }
}

/** The models are not in this build (they are not bundled until the owner approves fetching them). Own copy, not in DESIGN. */
@Composable
fun ModelsMissing(onTurnOff: () -> Unit) {
    PeopleEmpty(
        Icons.Outlined.FaceRetouchingOff,
        "Face models are not installed",
        "People needs two model files that are not part of this build yet. Nothing has been scanned.",
    ) { TextButton(onClick = onTurnOff) { Text("Turn off People") } }
}

/** DESIGN 5.24 error state. */
@Composable
fun PeopleNotWorking(onTryAgain: () -> Unit, onTurnOff: () -> Unit) {
    PeopleEmpty(Icons.Outlined.ErrorOutline, "People is not working on this phone", "Face grouping could not start. Nothing was changed.") {
        TextButton(onClick = onTryAgain) { Text("Try again") }
        TextButton(onClick = onTurnOff) { Text("Turn off People") }
    }
}
