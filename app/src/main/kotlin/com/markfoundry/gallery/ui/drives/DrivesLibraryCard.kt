package com.markfoundry.gallery.ui.drives

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStatus
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.BackupWorkState
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.drive.DriveGrants
import com.markfoundry.gallery.data.drive.DriveStores
import com.markfoundry.gallery.domain.BackupConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How long the library has to be quiet before the card counts again. */
private const val SETTLE_MS = 400L

/** What the two Utilities tool cards say under "Drives" and "Back up". */
data class DrivesSummary(val drives: String, val backup: String)

/**
 * The Utilities tab's Drives and Back up tool cards, kept current: the not-backed-up count is worked out off the main
 * thread from the library and the backup's own ledger, again when the library, the choices or a run change.
 */
@Composable
fun rememberDrivesSummary(items: List<MediaItem>?): DrivesSummary {
    val context = LocalContext.current
    // Both files are read off the main thread the first time (rememberOpenedStore).
    val grants = rememberOpenedStore(DriveStores::grants).valueOr(DriveGrants())
    val config = rememberOpenedStore(BackupStores::config).valueOr(BackupConfig())
    val work by remember(context) { BackupScheduler.state(context) }.collectAsStateWithLifecycle(BackupWorkState())
    val line by produceState(BackupStatus.TOOL_NOT_SET_UP, items, config, work.active) {
        value = when {
            !config.hasDestination -> BackupStatus.TOOL_NOT_SET_UP
            work.active -> BackupStatus.TOOL_RUNNING
            items == null -> value
            else -> {
                // The library changes in bursts: count what is not backed up once it has settled, not at every change.
                delay(SETTLE_MS)
                withContext(Dispatchers.IO) { BackupStatus.read(context, config, items)?.let { BackupStatus.toolLine(it) } ?: value }
            }
        }
    }
    return DrivesSummary(DriveText.toolLine(grants.grants.size), line)
}
