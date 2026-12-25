package com.markfoundry.gallery.ui.drives

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How long the library has to be quiet before the card counts again. */
private const val SETTLE_MS = 400L

/** What the Library card says: the drives line and the backup's two lines. */
data class DrivesSummary(val drives: Int, val backup: String)

/**
 * The Library tab's drives and backup card, kept current: the not-backed-up count is worked out off the main thread
 * from the library and the backup's own ledger, again when the library, the choices or a run change.
 */
@Composable
fun rememberDrivesSummary(items: List<MediaItem>?): DrivesSummary {
    val context = LocalContext.current
    // Both files are read off the main thread the first time (rememberOpenedStore).
    val grants = rememberOpenedStore(DriveStores::grants).valueOr(DriveGrants())
    val config = rememberOpenedStore(BackupStores::config).valueOr(BackupConfig())
    val work by remember(context) { BackupScheduler.state(context) }.collectAsStateWithLifecycle(BackupWorkState())
    val line by produceState(BackupStatus.NOT_SET_UP, items, config, work.active) {
        value = when {
            !config.hasDestination -> BackupStatus.NOT_SET_UP
            work.active -> "Backing up now"
            items == null -> value
            else -> {
                // The library changes in bursts: count what is not backed up once it has settled, not at every change.
                delay(SETTLE_MS)
                withContext(Dispatchers.IO) { BackupStatus.cardLine(BackupStatus.read(context, config, items)) }
            }
        }
    }
    return DrivesSummary(grants.grants.size, line)
}

/** Library > "Drives and folders" and "Back up photos": two rows of one group, below the albums. */
@Composable
fun DrivesLibraryCard(summary: DrivesSummary, onOpenDrives: () -> Unit, onOpenBackup: () -> Unit, modifier: Modifier = Modifier) {
    val chevron: @Composable () -> Unit = {
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        SegmentedListItem(
            headline = "Drives and folders",
            supporting = DriveText.added(summary.drives),
            shape = segmentShape(0, 2),
            icon = Icons.Outlined.Usb,
            onClick = onOpenDrives,
            trailing = chevron,
        )
        SegmentedListItem(
            headline = "Back up photos",
            supporting = summary.backup,
            shape = segmentShape(1, 2),
            icon = Icons.Outlined.Backup,
            onClick = onOpenBackup,
            trailing = chevron,
        )
    }
}

