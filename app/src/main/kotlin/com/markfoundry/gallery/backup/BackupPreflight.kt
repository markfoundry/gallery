package com.markfoundry.gallery.backup

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.File

/**
 * What a run, the page's count and the automatic start all use to decide which files a backup may take, so they never
 * disagree. Nothing is read from the drive.
 */
object BackupPreflight {
    /**
     * The files to back up, or null while an import into the Vault is unfinished ([VaultImportHold]): its originals are
     * still in the library, and a copy of them would not be protected.
     */
    fun sources(config: BackupConfig, items: List<MediaItem>, vaultDir: File): List<BackupSource>? =
        if (VaultImportHold.isOpen(vaultDir)) null else BackupSelection.sources(items, config.albums, insideFolder = config.folderOnThisPhone)
}
