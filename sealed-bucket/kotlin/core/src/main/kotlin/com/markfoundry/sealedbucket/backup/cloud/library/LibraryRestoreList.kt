package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudUnavailable
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreList
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking

/**
 * The restore's list (made with each run's session by `Repository.restore`): the bucket's index read once per run over the run's own read-only session (the cloud library's
 * [LibraryIndex], its saved sealed copies shared with the screen), so a run names files only from the bucket's own list, never from the queue.
 *
 * [entry] answers null **only when a list read whole now does not name the id** (the item then fails as missing). When the list cannot be read
 * whole (a part that does not open, a gap, the bucket did not answer and only the saved list is there) an id it does not name throws: nothing is
 * decided, and the run pauses. An id the list names whose saved part cannot be read now ("Clear saved copies" while the run goes) throws too
 * ([LibraryIndex.entryOrThrow]). A refusal throws [CloudUnavailable] with its reason (the run stops with those words), a list that cannot be had
 * for the network ([ListUnreachable]: none, mobile data not allowed, the bucket did not answer) pauses the run for the network; a closed session
 * throws [InterruptedIOException] (the run's stop). Blocking: the run's thread.
 */
@SealedBucketInternal
class LibraryRestoreList(
    private val index: LibraryIndex,
    /** Mobile data was allowed for this restore (the queue's own flag): the list may be read on it then, as the files are. */
    private val allowMetered: Boolean,
) : RestoreList {
    /** Null until read; then how it was read. */
    private var read: Read? = null

    /** The list was read whole, or not; [network]: not whole because only the saved list could be had now, and why. */
    private class Read(val whole: Boolean, val network: OpenWhy? = null)

    @Synchronized
    override fun entry(id: String): CloudEntry? {
        val r = read ?: read().also { read = it }
        return runBlocking { index.entryOrThrow(id) } ?: when {
            r.whole -> null
            r.network != null -> throw ListUnreachable(r.network)
            else -> throw IOException("the list of the bucket cannot be read whole now")
        }
    }

    private fun read(): Read = when (val v = runBlocking { index.visit(allowMetered) }) {
        is LibraryIndex.Visit.Done -> Read(v.health.complete)
        // What is saved still names files truly (its parts are sealed with this key); only an id it does not name proves nothing.
        is LibraryIndex.Visit.Unreachable -> v.saved?.let { Read(false, OpenWhy.UNREACHABLE) } ?: throw ListUnreachable(OpenWhy.UNREACHABLE)
        is LibraryIndex.Visit.Offline -> v.saved?.let { Read(false, OpenWhy.OFFLINE) } ?: throw ListUnreachable(OpenWhy.OFFLINE)
        is LibraryIndex.Visit.NeedsMetered -> v.saved?.let { Read(false, OpenWhy.NEEDS_METERED) } ?: throw ListUnreachable(OpenWhy.NEEDS_METERED)
        is LibraryIndex.Visit.Refused -> throw CloudUnavailable(v.why)
        LibraryIndex.Visit.Closed -> throw InterruptedIOException("the session is closed")
    }
}

/** The bucket's list cannot be had now for the network ([why]: [OpenWhy.OFFLINE], [OpenWhy.NEEDS_METERED] or [OpenWhy.UNREACHABLE]): a restore pauses for the network. */
@SealedBucketInternal
class ListUnreachable(val why: OpenWhy) : IOException("the list of the bucket cannot be had now: $why")
