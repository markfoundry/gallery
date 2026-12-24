package com.markfoundry.gallery.ui.people

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.PersonDetail
import com.markfoundry.gallery.ml.Suggestion
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** DESIGN 5.26 "Review suggestions", plain: one face at a time, No / Not sure / Yes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(
    controller: PeopleController,
    personId: Long,
    library: List<MediaItem>,
    onOpenPhoto: (List<MediaItem>, Int) -> Unit,
    onDone: () -> Unit,
) {
    // The list is taken once, so answering does not reshuffle what is left.
    val list by produceState<List<Suggestion>?>(null, personId) { value = controller.suggestions(personId) }
    val person by produceState<PersonDetail?>(null, personId) { value = controller.person(personId) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    val name = person?.summary?.name
    val all = list
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(if (name != null) "Is this $name?" else "Is this the same person?") },
            navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.Outlined.Close, contentDescription = "Close") } },
            actions = { if (all != null && index < all.size) Text("${index + 1} of ${all.size}", modifier = Modifier.padding(end = 16.dp)) },
        )
        when {
            all == null -> Unit
            index >= all.size -> PeopleEmpty(Icons.Outlined.TaskAlt, "All done", "Thanks. Grouping for ${name ?: "this person"} is up to date.") {
                Button(onClick = onDone) { Text("Done") }
            }
            else -> ReviewCard(
                controller, all[index], person, name, library, onOpenPhoto,
                onAnswer = { yes ->
                    if (yes != null) controller.answer(personId, all[index].faceId, yes)
                    index++
                },
            )
        }
    }
}

@Composable
private fun ColumnScope.ReviewCard(
    controller: PeopleController,
    s: Suggestion,
    person: PersonDetail?,
    name: String?,
    library: List<MediaItem>,
    onOpenPhoto: (List<MediaItem>, Int) -> Unit,
    onAnswer: (yes: Boolean?) -> Unit,
) {
    val item = library.firstOrNull { it.id == s.photoId }
    val date = item?.takenMs?.takeIf { it > 0 }?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }
    val face by produceState<FaceRef?>(null, s.faceId) { value = controller.face(s.faceId) }
    val coverId = person?.summary?.coverFaceId
    val cover by produceState<FaceRef?>(null, coverId) { value = coverId?.let { controller.face(it) } }
    Column(
        Modifier.fillMaxWidth().weight(1f).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FaceCrop(
            face, 240.dp, RoundedCornerShape(28.dp),
            Modifier
                .semantics { contentDescription = if (date != null) "Face from a photo taken $date" else "Face from a photo" }
                .clickable(enabled = item != null) { item?.let { onOpenPhoto(listOf(it), 0) } },
        )
        date?.let { Text("from $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FaceCrop(cover, 72.dp, CircleShape)
            Text(if (name != null) "$name, for comparison" else "This person, for comparison", style = MaterialTheme.typography.bodySmall)
        }
    }
    Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        OutlinedButton(onClick = { onAnswer(false) }) { Text("No") }
        TextButton(onClick = { onAnswer(null) }) { Text("Not sure") }
        Button(onClick = { onAnswer(true) }) { Text("Yes") }
    }
}
