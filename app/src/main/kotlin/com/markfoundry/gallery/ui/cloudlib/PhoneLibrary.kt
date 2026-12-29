package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.MediaStoreReader
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.LibraryHost
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.library.LibraryIndex
import com.markfoundry.gallery.backup.cloud.library.LibraryParts
import com.markfoundry.gallery.backup.cloud.library.LibraryRestoreList
import com.markfoundry.gallery.backup.cloud.library.SegmentCache
import com.markfoundry.gallery.backup.cloud.restore.AndroidRestorePhone
import com.markfoundry.gallery.backup.cloud.restore.RestoreList
import com.markfoundry.gallery.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.log.AppLog
import java.io.File

/**
 * The restore run's list (`RestoreWiring.list`, set at app start): the library's index over the run's own session and the saved list of its
 * destination (`no_backup/cloud-library`, measured against that folder's own free space), read on mobile data only when this restore allowed it.
 * Reads the queue file: the run's thread.
 */
fun workerRestoreList(context: Context, reader: CloudReader): RestoreList {
    val allowMetered = RestoreQueueFile(RestoreScheduler.queueFile(context), reader.stamp).load()?.allowMetered == true
    val dir = context.applicationContext.noBackupFilesDir
    val segments = SegmentCache(File(dir, SegmentCache.ROOT), reader.stamp, AppLog) { dir.usableSpace }
    return LibraryRestoreList(LibraryIndex(reader, segments, log = AppLog), allowMetered)
}

/**
 * What a visit of the cloud library needs of this phone: the network now, its media library, the backup ledger (asked for at its first question: a
 * screen makes its visit on the main thread), a file's address, the private folders (the one store of the process, so a mark made on one screen is
 * the library's at once) and the saved copies' cap.
 */
fun phoneLibraryHost(context: Context): LibraryHost {
    val app = context.applicationContext
    val folders by lazy { PrivateFoldersStore.of(app) }
    return LibraryHost(
        link = { DeviceLink.now(app) },
        phone = { AndroidRestorePhone(app) },
        ledger = BackupStores.ledgerOnUse(app),
        uriOf = { MediaStoreReader.uriOf(it).toString() },
        privateFolder = { folders.flow.value.isMarked(it) },
        savedCap = CloudCaches.cap(app),
    )
}

/** The phone's own parts of a visit: the package's (`Repository.libraryParts`) over the saved choices and secrets, this phone's caches and [phoneLibraryHost]. */
fun phoneLibraryParts(context: Context): LibraryParts = CloudSession.phoneRepository(context).libraryParts(phoneLibraryHost(context))
