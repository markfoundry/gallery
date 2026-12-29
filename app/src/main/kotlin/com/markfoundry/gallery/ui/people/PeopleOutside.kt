package com.markfoundry.gallery.ui.people

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.ModelStatus
import com.markfoundry.gallery.ml.PeopleRuntime
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.ml.ScanPhase
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

// People as other screens show it: Search (design 5.21, 5.22), the info sheet (5.10) and the Utilities card (5.16).
// Everything here is empty while People is off or its models are missing, and re-reads on every People change, so a
// rename shows at once and "Delete all face data" clears it at once (5.27).

/** The people People shows (visible, three photos or named), most photographed first; empty while People is off. */
@Composable
fun rememberVisiblePeople(): List<PersonSummary> {
    val context = LocalContext.current
    val people by produceState(emptyList<PersonSummary>(), context) {
        val rt = withContext(Dispatchers.IO) { PeopleRuntime.get(context) }
        combine(rt.prefs.flow, rt.engine.version) { p, _ -> p.enabled }.collectLatest { on ->
            value = if (on) withContext(Dispatchers.IO) { PeopleOrder.sort(rt.engine.people()) } else emptyList()
        }
    }
    return people
}

/** The photos of [personIds], for Search results by name. */
suspend fun photosOfPeople(context: Context, personIds: Collection<Long>): Set<Long> = withContext(Dispatchers.IO) {
    if (personIds.isEmpty()) return@withContext emptySet()
    val engine = PeopleRuntime.get(context).engine
    personIds.flatMapTo(HashSet()) { engine.photosOfPerson(it) }
}

private suspend fun faceOf(context: Context, faceId: Long): FaceRef? = withContext(Dispatchers.IO) { PeopleRuntime.get(context).engine.face(faceId) }

/**
 * Search start's People row (design 5.21): a heading with "See all", then 56 dp faces with names ("Add name" for
 * unnamed groups), scrolling sideways. The caller shows it only when People is on and has at least one person.
 */
@Composable
fun PeopleSearchRow(people: List<PersonSummary>, onPerson: (Long) -> Unit, onSeeAll: () -> Unit) {
    val context = LocalContext.current
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).padding(start = Spacing.screenMargin + Spacing.xs, end = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Dot draws the heading in dot type at full ink; Standard keeps the quiet label.
            if (LocalUiStyle.current.isDot) {
                DotHeading("People", Modifier.weight(1f))
            } else {
                Text(
                    "People",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
            }
            TextButton(onClick = onSeeAll) { Text(dotCase("See all")) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = Spacing.sm), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            items(PeopleSearch.row(people), key = { it.id }) { p ->
                val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { faceOf(context, it) } }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(PeopleSizes.searchFace + Spacing.m)
                        .clip(containerShape(GalleryShape.m))
                        .clickable { onPerson(p.id) }
                        .semantics(mergeDescendants = true) { contentDescription = PeopleText.cell(p) }
                        .padding(vertical = Spacing.xs),
                ) {
                    FaceAvatar(face, PeopleSizes.searchFace)
                    Text(
                        p.name ?: "Add name",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (p.name == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = Spacing.xs).then(if (p.name == null) Modifier.dotCue() else Modifier),
                    )
                }
            }
        }
    }
}

/**
 * The info sheet's People row (design 5.10): the visible people in this photo as small face chips with their names.
 * Shown only when People is on and someone is in the photo. With [onOpenPerson] each chip is a button that opens that
 * person's page (a 48 dp target, read as the name, then "Open photos"); without it the row is display only, read as one line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PeopleInPhotoRow(photoId: Long, modifier: Modifier = Modifier, onOpenPerson: ((Long) -> Unit)? = null) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    val people by produceState(emptyList<PersonSummary>(), context, photoId) {
        val rt = withContext(Dispatchers.IO) { PeopleRuntime.get(context) }
        combine(rt.prefs.flow, rt.engine.version) { p, _ -> p.enabled }.collectLatest { on ->
            value = if (on) withContext(Dispatchers.IO) { rt.engine.peopleInPhoto(photoId) } else emptyList()
        }
    }
    AnimatedVisibility(
        visible = people.isNotEmpty(),
        enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
        exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial()),
        modifier = modifier,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Spacing.touchTarget)
                .then(
                    if (onOpenPerson == null) {
                        Modifier.semantics(mergeDescendants = true) { contentDescription = "People: " + people.joinToString { PeopleText.displayName(it.name) } }
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = Spacing.l - Spacing.xs, vertical = Spacing.sm - 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Face, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(Spacing.icon))
            Spacer(Modifier.width(Spacing.listItemHorizontal))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for (p in people) {
                    val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { faceOf(context, it) } }
                    PersonChip(p, face, dot, onOpenPerson?.let { open -> { open(p.id) } })
                }
            }
        }
    }
}

/** A face and a name in a pill; with [onOpen] a button whose 48 dp target is a little larger than the pill. */
@Composable
private fun PersonChip(p: PersonSummary, face: FaceRef?, dot: Boolean, onOpen: (() -> Unit)?) {
    val pill: @Composable () -> Unit = {
        Row(
            Modifier
                .then(if (dot) Modifier.dotOutline(CircleShape) else Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, GalleryShape.full))
                .padding(start = Spacing.xs, end = if (p.name != null) Spacing.sm else Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            FaceCrop(face, PeopleSizes.chipFace, CircleShape)
            p.name?.let { Text(dotCase(it), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
    if (onOpen == null) {
        pill()
        return
    }
    Box(
        Modifier
            // An unnamed person's pill is a face only, narrower than a finger.
            .heightIn(min = Spacing.touchTarget)
            .widthIn(min = Spacing.touchTarget)
            .clip(GalleryShape.full)
            .clickable(role = Role.Button, onClickLabel = PeopleText.OPEN_PHOTOS, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = PeopleText.displayName(p.name) },
        contentAlignment = Alignment.Center,
    ) { pill() }
}

/**
 * The Utilities tool card's People line (design 5.16) once People is on: "8 people", "Scanning 26%", "Models not
 * installed". Null while People is off (the Utilities card says "Off" itself) or not known yet.
 */
@Composable
fun rememberPeopleToolStatus(): String? {
    val context = LocalContext.current
    val line by produceState<String?>(null, context) {
        val rt = withContext(Dispatchers.IO) { PeopleRuntime.get(context) }
        combine(rt.prefs.flow, rt.engine.version, rt.engine.progress) { p, _, progress -> p.enabled to progress }.collectLatest { (on, progress) ->
            value = if (!on) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    val models = rt.models.status()
                    val count = if (models == ModelStatus.READY) rt.engine.people().size else null
                    PeopleToolStatus.line(models, progress.phase == ScanPhase.RUNNING, progress.done, progress.total, count)
                }
            }
        }
    }
    return line
}
