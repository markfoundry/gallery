package com.markfoundry.gallery.ui.freeup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.freeup.CheckMethod
import com.markfoundry.gallery.freeup.FreeUpKinds
import com.markfoundry.gallery.freeup.FreeUpLimits
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpWhy
import com.markfoundry.gallery.ui.components.dot.Checkbox
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.drives.rememberOpenedStore
import com.markfoundry.gallery.ui.drives.valueOr
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.settings.NavRow
import com.markfoundry.gallery.ui.settings.RowContent
import com.markfoundry.gallery.ui.settings.RowSurface
import com.markfoundry.gallery.ui.settings.SegmentedChoice
import com.markfoundry.gallery.ui.settings.SettingSwitch
import com.markfoundry.gallery.ui.theme.Spacing

/** The folders the backup takes, as the Choose screen and its sheet list them (the backup's own folder on this phone left out). */
@Composable
internal fun rememberBackedUpFolders(vm: LibraryViewModel): List<FolderChoice> {
    val config = rememberOpenedStore(BackupStores::config).valueOr(BackupConfig())
    val albums by vm.albums.collectAsStateWithLifecycle()
    val own = config.folderOnThisPhone
    return remember(albums, config.albums, own) {
        val keys = config.albums.mapTo(HashSet(), BackupSelection::normal)
        val first = BackupSelection.DEFAULT_ALBUMS.mapTo(HashSet(), BackupSelection::normal)
        albums.filter { BackupSelection.normal(it.key) in keys && (own == null || !BackupSelection.isInside(it.key, own)) }
            .sortedWith(compareBy({ BackupSelection.normal(it.key) !in first }, { it.name.lowercase() }))
            .map { FolderChoice(it.key, it.name, it.count) }
    }
}

private const val CHOICE_ROWS = 5

/**
 * The five choices of the Choose screen (design 2.1): how old, photos or videos, which folders, and the two things that stay unless
 * the user says otherwise. Every change reads the numbers again; nothing here touches the drive or a photo. For a bucket the same
 * choices have 13.2's words: "Older than", and the two switches say "Include" and are off until turned on.
 */
@Composable
internal fun ChoicesGroup(ui: FreeUpUi, controller: FreeUpController, onFolders: () -> Unit, modifier: Modifier = Modifier) {
    val o = ui.options
    val ages = FreeUpLimits.AGE_CHOICES
    // A bucket has two more: whether a video is read back in full, and how the check proves a copy.
    val rows = if (ui.bucket) CHOICE_ROWS + 2 else CHOICE_ROWS
    Column(modifier) {
        GroupLabel(FreeUpText.CHOICES_HEADING)
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
            RowSurface(segmentShape(0, rows), Modifier.testTag("freeup-age-pick")) {
                Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)) {
                    val ageTitle = if (ui.bucket) BucketText.ageTitle(o.effectiveAgeDays) else FreeUpText.ageTitle(o.effectiveAgeDays)
                    Text(ageTitle, style = MaterialTheme.typography.bodyLarge)
                    SegmentedChoice(
                        labels = ages.map(FreeUpText::ageLabel),
                        selected = ages.indexOf(o.effectiveAgeDays),
                        onSelect = { controller.setAge(ages[it]) },
                        description = ageTitle,
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
            RowSurface(segmentShape(1, rows), Modifier.testTag("freeup-kinds-pick")) {
                Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)) {
                    Text(FreeUpText.KINDS_TITLE, style = MaterialTheme.typography.bodyLarge)
                    SegmentedChoice(
                        labels = FreeUpKinds.entries.map(FreeUpText::kindsLabel),
                        selected = o.kinds.ordinal,
                        onSelect = { controller.setKinds(FreeUpKinds.entries[it]) },
                        description = FreeUpText.KINDS_TITLE,
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
            }
            NavRow(
                title = FreeUpText.FOLDERS_TITLE,
                summary = FreeUpText.foldersSummary(FolderPicks.count(ui.folders, o.folders), ui.folders.size),
                shape = segmentShape(2, rows),
                onClick = onFolders,
                modifier = Modifier.testTag("freeup-folders-open-btn"),
                icon = Icons.Outlined.Folder,
            )
            if (ui.bucket) {
                KeepRow(BucketText.INCLUDE_FAVOURITES, BucketText.INCLUDE_FAVOURITES_BODY, o.includeFavourites, segmentShape(3, rows), "freeup-include-favourites-switch") {
                    controller.setIncludeFavourites(it)
                }
                KeepRow(BucketText.INCLUDE_PRIVATE, BucketText.INCLUDE_PRIVATE_BODY, o.includePrivate, segmentShape(4, rows), "freeup-include-private-switch") {
                    controller.setIncludePrivate(it)
                }
                KeepRow(BucketText.CHECK_VIDEOS_IN_FULL, BucketText.CHECK_VIDEOS_IN_FULL_BODY, o.checkVideosInFull, segmentShape(5, rows), "freeup-check-videos-in-full-switch") {
                    controller.setCheckVideosInFull(it)
                }
                RowSurface(segmentShape(6, rows), Modifier.testTag("freeup-check-method-pick")) {
                    Column(Modifier.padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)) {
                        Text(BucketText.CHECK_METHOD, style = MaterialTheme.typography.bodyLarge)
                        Text(BucketText.checkMethodBody(o.method), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SegmentedChoice(
                            labels = CheckMethod.entries.map(BucketText::checkMethodLabel),
                            selected = o.method.ordinal,
                            onSelect = { controller.setCheckMethod(CheckMethod.entries[it]) },
                            description = BucketText.CHECK_METHOD,
                            modifier = Modifier.padding(top = Spacing.s),
                        )
                    }
                }
            } else {
                KeepRow(FreeUpText.KEEP_FAVORITES, FreeUpText.KEEP_FAVORITES_BODY, !o.includeFavourites, segmentShape(3, rows), "freeup-keep-favorites-switch") {
                    controller.setIncludeFavourites(!it)
                }
                KeepRow(FreeUpText.KEEP_PRIVATE, FreeUpText.KEEP_PRIVATE_BODY, !o.includePrivate, segmentShape(4, rows), "freeup-keep-private-switch") {
                    controller.setIncludePrivate(!it)
                }
            }
        }
    }
}

/** A switch row: [on] is what the switch shows (keep for a drive, include for a bucket). */
@Composable
private fun KeepRow(title: String, body: String, on: Boolean, shape: androidx.compose.ui.graphics.Shape, tag: String, onChange: (Boolean) -> Unit) {
    RowSurface(
        shape,
        Modifier.testTag(tag),
        onClick = { onChange(!on) },
        role = Role.Switch,
        semantics = { toggleableState = ToggleableState(on) },
    ) {
        RowContent(title = title, supporting = body) { SettingSwitch(on, enabled = true, onChange = null) }
    }
}

/** "Folders to check": the backup's folders with a tick each. All ticked is "every backed-up folder". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FreeUpFoldersSheet(folders: List<FolderChoice>, chosen: Set<String>?, onChange: (Set<String>?) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            FreeUpText.FOLDERS_SHEET_TITLE,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
        )
        Text(
            FreeUpText.FOLDERS_SHEET_BODY,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.screenMargin),
        )
        if (folders.isEmpty()) {
            Text(
                FreeUpText.foldersSummary(0, 0),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.m),
            )
        }
        LazyColumn(Modifier.navigationBarsPadding().padding(top = Spacing.s, bottom = Spacing.l)) {
            items(folders, key = { it.key }) { folder ->
                val on = FolderPicks.isOn(folders, chosen, folder.key)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = Spacing.touchTarget)
                        .toggleable(value = on, role = Role.Checkbox, onValueChange = { onChange(FolderPicks.toggle(folders, chosen, folder.key)) })
                        .testTag("freeup-folder-pick")
                        .padding(horizontal = Spacing.screenMargin),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    Checkbox(checked = on, onCheckedChange = null)
                    Text(folder.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(SizeFormat.count(folder.count), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * "Show them": the photos whose copy did not match, each with the reason, and Back up again when that can fix it. For a bucket, the
 * photos its check kept, with 13.2's words, and [only] one reason when a kept row opened it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoMatchSheet(
    controller: FreeUpController,
    drive: String,
    canBackUpAgain: Boolean,
    onBackUpAgain: () -> Unit,
    onDismiss: () -> Unit,
    bucket: Boolean = false,
    only: FreeUpWhy? = null,
) {
    val read by produceState<ListRead?>(null) { value = ListRead(controller.noMatches()) }
    val rows = read?.rows?.filter { only == null || it.why == only }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            if (bucket) BucketText.KEPT_TITLE else FreeUpText.NO_MATCH_TITLE,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
        )
        Text(
            if (bucket) BucketText.KEPT_BODY else FreeUpText.NO_MATCH_BODY,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.screenMargin),
        )
        if (canBackUpAgain) {
            Button(onClick = onBackUpAgain, modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s).fillMaxWidth().testTag(FreeUpAction.BACK_UP_AGAIN.tag)) {
                Text(dotCase(FreeUpText.actionLabel(FreeUpAction.BACK_UP_AGAIN)))
            }
        }
        if (read != null && rows == null) {
            Text(FreeUpText.COULD_NOT_READ_SHEET, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s))
        }
        // Reading: a moving bar. Read and nothing to list (it was put right since): said, so the sheet is never a title over nothing.
        if (read == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Spacing.screenMargin, vertical = Spacing.m))
        if (rows != null && rows.isEmpty()) {
            Text(
                FreeUpText.SHEET_EMPTY,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.m),
            )
        }
        LazyColumn(Modifier.navigationBarsPadding().padding(top = Spacing.s, bottom = Spacing.l)) {
            items(rows.orEmpty(), key = { it.storeKey }) { r ->
                Column(Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).padding(horizontal = Spacing.screenMargin, vertical = Spacing.xs)) {
                    Text(r.name, style = MaterialTheme.typography.bodyLarge)
                    Text(r.why?.let { if (bucket) BucketText.why(it) else FreeUpText.why(it, drive) }.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
