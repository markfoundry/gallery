package com.markfoundry.gallery.ui.people

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.PersonDetail
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.rememberSelectionState
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.launch

/** DESIGN 5.25 and the split half of 5.26, plain. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonScreen(
    controller: PeopleController,
    personId: Long,
    focusName: Boolean,
    settings: AppSettings,
    library: List<MediaItem>,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onReview: () -> Unit,
    onBack: () -> Unit,
) {
    val version by controller.version.collectAsState()
    var everLoaded by remember { mutableStateOf(false) }
    val detail by produceState<PersonDetail?>(null, personId, version) { value = controller.person(personId) }
    val loaded = detail
    LaunchedEffect(loaded, version) {
        if (loaded != null) everLoaded = true
        else if (everLoaded && controller.person(personId) == null) {
            controller.notify("No photos left for this person")
            onBack()
        }
    }
    val summary = loaded?.summary
    val photos = remember(loaded, library) {
        val ids = loaded?.photoIds?.toHashSet().orEmpty()
        library.filter { it.id in ids }
    }
    val selection = rememberSelectionState()
    var menu by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(focusName) }
    var coverMode by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var pickFor by remember { mutableStateOf<Pick?>(null) }
    val name = summary?.name
    val title = name ?: "Unnamed person"

    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        TopAppBar(
            title = { Text(if (selection.active) "${selection.count} selected" else "") },
            navigationIcon = {
                if (selection.active) {
                    IconButton(onClick = selection::clear) { Icon(Icons.Outlined.Close, contentDescription = "Clear selection") }
                } else {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
                }
            },
            actions = {
                if (selection.active) {
                    TextButton(onClick = {
                        controller.notThisPerson(personId, selection.ids, name)
                        selection.clear()
                    }) { Text(if (name != null) "Not $name" else "Not this person") }
                    TextButton(onClick = { pickFor = Pick.MOVE }) { Text("Move") }
                } else {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More options") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; editing = true })
                        DropdownMenuItem(text = { Text("Change cover photo") }, onClick = { menu = false; coverMode = true })
                        DropdownMenuItem(text = { Text("Merge with...") }, onClick = { menu = false; pickFor = Pick.MERGE })
                        DropdownMenuItem(text = { Text("Hide person") }, onClick = {
                            menu = false
                            controller.setHidden(personId, true)
                            onBack()
                        })
                        DropdownMenuItem(text = { Text("Remove person") }, onClick = { menu = false; confirmRemove = true })
                    }
                }
            },
        )
        if (loaded != null) Header(controller, loaded, photos, editing, onEdited = { editing = false }, onReview = onReview)
        if (coverMode) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Choose a photo for the cover", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { coverMode = false }) { Text("Cancel") }
            }
        }
        MediaGrid(
            items = photos,
            settings = settings.copy(grouping = Granularity.YEAR),
            onOpen = { i ->
                if (coverMode) {
                    loaded?.faceIdByPhoto?.get(photos[i].id)?.let { controller.setCover(personId, it) }
                    coverMode = false
                } else {
                    onOpen(photos, i)
                }
            },
            selection = selection,
            modifier = Modifier.weight(1f),
            fastScroll = false,
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove this person?") },
            text = { Text("Photos stay. Only the grouping is deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    controller.removePerson(personId)
                    onBack()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }

    pickFor?.let { pick ->
        PersonPicker(
            controller, excluding = personId, offerNew = pick == Pick.MOVE,
            title = if (pick == Pick.MOVE) "Move to another person" else "Merge with",
            onDismiss = { pickFor = null },
            onPick = { target ->
                pickFor = null
                if (pick == Pick.MOVE) {
                    controller.moveToPerson(personId, selection.ids, target?.id, target?.name)
                    selection.clear()
                } else if (target != null) {
                    controller.merge(personId, listOf(target.id), name ?: target.name)
                }
            },
        )
    }
}

private enum class Pick { MERGE, MOVE }

@Composable
private fun Header(
    controller: PeopleController,
    detail: PersonDetail,
    photos: List<MediaItem>,
    editing: Boolean,
    onEdited: () -> Unit,
    onReview: () -> Unit,
) {
    val s = detail.summary
    val face by produceState<FaceRef?>(null, s.coverFaceId) { value = s.coverFaceId?.let { controller.face(it) } }
    val years = remember(photos) {
        photos.filter { it.takenMs > 0 }.map { Instant.ofEpochMilli(it.takenMs).atZone(ZoneId.systemDefault()).year }
            .let { if (it.isEmpty()) null else it.min() to it.max() }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            FaceCrop(face, 96.dp, CircleShape)
            Column(Modifier.weight(1f)) {
                if (editing || s.name == null) NameField(controller, s, autoFocus = editing, onDone = onEdited)
                else Text(s.name, style = MaterialTheme.typography.headlineSmall)
                val n = NumberFormat.getIntegerInstance().format(s.photoCount)
                Text(if (s.photoCount == 1) "1 photo" else "$n photos", style = MaterialTheme.typography.bodyMedium)
                years?.let { (a, b) -> Text(if (a == b) "$a" else "$a to $b", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (detail.suggestionCount > 0) {
            FilledTonalButton(onClick = onReview) {
                Text(if (detail.suggestionCount == 1) "Review 1 suggestion" else "Review ${detail.suggestionCount} suggestions")
            }
        }
    }
}

/** "Add name", with existing names offered as "Merge with {name}" instead of making a duplicate. */
@Composable
private fun NameField(controller: PeopleController, s: PersonSummary, autoFocus: Boolean, onDone: () -> Unit) {
    var text by rememberSaveable(s.id) { mutableStateOf(s.name.orEmpty()) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val named by produceState(emptyList<PersonSummary>(), s.id) { value = controller.namedPeople().filter { it.id != s.id } }
    val matches = text.trim().takeIf { it.isNotEmpty() }?.let { q -> named.filter { it.name!!.contains(q, ignoreCase = true) }.take(3) }.orEmpty()
    LaunchedEffect(autoFocus) { if (autoFocus) focus.requestFocus() }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text("Name") },
        placeholder = { Text("Add name") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            scope.launch {
                val clash = controller.findByName(text, excluding = s.id)
                if (clash == null) {
                    controller.rename(s.id, text)
                    onDone()
                }
            }
        }),
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
    for (m in matches) {
        // This page's person keeps its id and takes the other's name, so the page stays open.
        TextButton(onClick = {
            controller.merge(s.id, listOf(m.id), m.name)
            onDone()
        }) { Text("Merge with ${m.name}") }
    }
}

/** People to merge with or move faces to; [offerNew] adds "New person". */
@Composable
fun PersonPicker(
    controller: PeopleController,
    excluding: Long,
    offerNew: Boolean,
    title: String,
    onDismiss: () -> Unit,
    onPick: (PersonSummary?) -> Unit,
) {
    val state by controller.state.collectAsState()
    val people = state.people.orEmpty().filter { it.id != excluding }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn {
                if (offerNew) item {
                    Text("New person", color = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp))
                }
                items(people, key = { it.id }) { p ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(p) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { controller.face(it) } }
                        FaceCrop(face, 40.dp, CircleShape)
                        Text(p.name ?: "Unnamed person, ${p.photoCount} photos", modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
