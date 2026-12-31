package com.markfoundry.sealedbucket.backup.cloud

/**
 * Where a run learns what the bucket holds by content (spec/DEDUP.md section 3): read once a run, before the first upload. [read] never throws: a list
 * that cannot be read now is null, and the run uploads as before. [close] lets go of what it holds (a session's keys); the target closes it with its own.
 */
/**
 * [deleted]: every id a tombstone decides, with that tombstone's time. [liveAt]: the ids asked about that are live, with the time of the entry shown.
 * [segments]: the names (32 hex characters) of the index segments this was read from, so a later look reads only the new ones.
 */
@SealedBucketInternal
class DeletedRead(
    val deleted: Map<String, Long>,
    val liveAt: Map<String, Long>,
    val segments: Set<String>,
    /** The list holds a line of format 2 or later, as far as this source can tell (a deletion, one that could not be read, a line of a later format). */
    val raises: Boolean = deleted.isNotEmpty(),
)

@SealedBucketInternal
interface ContentSource : AutoCloseable {
    fun read(): ContentIds?

    /** The bytes this source has asked the bucket for so far to read the list (a run on mobile data counts them against the day's limit). */
    fun fetchedBytes(): Long = 0

    /**
     * What the list, read now, says was deleted from the backup (spec/CLOUD_DELETE.md section 5.3), asked before [read] in a run that has files to
     * write. [asked] are ids whose entry time is wanted when they are live. Null when the list cannot be read through this source now: the run then
     * reads the index itself, and uploads nothing when that fails too. Never throws.
     */
    fun deleted(asked: Set<String>): DeletedRead? = null

    override fun close() {}
}
