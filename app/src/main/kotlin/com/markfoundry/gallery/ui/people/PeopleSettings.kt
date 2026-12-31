package com.markfoundry.gallery.ui.people

import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.SegmentedList
import com.markfoundry.gallery.ui.components.WellTone
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.Switch
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/**
 * People settings (design 5.27, also Settings > People): the master switch, "Scan only while charging", hidden people,
 * the size of the face data, and one way out in its own group, "Delete all face data". Turning the switch off asks the
 * same question and does the same thing. Turning it on goes through the consent screen, the only way in (5.23).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleSettingsScreen(
    controller: PeopleController,
    state: PeopleState,
    onBack: () -> Unit,
    onHidden: () -> Unit,
    onTurnOn: () -> Unit,
    onAskDelete: () -> Unit,
    deleting: Boolean,
) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val on = state.prefs.enabled
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Column(Modifier.fillMaxSize()) {
        PushedTopBar("People settings", onBack, scroll)
        Column(
            Modifier.weight(1f).nestedScroll(scroll.nestedScrollConnection).verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupGap),
        ) {
            SegmentedList {
                item(
                    // On: the line says what the switch does when it is turned off, so the confirm that follows is no surprise.
                    "People", supporting = if (on) "Turning this off deletes all face data" else "Group photos by who is in them", icon = Icons.Outlined.Face,
                    onClick = { if (on) onAskDelete() else onTurnOn() },
                    trailing = {
                        Switch(checked = on, onCheckedChange = { want ->
                            haptics.perform(if (want) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                            if (want) onTurnOn() else onAskDelete()
                        })
                    },
                )
            }
            AnimatedContent(on, transitionSpec = { motion.fadeThrough() }, label = "peopleOn") { enabled ->
                if (!enabled) {
                    Text(
                        "People is off. No face data is stored.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupGap)) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            SegmentedList {
                                item(
                                    "Scan only while charging",
                                    supporting = "Scan now still works at any time",
                                    icon = Icons.Outlined.BatteryChargingFull,
                                    onClick = { controller.setOnlyWhileCharging(!state.prefs.onlyWhileCharging) },
                                    trailing = {
                                        Switch(checked = state.prefs.onlyWhileCharging, onCheckedChange = { want ->
                                            haptics.perform(if (want) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                                            controller.setOnlyWhileCharging(want)
                                        })
                                    },
                                )
                                item(
                                    "Hidden people",
                                    supporting = if (state.hidden.isEmpty()) "None" else PeopleText.people(state.hidden.size),
                                    icon = Icons.Outlined.VisibilityOff,
                                    onClick = onHidden,
                                    trailing = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                                )
                                item(
                                    "Face data on this phone",
                                    supporting = "Not backed up",
                                    icon = Icons.Outlined.Storage,
                                    trailing = {
                                        Text(
                                            Formatter.formatShortFileSize(context, state.storageBytes),
                                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                )
                            }
                            // The exact claim (review 25 Dec, P1 11), under the group: a row's supporting line stops at two lines.
                            Text(
                                PeopleText.SETTINGS_AT_REST,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs),
                            )
                        }
                        DeleteAllRow(deleting, onAskDelete)
                    }
                }
            }
        }
    }
}

/** The one destructive row, in `error` with its icon and the consequence line (design 5.27, 2.1). */
@Composable
private fun DeleteAllRow(deleting: Boolean, onClick: () -> Unit) {
    val error = MaterialTheme.colorScheme.error
    val motion = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    val shape = segmentShape(0, 1)
    Surface(
        onClick = onClick,
        enabled = !deleting,
        shape = if (dot) shape.forDot() else shape,
        color = if (dot) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().then(if (dot) Modifier.dotSegmentOutline(shape) else Modifier).semantics(mergeDescendants = true) {
            contentDescription = "Delete all face data. Removes every group and name. Photos are not touched."
        },
    ) {
        Row(
            Modifier.heightIn(min = LocalLookTokens.current.listItemMinHeight).padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Box(Modifier.size(PeopleSizes.listFace), contentAlignment = Alignment.Center) {
                AnimatedContent(deleting, transitionSpec = { motion.fadeThrough() }, label = "deleting") { busy ->
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(Spacing.l), color = error, strokeWidth = Spacing.xs / 2)
                    } else {
                        IconWell(Icons.Outlined.ErrorOutline, tone = WellTone.ERROR)
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text("Delete all face data", style = MaterialTheme.typography.bodyLarge, color = error)
                Text("Removes every group and name. Photos are not touched.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * "Delete all face data?" (design 5.27): the consequence in plain words and a filled `error` Delete. Used by the row,
 * the master switch and "Turn off People" on the other People pages.
 */
@Composable
fun DeleteAllDialog(onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete all face data?") },
        text = { Text("All groups, names and face data are removed from this phone. Your photos are not touched. This cannot be undone.") },
        confirmButton = {
            Button(
                onClick = onDelete,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(dotCase("Delete")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dotCase("Cancel")) } },
    )
}

/** Hidden people: still grouped, not shown in People; "Show" brings one back (and can be undone). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiddenPeopleScreen(controller: PeopleController, state: PeopleState, onBack: () -> Unit) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val dot = LocalUiStyle.current.isDot
    Column(Modifier.fillMaxSize()) {
        PushedTopBar("Hidden people", onBack, scroll)
        if (state.hidden.isEmpty()) {
            EmptyState(Icons.Outlined.VisibilityOff, "No hidden people", body = "People you hide stay grouped but are not shown in People.")
        } else {
            LazyColumn(
                Modifier.nestedScroll(scroll.nestedScrollConnection),
                contentPadding = PaddingValues(horizontal = Spacing.screenMargin, vertical = Spacing.s),
                verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
            ) {
                itemsIndexed(state.hidden, key = { _, p -> p.id }) { i, p ->
                    val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { controller.face(it) } }
                    val shape = segmentShape(i, state.hidden.size)
                    Surface(
                        shape = if (dot) shape.forDot() else shape,
                        color = if (dot) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer,
                        modifier = itemMotion().fillMaxWidth().then(if (dot) Modifier.dotSegmentOutline(shape) else Modifier),
                    ) {
                        Row(
                            Modifier.heightIn(min = LocalLookTokens.current.listItemMinHeight).padding(start = Spacing.listItemHorizontal, end = Spacing.xs, top = Spacing.listItemVertical, bottom = Spacing.listItemVertical),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        ) {
                            FaceCrop(face, PeopleSizes.listFace, CircleShape)
                            Column(Modifier.weight(1f)) {
                                Text(PeopleText.displayName(p.name), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(dotCase(PeopleText.photos(p.photoCount)), style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { controller.setHidden(p.id, false) }, modifier = Modifier.semantics { contentDescription = "Show ${PeopleText.displayName(p.name)}" }) {
                                Text(dotCase("Show"))
                            }
                        }
                    }
                }
            }
        }
    }
}
