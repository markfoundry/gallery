package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.IOException

/** The bucket's list as a run reads it: names and folders come only from here, never from the queue. Held back: the package makes it with each session. */
@SealedBucketInternal
fun interface RestoreList {
    /**
     * The entry of [id], or null **only when the complete list does not name it** (the item then fails as missing and its hidden row goes). A list
     * that cannot be read whole now must throw [IOException]: nothing is decided, and the run pauses.
     */
    @Throws(IOException::class)
    fun entry(id: String): CloudEntry?

    /**
     * Asked only after [entry] answered null: the complete list does not name [id] because it was deleted from the backup on purpose (a tombstone
     * decides it, spec/CLOUD_DELETE.md section 9), not because it is lost.
     */
    fun deleted(id: String): Boolean = false
}
