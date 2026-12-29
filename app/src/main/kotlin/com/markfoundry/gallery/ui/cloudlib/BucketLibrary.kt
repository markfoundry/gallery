package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.ShareStores
import com.markfoundry.gallery.backup.cloud.share.ShareList
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.library.CloudOriginals
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.library.LibraryIndex
import com.markfoundry.gallery.backup.cloud.library.LibraryOpen
import com.markfoundry.gallery.backup.cloud.library.LibraryParts
import com.markfoundry.gallery.backup.cloud.library.LibraryRestoreList
import com.markfoundry.gallery.backup.cloud.library.SegmentCache
import com.markfoundry.gallery.backup.cloud.library.ThumbStore
import com.markfoundry.gallery.backup.cloud.restore.LocalMatch
import com.markfoundry.gallery.backup.cloud.restore.RestoreList
import com.markfoundry.gallery.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.log.AppLog
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The restore run's list (`RestoreWiring.list`, set at app start): the library's index over the run's own session and the saved list of its
 * destination, read on mobile data only when this restore allowed it. Reads the queue file: the run's thread.
 */
fun workerRestoreList(context: Context, reader: CloudReader): RestoreList {
    val allowMetered = RestoreQueueFile(RestoreScheduler.queueFile(context), reader.stamp).load()?.allowMetered == true
    return LibraryRestoreList(LibraryIndex(reader, PhoneLibraryParts.segments(context, reader.stamp), log = AppLog), allowMetered)
}

/** The phone's own parts of a visit: the saved choices and secrets, this phone's caches, its library and the backup ledger. */
class PhoneLibraryParts(context: Context) : LibraryParts {
    private val app = context.applicationContext

    override fun open(scope: CoroutineScope): LibraryOpen = when (val made = CloudSession.reader(app, scope) { DeviceLink.now(app) }) {
        is CloudSession.ReaderMade.Ready -> LibraryOpen.Ready(made.reader, made.share)
        is CloudSession.ReaderMade.Cannot -> LibraryOpen.Cannot(made.why)
    }

    override fun index(reader: CloudReader): LibraryIndex {
        val folders = PrivateFoldersStore.of(app)
        return LibraryIndex(reader, segments(app, reader.stamp), privateFolder = { folders.flow.value.isMarked(it) }, log = AppLog)
    }

    override fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore = CloudCaches.thumbs(app, reader, takenOf)

    override fun originals(reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals = CloudCaches.originals(app, reader, sizeOf)

    override suspend fun match(reader: CloudReader): LocalMatch? = withContext(Dispatchers.IO) { CloudCaches.localMatch(app, reader) }

    override fun forgetSaved() {
        File(app.noBackupFilesDir, SegmentCache.ROOT).deleteRecursively()
        ThumbStore.forget(CloudCaches.thumbsRoot(app))
    }

    override fun clearSavedCopies() = CloudCaches.clearSavedCopies(app)

    override fun shareList(keys: CloudKeys, stamp: String): ShareList = ShareList(ShareStores.listFile(app), keys, stamp)

    companion object {
        /** The library's saved list of [stamp]'s destination (`no_backup/cloud-library`), measured against that folder's own free space. */
        fun segments(context: Context, stamp: String): SegmentCache {
            val dir = context.applicationContext.noBackupFilesDir
            return SegmentCache(File(dir, SegmentCache.ROOT), stamp, AppLog) { dir.usableSpace }
        }
    }
}
