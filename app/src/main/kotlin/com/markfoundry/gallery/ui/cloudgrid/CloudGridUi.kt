package com.markfoundry.gallery.ui.cloudgrid

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.cloudgrid.CloudHiddenStore
import com.markfoundry.gallery.cloudgrid.GridFilter
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.popFrom
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.cloudlib.CloudViewerEntry
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.FilterChip
import androidx.compose.ui.platform.testTag
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * "All / On this phone / Cloud only / Not backed up (n)", above the first section of Photos: [chips] says which ([CloudGridRules.chips]).
 * The count is read here from [marks], so a backup that runs draws this row again and nothing else of the screen.
 */
@Composable
fun GridFilterChips(
    filter: GridFilter,
    chips: List<GridFilter>,
    marks: androidx.compose.runtime.State<com.markfoundry.gallery.cloudgrid.BackupMarks>,
    onChoose: (GridFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        for (chip in chips) {
            FilterChip(
                selected = chip == filter,
                onClick = { onChoose(chip) },
                label = { Text(dotCase(CloudGridText.label(chip, marks.value.notBackedUp))) },
                modifier = Modifier.testTag(CloudGridRules.chipTag(chip)),
            )
        }
    }
}

/** Above the grid when moved photos cannot be shown (the bucket cannot be read on this phone now): one line, a tap opens Back up. */
@Composable
fun UnshownLine(count: Int, onOpenBackup: () -> Unit) {
    Text(
        CloudGridText.unshown(count),
        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenBackup).padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
    )
}

/** Under the chips when the filter shows nothing. */
@Composable
fun EmptyFilterLine(filter: GridFilter) {
    Text(
        CloudGridText.empty(filter),
        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.m),
    )
}

/**
 * The selection bar while a moved photo is among the chosen: the usual actions need the file on the phone, so each says so in one sentence
 * ([onMessage]), and "Remove from Photos" is on when every chosen item is a moved photo. "Move to Trash" is not offered when every chosen item
 * is a moved photo (there is no file here to trash). Restore, Put back, Info and Share link are in the Cloud viewer a tap opens.
 */
@Composable
fun CloudSelectionChrome(selected: List<MediaItem>, visible: Boolean, onRemove: (List<MediaItem>) -> Unit, onMessage: (String) -> Unit) {
    val key = remember { Any() }
    BarToolbar(key, visible = visible) {
        val allCloud = CloudGridRules.canRemove(selected)
        val off = { onMessage(CloudGridText.restoreFirst(allCloud)) }
        SelectionToolbar(
            primary = ToolbarAction(CloudGridText.REMOVE, Icons.Outlined.VisibilityOff, { if (allCloud) onRemove(selected) else onMessage(CloudGridText.REMOVE_MIXED) }),
            actions = CloudGridRules.offActions(allCloud).map { (label, icon) -> ToolbarAction(label, icon, off) },
        )
    }
}

/**
 * The Cloud viewer over the moved photos of Photos: the viewer of the Cloud library with two actions put first. "Put back on this phone" while the
 * file is in this phone's Trash (Android's own dialog; no download, nothing asked of the bucket), also for a photo the bucket lost; and "Remove
 * from Photos", which asks first and says that no file is deleted. After Android's answer the move record is settled by Free up space's own look ([LibraryViewModel.lookAtMoved]), so a photo
 * that came back is the phone's again in the record too. Once the photo asked for is no tile any more, the viewer closes; a dialog that was
 * declined, or a file Android had deleted already, leaves it open. A photo whose copy the look after the move found missing is shown as lost:
 * no Restore, Send or link, only Put back while Trash has it.
 */
@Composable
fun CloudGridViewerEntry(entry: NavBackStackEntry, nav: NavController, settings: AppSettings, vm: LibraryViewModel, actions: MediaActions) {
    val scope = rememberCoroutineScope()
    val timeline by vm.timeline.collectAsStateWithLifecycle()
    var askedFor by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(timeline, askedFor) {
        val asked = askedFor ?: return@LaunchedEffect
        // Only a read that worked says the photo is no tile any more: a read that failed shows no tile at all for a moment.
        if (CloudGridRules.closes(timeline.read, timeline.tiles.has(asked))) nav.popFrom(entry)
    }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    removing?.let { id ->
        AlertDialog(
            onDismissRequest = { removing = null },
            shape = GalleryShape.xl,
            title = { Text(CloudGridText.REMOVE_TITLE) },
            text = { Text(CloudGridText.removeBody(timeline.tiles.lost(id))) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    // The tile goes with the next list, and the viewer closes on it.
                    askedFor = id
                    CloudHiddenStore.of(context).update { it.with(listOf(id)) }
                }) { Text(dotCase(CloudGridText.REMOVE_CONFIRM)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(dotCase(CloudGridText.CANCEL)) } },
        )
    }
    CloudViewerEntry(
        entry, nav, settings, parentRoute = Route.PHOTOS,
        expected = { id -> CloudGridRules.expected(timeline.tiles.has(id), timeline.tiles.lost(id)) },
        since = { id -> timeline.tiles.movedAt(id) },
        infoNote = { id -> CloudGridRules.infoNote(lost = timeline.tiles.lost(id), inTrash = timeline.tiles.inTrash(id) != null) },
        first = { id ->
            CloudGridRules.first(
                onRemove = { removing = id },
                inTrash = timeline.tiles.inTrash(id),
                onPutBack = { item ->
                    askedFor = id
                    val asking = actions.restore(listOf(item))
                    scope.launch {
                        asking?.join()
                        vm.lookAtMoved(now = true)
                    }
                },
            )
        },
        lostToo = { id -> timeline.tiles.lost(id) },
    )
}
