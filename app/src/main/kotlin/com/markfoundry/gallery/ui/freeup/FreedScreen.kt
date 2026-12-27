package com.markfoundry.gallery.ui.freeup

import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.settings.GroupLabel
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Route `freed`: the shell's entry. */
@Composable
fun FreedEntry(actions: MediaActions, onBack: () -> Unit, onOpenTrash: () -> Unit, onOpenDrives: () -> Unit, engine: FreeUpEngine? = null) {
    val host = rememberFreeUpHost(actions, engine)
    FreedScreen(host.controller, onBack, onOpenTrash, onOpenDrives)
}

/**
 * Freed up (design 2.3, screen 6): what Free up space took off this phone, by month, from its own record. It says where the only copy
 * is and how to get a photo back. Putting a photo back from the copy is not built in this round: the engine has no such call, so the
 * screen says how to copy it from the drive by hand and does not offer a button that would not work.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreedScreen(controller: FreeUpController, onBack: () -> Unit, onOpenTrash: () -> Unit, onOpenDrives: () -> Unit, phoneFree: (() -> Long?)? = null) {
    val ui by controller.ui.collectAsStateWithLifecycle()
    LifecycleResumeEffect(controller) {
        controller.open()
        onPauseOrDispose { controller.close() }
    }
    val freed by produceState<List<FreeUpRecord>?>(null, ui.summary.freed, ui.loaded) { if (ui.loaded) value = controller.freed() }
    val page = remember(freed, ui.summary.destination, ui.driveName) { FreedList.page(freed.orEmpty(), ui.summary.destination, ui.driveName) }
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
            if (list != null && list.isEmpty()) {
                item(key = "empty") { Text(FreeUpText.FREED_EMPTY, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = Spacing.xs)) }
            }
            if (!list.isNullOrEmpty()) {
                item(key = "head") {
                    Column(Modifier.padding(horizontal = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(page.headline, style = MaterialTheme.typography.titleMedium)
                        free?.let { Text(FreeUpText.phoneFree(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                item(key = "drives") {
                    OutlinedButton(onClick = onOpenDrives, modifier = Modifier.fillMaxWidth().testTag(FreeUpAction.DRIVES.tag)) {
                        Text(dotCase(FreeUpText.actionLabel(FreeUpAction.DRIVES)))
                    }
                }
            }
            page.sections.forEachIndexed { s, section ->
                item(key = "s:$s") {
                    Column(Modifier.padding(horizontal = Spacing.xs), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        // One drive needs no heading; several do, each with only what is known of it.
                        if (page.sections.size > 1) {
                            Text(section.title, style = MaterialTheme.typography.titleMedium)
                            Text(section.line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(section.onlyCopy, style = MaterialTheme.typography.bodyMedium)
                        Text(section.howToGetBack, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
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
                        Column(Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).padding(horizontal = Spacing.xs), verticalArrangement = Arrangement.Center) {
                            Text(row.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                            Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** The free room on this phone's own storage, read after the last move (what is true, not what was asked for). */
private fun freeBytes(): Long? = runCatching { StatFs(Environment.getDataDirectory().path).availableBytes }.getOrNull()
