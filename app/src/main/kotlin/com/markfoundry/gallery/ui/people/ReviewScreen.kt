package com.markfoundry.gallery.ui.people

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.PersonDetail
import com.markfoundry.gallery.ml.Suggestion
import com.markfoundry.gallery.ui.albums.RollingCount
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.PushedTitle
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.dot.photoShape
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/**
 * People: review suggestions (design 5.26). One face at a time with the person's cover for comparison; "No", "Not
 * sure" and "Yes" in a button group, or swipe the card right for Yes and left for No. The card leaves in the
 * answer's direction and the next rises from 0.95. Each answer ticks lightly and can be undone from the snackbar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(
    controller: PeopleController,
    personId: Long,
    library: List<MediaItem>,
    onOpenPhoto: (List<MediaItem>, Int) -> Unit,
    onDone: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    // The list is taken once, so answering does not reshuffle what is left.
    val list by produceState<List<Suggestion>?>(null, personId) { value = controller.suggestions(personId) }
    val person by produceState<PersonDetail?>(null, personId) { value = controller.person(personId) }
    var index by rememberSaveable { mutableIntStateOf(0) }
    var last by remember { mutableStateOf<Boolean?>(null) }
    val name = person?.summary?.name
    val all = list

    fun answer(yes: Boolean?) {
        val s = all?.getOrNull(index) ?: return
        haptics.perform(HapticFeedbackType.SegmentTick)
        last = yes
        if (yes != null) controller.answer(personId, s.faceId, yes, name)
        index++
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            windowInsets = topBarInsets(),
            // PushedTitle keeps one line; the Standard title may wrap ("Is this the same person?"), so only Dot takes it.
            title = { if (LocalUiStyle.current.isDot) PushedTitle(PeopleText.reviewTitle(name)) else Text(PeopleText.reviewTitle(name)) },
            navigationIcon = { ToolbarIconButton(ToolbarAction("Close", Icons.Outlined.Close, onDone)) },
            actions = {
                if (all != null && index < all.size) {
                    RollingCount(index + 1, Modifier.padding(end = Spacing.m)) { n ->
                        Text(dotCase("$n of ${all.size}"), style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        )
        when {
            all == null -> Unit
            index >= all.size -> EmptyState(Icons.Outlined.TaskAlt, "All done", body = PeopleText.allDone(name), actionLabel = "Done", onAction = onDone)
            else -> {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AnimatedContent(
                        targetState = index,
                        transitionSpec = {
                            if (motion.reduced) {
                                motion.fadeThrough()
                            } else {
                                val leave = when (last) {
                                    true -> slideOutHorizontally(motion.spatial()) { it } + fadeOut(motion.effects())
                                    false -> slideOutHorizontally(motion.spatial()) { -it } + fadeOut(motion.effects())
                                    null -> scaleOut(motion.spatial(), targetScale = NEXT_FROM) + fadeOut(motion.effects())
                                }
                                (fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = NEXT_FROM)) togetherWith leave
                            }
                        },
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(top = Spacing.l),
                        label = "reviewCard",
                    ) { i ->
                        all.getOrNull(i)?.let { s -> ReviewCard(controller, s, library, onOpenPhoto, onSwiped = ::answer) }
                    }
                    Comparison(controller, person, name, Modifier.padding(top = Spacing.l))
                }
                Answers(onAnswer = ::answer, modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m))
            }
        }
    }
}

/** The next card rises from this scale (design 5.26). */
private const val NEXT_FROM = 0.95f

/**
 * The face to judge: a 240 dp crop with 28 dp corners and the date of its photo. Dragging moves it with the finger and
 * tilts it a little; past the threshold (or with a fling) it answers, otherwise it springs back. Tapping it opens
 * the whole photo. TalkBack users get the buttons, which are the primary path.
 */
@Composable
private fun ReviewCard(
    controller: PeopleController,
    s: Suggestion,
    library: List<MediaItem>,
    onOpenPhoto: (List<MediaItem>, Int) -> Unit,
    onSwiped: (Boolean) -> Unit,
) {
    val item = remember(s.photoId, library) { library.firstOrNull { it.id == s.photoId } }
    val zone = remember { ZoneId.systemDefault() }
    val date = item?.takenMs?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone) }
    val face by produceState<FaceRef?>(null, s.faceId) { value = controller.face(s.faceId) }
    val scope = rememberCoroutineScope()
    val reduced = LocalMotion.current.reduced
    val offset = remember { Animatable(0f) }
    var width by remember { mutableStateOf(1f) }
    val flingPx = with(LocalDensity.current) { FLING_DP_PER_S.dp.toPx() }
    val drag = rememberDraggableState { d -> scope.launch { offset.snapTo(offset.value + d) } }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        FaceCrop(
            face, PeopleSizes.reviewCard, photoShape(RoundedCornerShape(Corners.xl)),
            Modifier
                .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                .graphicsLayer {
                    translationX = offset.value
                    rotationZ = ReviewSwipe.tilt(offset.value, width)
                }
                .draggable(
                    drag, Orientation.Horizontal,
                    onDragStopped = { v ->
                        when (val yes = ReviewSwipe.decide(offset.value, v, width, flingPx)) {
                            // Design 7.10: the finger still moves it; reduced motion puts it back without the spring.
                            null -> if (reduced) offset.snapTo(0f) else offset.animateTo(0f, spring(RETURN_DAMPING, RETURN_STIFFNESS))
                            else -> onSwiped(yes)
                        }
                    },
                )
                .clickable(enabled = item != null, role = Role.Image, onClickLabel = "Open the photo") { item?.let { onOpenPhoto(listOf(it), 0) } }
                .semantics {
                    contentDescription = date?.let { "Face from a photo taken ${it.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))}" } ?: "Face from a photo"
                },
        )
        date?.let {
            Text(
                dotCase("from ${it.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}"),
                style = MaterialTheme.typography.bodyMedium.monoIfDot(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Design 7.2's spring back for a released card. */
private const val RETURN_DAMPING = 0.75f
private const val RETURN_STIFFNESS = 400f
private const val FLING_DP_PER_S = 1000

/** The person's cover face for comparison. */
@Composable
private fun Comparison(controller: PeopleController, person: PersonDetail?, name: String?, modifier: Modifier = Modifier) {
    val coverId = person?.summary?.coverFaceId
    val cover by produceState<FaceRef?>(null, coverId) { value = coverId?.let { controller.face(it) } }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        FaceAvatar(cover, PeopleSizes.bigFace)
        Column {
            Text(name ?: "This person", style = MaterialTheme.typography.titleSmall)
            Text("for comparison", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "No" (outlined), "Not sure" (text), "Yes" (filled) in a `ButtonGroup`: the pressed one widens a little. */
@Composable
private fun Answers(onAnswer: (Boolean?) -> Unit, modifier: Modifier = Modifier) {
    ButtonGroup(
        overflowIndicator = { menu -> ButtonGroupDefaults.OverflowIndicator(menu) },
        modifier = modifier.fillMaxWidth(),
    ) {
        customItem(
            buttonGroupContent = {
                val press = remember { MutableInteractionSource() }
                OutlinedButton(
                    onClick = { onAnswer(false) },
                    interactionSource = press,
                    modifier = Modifier.weight(1f).animateWidth(press).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase("No")) }
            },
            menuContent = { menu -> DropdownMenuItem(text = { Text("No") }, onClick = { menu.dismiss(); onAnswer(false) }) },
        )
        customItem(
            buttonGroupContent = {
                val press = remember { MutableInteractionSource() }
                TextButton(
                    onClick = { onAnswer(null) },
                    interactionSource = press,
                    modifier = Modifier.weight(1f).animateWidth(press).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase("Not sure")) }
            },
            menuContent = { menu -> DropdownMenuItem(text = { Text("Not sure") }, onClick = { menu.dismiss(); onAnswer(null) }) },
        )
        customItem(
            buttonGroupContent = {
                val press = remember { MutableInteractionSource() }
                Button(
                    onClick = { onAnswer(true) },
                    interactionSource = press,
                    modifier = Modifier.weight(1f).animateWidth(press).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase("Yes")) }
            },
            menuContent = { menu -> DropdownMenuItem(text = { Text("Yes") }, onClick = { menu.dismiss(); onAnswer(true) }) },
        )
    }
}
