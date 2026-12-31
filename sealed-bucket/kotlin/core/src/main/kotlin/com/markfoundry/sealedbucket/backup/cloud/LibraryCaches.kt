package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.library.ChunkCache
import com.markfoundry.sealedbucket.backup.cloud.library.CloudOriginals
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryOpen
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryParts
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.LocalCopies
import com.markfoundry.sealedbucket.backup.cloud.library.SavedCopies
import com.markfoundry.sealedbucket.backup.cloud.library.SealedStore
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.backup.cloud.library.SessionPhone
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbStore
import com.markfoundry.sealedbucket.backup.cloud.restore.ChunkBucket
import com.markfoundry.sealedbucket.backup.cloud.restore.LocalMatch
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import java.io.File
import java.io.InterruptedIOException
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where a destination's library keeps its caches on the device (design 3.2 and 3.3), and the free space they are measured against: the sealed
 * thumbnails in `cache/cloud-thumbs`, the sealed copies of originals opened in `cache/cloud-media` (docs/CLOUD_BACKUP.md 13.9), a big photo open now
 * in `cache/cloud-open`, the saved list in `keep/cloud-library`. A visit's [ThumbStore] and [CloudOriginals] are made here only, so both measure the
 * volume their files go to.
 */
internal class LibraryCaches(private val host: Host) {
    val thumbs = File(host.cache, RepoFiles.THUMBS)
    val open = File(host.cache, RepoFiles.OPEN)
    val media = File(host.cache, RepoFiles.MEDIA)

    /** The cache folder's free space now: the cache folder always exists (a folder under it may not yet, and would say 0). */
    val free: () -> Long = host.cache.let { dir -> { dir.usableSpace } }

    /** The library's saved list of [stamp]'s destination, measured against its own folder's free space. */
    fun segments(stamp: String): SegmentCache = SegmentCache(File(host.keep, RepoFiles.LIBRARY), stamp, host.log) { host.keep.usableSpace }

    /** What the saved copies of [stamp] hold now; copies kept under another key or place are not counted, and go now. */
    fun savedOf(stamp: String, cap: () -> Long): SavedCopies = SealedStore.savedOf(media, stamp, cap, free)

    fun sweepSaved(cap: () -> Long) = SealedStore.sweepAll(media, cap, free)

    /** What a killed process left open goes ([ChunkCache.sweepOnce]: once a process, never what is opened since), and every saved copy past its time. */
    fun sweepOpen(cap: () -> Long) {
        ChunkCache.sweepOnce(open)
        SealedStore.sweepAll(media, cap, free)
    }

    /** The saved thumbnail and the saved copy of each id of [stamp]'s destination go (deleted from the backup, their hold over). */
    fun forgetIds(stamp: String, ids: Set<String>, cap: () -> Long) {
        val copies = SealedStore.of(media, stamp, cap, free, log = host.log)
        for (id in ids) {
            if (CloudKeys.fromHex(id)?.size != CloudFormat.ID_BYTES || id.length != 2 * CloudFormat.ID_BYTES) continue
            File(File(thumbs, stamp), id).delete()
            copies.forget(id)
        }
    }

    fun clearSaved() = SealedStore.clearAll(media)

    /** A visit's Clear: the saved list ([RepoFiles.LIBRARY]) and the saved thumbnails go; the kept originals are [clearSaved]'s. */
    fun forgetSaved() {
        File(host.keep, RepoFiles.LIBRARY).deleteRecursively()
        ThumbStore.forget(thumbs)
    }

    /** Stop using, a new destination: every kept thumbnail, every saved copy and everything open goes (a store still open writes nothing back). */
    fun forget() {
        ThumbStore.forget(thumbs)
        SealedStore.forgetAll(media)
        ChunkCache.sweep(open)
    }

    /** A visit's parts: its sessions from [reader], the phone's library, ledger and rules from [library]. */
    fun parts(library: LibraryHost, reader: (CoroutineScope, () -> Link) -> Repository.Reader): LibraryParts = Parts(library, reader)

    private inner class Parts(private val library: LibraryHost, private val reader: (CoroutineScope, () -> Link) -> Repository.Reader) : LibraryParts {
        /** One look at the phone a session ([SessionPhone]): made at the first question, it holds the session only weakly (it goes with it). */
        private val phones = WeakHashMap<CloudReader, SessionPhone>()

        override fun open(scope: CoroutineScope): LibraryOpen = when (val made = reader(scope, library.link)) {
            is Repository.Reader.Ready -> LibraryOpen.Ready(made.reader, made.share)
            is Repository.Reader.Cannot -> LibraryOpen.Cannot(made.why)
        }

        override fun index(reader: CloudReader): LibraryIndex = LibraryIndex(reader, segments(reader.stamp), privateFolder = library.privateFolder, log = host.log)

        override fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore =
            ThumbStore(reader, thumbs, freeBytes = free, takenOf = takenOf, phone = phone(reader), log = host.log)

        /** A visit's originals: kept copies first, the phone's own file before both. The visit sweeps the copies (what expired, another key's). */
        override fun originals(reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals {
            val store = SealedStore.of(media, reader.stamp, library.savedCap, free, log = host.log)
            val stamp = reader.stamp
            background("cloud-media-visit") {
                SealedStore.dropOthers(media, stamp)
                store.sweep()
            }
            return CloudOriginals(reader, open, sizeOf, free, store = store, phone = phone(reader))
        }

        /**
         * The library's marks and Info ("already on this phone") over the same look at the phone as the session's thumbnails and originals: read again
         * once it is [SessionPhone.FRESH_MS] old, unless a read again is going on already; null when the phone, the ledger or the session cannot answer now.
         */
        override suspend fun match(reader: CloudReader): LocalMatch? = withContext(Dispatchers.IO) { session(reader).match() }

        override fun forgetSaved() = this@LibraryCaches.forgetSaved()

        override fun clearSavedCopies() = clearSaved()

        override fun shareList(keys: CloudKeys, stamp: String): ShareList = ShareList(File(host.keep, RepoFiles.SHARES), keys, stamp)

        private fun session(reader: CloudReader): SessionPhone = synchronized(phones) {
            phones.getOrPut(reader) {
                val targetId = reader.targetId
                val ref = WeakReference(reader)
                SessionPhone(
                    library.phone,
                    { library.ledger.records(targetId) },
                    { source -> ChunkBucket(ref.get() ?: throw InterruptedIOException("the session is over")).idOf(source) },
                    library.uriOf,
                    log = host.log,
                )
            }
        }

        private fun phone(reader: CloudReader): LocalCopies = session(reader).copies
    }

    private fun background(name: String, work: () -> Unit) {
        Thread(work, name).apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }
}
