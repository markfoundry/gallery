package com.markfoundry.gallery.ui.people

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ml.FaceRef

/**
 * DESIGN 5.27, plain: the switch, "Scan only while charging", hidden people, storage, delete all.
 * Turning the switch off asks the same question as "Delete all face data" and does the same thing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleSettingsScreen(controller: PeopleController, state: PeopleState, onBack: () -> Unit, onHidden: () -> Unit, onTurnedOff: () -> Unit) {
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val on = state.prefs.enabled
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("People settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } },
        )
        Column(Modifier.padding(16.dp)) {
            Card(Modifier.fillMaxWidth()) {
                ListItem(
                    headlineContent = { Text("People") },
                    supportingContent = { Text("Group photos by who is in them") },
                    trailingContent = { Switch(checked = on, onCheckedChange = { if (it) controller.turnOn() else confirm = true }) },
                )
            }
            if (!on) {
                Text("People is off. No face data is stored.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
            } else {
                Card(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    ListItem(
                        headlineContent = { Text("Scan only while charging") },
                        trailingContent = { Switch(checked = state.prefs.onlyWhileCharging, onCheckedChange = controller::setOnlyWhileCharging) },
                    )
                    ListItem(headlineContent = { Text("Hidden people") }, modifier = Modifier.clickable(onClick = onHidden))
                    ListItem(
                        headlineContent = { Text("Face data on this phone") },
                        trailingContent = { Text(Formatter.formatShortFileSize(context, state.storageBytes)) },
                    )
                }
                Card(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    ListItem(
                        leadingContent = {
                            if (deleting) CircularProgressIndicator(Modifier.size(24.dp))
                            else Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        },
                        headlineContent = { Text("Delete all face data", color = MaterialTheme.colorScheme.error) },
                        supportingContent = { Text("Removes every group and name. Photos are not touched.") },
                        modifier = Modifier
                            .clickable(enabled = !deleting) { confirm = true }
                            .semantics { contentDescription = "Delete all face data. Removes every group and name. Photos are not touched." },
                    )
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete all face data?") },
            text = { Text("All groups, names and face data are removed from this phone. Your photos are not touched. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    deleting = true
                    FaceCrops.clear()
                    controller.deleteAll {
                        deleting = false
                        onTurnedOff()
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

/** Hidden people, with a way back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiddenPeopleScreen(controller: PeopleController, state: PeopleState, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Hidden people") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } },
        )
        if (state.hidden.isEmpty()) {
            PeopleEmpty(Icons.Outlined.VisibilityOff, "No hidden people", "People you hide stay grouped but are not shown in People.")
        } else {
            LazyColumn {
                items(state.hidden, key = { it.id }) { p ->
                    val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { controller.face(it) } }
                    ListItem(
                        leadingContent = { FaceCrop(face, 48.dp, CircleShape) },
                        headlineContent = { Text(p.name ?: "Unnamed person") },
                        supportingContent = { Text("${p.photoCount} photos") },
                        trailingContent = { TextButton(onClick = { controller.setHidden(p.id, false) }) { Text("Show") } },
                    )
                }
            }
        }
    }
}
