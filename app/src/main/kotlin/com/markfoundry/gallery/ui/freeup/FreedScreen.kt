package com.markfoundry.gallery.ui.freeup

import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.drives.DriveStart
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Route `freed`: the shell's entry. */
@Composable
fun FreedEntry(actions: MediaActions, onBack: () -> Unit, onOpenTrash: () -> Unit, onOpenDrives: () -> Unit, onOpenDriveAt: (DriveStart) -> Unit, engine: FreeUpEngine? = null) {
    val host = rememberFreeUpHost(actions, engine)
    FreedScreen(host.controller, onBack, onOpenTrash, onOpenDrives, onOpenDriveAt)
}

/**
 * Freed up (design 2.3, screen 6): what Free up space took off this phone, by month, from its own record. It says where the only copy
 * is and how to get a photo back. Putting a photo back from the copy is not built in this round: the engine has no such call, so each row
 * shows where its copy is and opens the Drives browser at that folder, and the screen says what "Copy to phone" brings back and what it
 * does not. No button here claims to put anything back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreedScreen(
    controller: FreeUpController,
    onBack: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenDrives: () -> Unit,
    onOpenDriveAt: (DriveStart) -> Unit = {},
    phoneFree: (() -> Long?)? = null,
) {
    val ui by controller.ui.collectAsStateWithLifecycle()
    LifecycleResumeEffect(controller) {
        controller.open()
        onPauseOrDispose { controller.close() }
    }
    // Not read yet (null), read ([ListRead.rows]) or could not be read (rows null): a journal that cannot be read is said, never a crash.
    val read by produceState<ListRead?>(null, ui.summary.freed, ui.loaded) { if (ui.loaded) value = ListRead(controller.freed()) }
    val freed = read?.rows
    val couldNotRead = read != null && freed == null
    val page = remember(freed, ui.summary.destination, ui.summary.refusedBucket, ui.driveName) {
        FreedList.page(freed.orEmpty(), ui.summary.destination, ui.driveName, refused = ui.summary.refusedBucket)
    }
    val free by produceState<Long?>(null, ui.summary.freed) { value = withContext(Dispatchers.IO) { (phoneFree ?: ::freeBytes)() } }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val list = freed
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { PushedTopBar(FreeUpText.FREED_TITLE, onBack, scroll) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, top = padding.calculateTopPadding() + Spacing.s, bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            if (ui.summary.inTrash > 0) {
                item(key = "trash") {
                    Banner(
                        FreeUpText.freedInTrash(ui.summary.inTrash),
                        icon = Icons.Outlined.Info,
                        tone = BannerTone.INFO,
                        actions = listOf(BannerAction(FreeUpText.actionLabel(FreeUpAction.OPEN_TRASH), onOpenTrash)),
                    )
                }
            }
            if (couldNotRead) {
                item(key = "could-not-read") { Banner(FreeUpText.COULD_NOT_READ_LIST, icon = Icons.Outlined.Info, tone = BannerTone.WARNING) }
            }
            // Not read yet: a title and a moving bar, never a blank page under the title.
            if (read == null) item(key = "loading") { LoadingCard(FreeUpText.FREED_LOADING) }
            if (list != null && list.isEmpty()) {
                item(key = "empty") {
                    EmptyState(Icons.Outlined.SdStorage, FreeUpText.FREED_EMPTY, Modifier.fillParentMaxHeight(EMPTY_SHARE), body = FreeUpText.FREED_EMPTY_BODY)
                }
            }
            if (!list.isNullOrEmpty()) {
                item(key = "head") {
                    Column(Modifier.padding(horizontal = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(page.headline, style = MaterialTheme.typography.titleMedium)
                        free?.let { Text(FreeUpText.phoneFree(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                if (page.hasDrive) item(key = "drives") {
                    OutlinedButton(onClick = onOpenDrives, modifier = Modifier.fillMaxWidth().testTag(FreeUpAction.DRIVES.tag)) {
                        Text(dotCase(FreeUpText.actionLabel(FreeUpAction.DRIVES)))
                    }
                }
            }
            page.sections.forEachIndexed { s, section ->
                item(key = "s:$s") {
                    // A drive's heading sits apart from the last row of the one before it, more than a month heading does.
                    Column(Modifier.padding(start = Spacing.xs, end = Spacing.xs, top = if (s > 0) Spacing.l else 0.dp), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        // One drive needs no heading; several do, each with only what is known of it.
                        if (page.sections.size > 1) {
                            Text(section.title, style = MaterialTheme.typography.titleMedium)
                            Text(section.line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(section.onlyCopy, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                // Where the only copy is stays in view; how a photo comes back is one row to open, and what a copy is not is said in
                // it after that, once (under the first drive).
                item(key = "how:$s") {
                    DetailsRow(FreeUpText.FREED_HOW_TITLE, listOfNotNull(section.howToGetBack, page.whatIsLost.takeIf { s == 0 }))
                }
                for (month in section.months) {
                    item(key = "m:$s:${month.title}") {
                        Column {
                            GroupLabel(month.title)
                            Text(month.line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Spacing.xs))
                        }
                    }
                    items(month.rows.size, key = { "r:$s:${month.title}:$it" }) { i ->
                        val row = month.rows[i]
                        FreedRowView(row, onOpenDriveAt)
                    }
                }
            }
        }
    }
}

/** The share of the page the empty state is centred in (the Trash note may sit above it). */
private const val EMPTY_SHARE = 0.8f

/** A freed photo: its name (wrapped, never cut), what is known of it, and where its copy is, with a way to open the drive there. */
@Composable
private fun FreedRowView(row: FreedRow, onOpenDriveAt: (DriveStart) -> Unit) {
    val open = row.open
    val base = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)
    val click = if (open == null) base else base.clickable(onClickLabel = open.label, role = Role.Button) { onOpenDriveAt(DriveStart(open.tree, open.folder)) }.testTag("freed-row-open-drive-btn")
    Row(click.padding(horizontal = Spacing.xs, vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge)
            Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (row.copy.isNotEmpty()) Text(row.copy, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The whole row is the button: its label is a hint, not a second accent on every row.
        if (open != null) Text(dotCase(open.label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The free room on this phone's own storage, read after the last move (what is true, not what was asked for). */
private fun freeBytes(): Long? = runCatching { StatFs(Environment.getDataDirectory().path).availableBytes }.getOrNull()
