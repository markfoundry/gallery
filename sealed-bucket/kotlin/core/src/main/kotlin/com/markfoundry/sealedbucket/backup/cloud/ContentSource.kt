package com.markfoundry.sealedbucket.backup.cloud

/**
 * Where a run learns what the bucket holds by content (spec/DEDUP.md section 3): read once a run, before the first upload. [read] never throws: a list
 * that cannot be read now is null, and the run uploads as before. [close] lets go of what it holds (a session's keys); the target closes it with its own.
 */
@SealedBucketInternal
interface ContentSource : AutoCloseable {
    fun read(): ContentIds?

    override fun close() {}
}
