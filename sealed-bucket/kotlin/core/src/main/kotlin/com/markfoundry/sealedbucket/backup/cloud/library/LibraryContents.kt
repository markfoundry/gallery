package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.ContentIds
import com.markfoundry.sealedbucket.backup.cloud.ContentSource
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.DeletedRead
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import kotlinx.coroutines.runBlocking

/**
 * What a backup run reads of the bucket to skip files it holds already (docs/CLOUD_BACKUP.md 13.14): the cloud library's [LibraryIndex] over a
 * read-only session of the run's own ([reader]), so the segments the library saved are not asked for again and only new ones are fetched. Only a list
 * read now ([LibraryIndex.Visit.Done]) is used: offline, on mobile data, a bucket that did not answer or refused, or a Stop, and the run uploads as
 * before. The session is closed once it is read, its keys wiped.
 */
@SealedBucketInternal
class LibraryContents(private val reader: CloudReader, private val index: LibraryIndex, private val log: CoreLog = CoreLog.None) : ContentSource {
    /** Whether the one visit of this session read the list now; null before it was made. */
    private var visited: Boolean? = null

    /** The list is read once a session. [metered]: the run's own read of what was deleted may use the link the run itself is on. */
    private fun visit(metered: Boolean): Boolean = visited ?: try {
        val v = runBlocking { index.visit(allowMetered = metered) }
        if (v !is LibraryIndex.Visit.Done) log.i(TAG, "visit: no list now, ${v.javaClass.simpleName}")
        v is LibraryIndex.Visit.Done
    } catch (e: Exception) {
        log.w(TAG, "visit: the list could not be read, ${e.javaClass.simpleName}")
        false
    }.also { visited = it }

    override fun read(): ContentIds? = try {
        // Copies are looked for only off mobile data, as before: on it the run uploads what it was given.
        val gate = reader.gate(allowMetered = false)
        if (gate != null) log.i(TAG, "read: no list now, $gate")
        if (gate == null && visit(metered = false)) runBlocking { index.contents() } else null
    } catch (e: Exception) {
        log.w(TAG, "read: the list could not be read, ${e.javaClass.simpleName}")
        null
    } finally {
        reader.close()
    }

    override fun deleted(asked: Set<String>): DeletedRead? = try {
        // Only a list read to its end with every segment opened: a listing that was cut, or a segment that was not kept or does not open, may hold a
        // deletion, and its name would count as looked at. Null sends the run to the bucket's own whole read, or ends it when that cannot be had.
        val whole = visit(metered = true) && index.readWhole() == true
        if (!whole) log.i(TAG, "deleted: the saved list is not whole, not used")
        val deleted = if (whole) index.deleted() else null
        val segments = index.segmentNames()
        if (deleted == null || segments == null) {
            null
        } else {
            val live = HashMap<String, Long>()
            for (id in asked) if (id !in deleted) runBlocking { index.entry(id) }?.let { live[id] = it.atMs }
            DeletedRead(deleted.mapValues { it.value.atMs }, live, segments, raises = deleted.isNotEmpty() || index.format2Lines())
        }
    } catch (e: Exception) {
        log.w(TAG, "deleted: the list could not be read, ${e.javaClass.simpleName}")
        null
    }

    override fun fetchedBytes(): Long = index.fetchedBytes()

    override fun close() = reader.close()

    private companion object {
        const val TAG = "LibraryContents"
    }
}
