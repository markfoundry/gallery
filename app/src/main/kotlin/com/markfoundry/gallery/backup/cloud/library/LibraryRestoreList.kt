package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.restore.RestoreList
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking

/**
 * The restore's list (`RestoreWiring.list`): the bucket's index read once per run over the run's own read-only session (the cloud library's
 * [LibraryIndex], its saved sealed copies shared with the screen), so a run names files only from the bucket's own list, never from the queue.
 *
 * [entry] answers null **only when a list read whole now does not name the id** (the item then fails as missing). When the list cannot be read
 * whole (a part that does not open, a gap, the bucket did not answer and only the saved list is there) an id it does not name throws: nothing is
 * decided, and the run pauses. An id the list names whose saved part cannot be read now ("Clear saved copies" while the run goes) throws too
 * ([LibraryIndex.entryOrThrow]). A refusal throws; a closed session throws [InterruptedIOException] (the run's stop). Blocking: the run's thread.
 */
class LibraryRestoreList(
    private val index: LibraryIndex,
    /** Mobile data was allowed for this restore (the queue's own flag): the list may be read on it then, as the files are. */
    private val allowMetered: Boolean,
) : RestoreList {
    /** Null until read; then whether the list was read whole. */
    private var whole: Boolean? = null

    @Synchronized
    override fun entry(id: String): CloudEntry? {
        val complete = whole ?: read().also { whole = it }
        return runBlocking { index.entryOrThrow(id) } ?: if (complete) null else throw IOException("the list of the bucket cannot be read whole now")
    }

    private fun read(): Boolean = when (val v = runBlocking { index.visit(allowMetered) }) {
        is LibraryIndex.Visit.Done -> v.health.complete
        // What is saved still names files truly (its parts are sealed with this key); only an id it does not name proves nothing.
        is LibraryIndex.Visit.Unreachable -> v.saved?.let { false } ?: throw IOException("the bucket did not answer")
        is LibraryIndex.Visit.Offline -> v.saved?.let { false } ?: throw IOException("no network")
        is LibraryIndex.Visit.NeedsMetered -> v.saved?.let { false } ?: throw IOException("mobile data was not allowed for this restore")
        is LibraryIndex.Visit.Refused -> throw IOException("the bucket refuses: ${v.why}")
        LibraryIndex.Visit.Closed -> throw InterruptedIOException("the session is closed")
    }
}
