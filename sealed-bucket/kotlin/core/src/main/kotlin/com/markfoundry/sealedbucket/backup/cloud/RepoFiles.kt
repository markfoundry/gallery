package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.library.ChunkCache
import com.markfoundry.sealedbucket.backup.cloud.library.SealedStore
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbStore
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueLog
import com.markfoundry.sealedbucket.backup.cloud.share.ShareList
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSiteStore

/**
 * The names of what one destination keeps on the device, in one list. A phone that holds them finds them again by name only: a renamed one is a
 * key that is gone, a journal never uploaded or a queue lost, without a word. Names the package already had stay where they were.
 */
internal object RepoFiles {
    // In Host.keep.
    const val SECRETS = "cloud-secrets.bin"
    const val JOURNAL = "cloud-index.journal"
    const val STATE = "cloud-state.json"

    // The removal writer's two files are **one pair for each place** (`cloud-removals-<place>.json`, `cloud-removed-<place>.json`): a request that
    // waits, a put back above all, is never written over or lost because another place was used meanwhile, and a Forget takes its own place's only.
    private const val REMOVALS = "cloud-removals"
    private const val REMOVED = "cloud-removed"

    /** The queue of requests of the place [targetId] (`RemovalQueue`). */
    fun removalQueue(targetId: String) = "$REMOVALS-${placeTag(targetId)}.json"

    /** The purge's and the put backs' records of the place [targetId] (`RemovalState`). */
    fun removalRecords(targetId: String) = "$REMOVED-${placeTag(targetId)}.json"

    /** A removal file of any place, or one of the names a build before the files were kept for each place used: what a Forget with no place known takes. */
    fun isRemovalFile(name: String): Boolean = Regex("""($REMOVALS|$REMOVED)(-[0-9a-f]{16})?\.json(\.tmp)?""").matches(name)

    /** A place in a file name: the first 16 hex characters of the SHA-256 of its target id (no key is needed to find a place's files again). */
    private fun placeTag(targetId: String): String =
        CloudKeys.hex(java.security.MessageDigest.getInstance("SHA-256").digest(targetId.toByteArray(Charsets.UTF_8))).take(16)
    const val LIBRARY = SegmentCache.ROOT
    const val RESTORE_QUEUE = RestoreQueueFile.FILE_NAME

    /** The steps of a going restore, beside its queue and removed with it ([RestoreQueueFile.delete]). */
    const val RESTORE_STEPS = RestoreQueueFile.FILE_NAME + RestoreQueueLog.SUFFIX
    const val SHARES = ShareList.FILE
    const val SHARE_SITE = ShareSiteStore.FILE

    // In Host.cache.
    const val THUMBS = ThumbStore.DIR
    const val OPEN = ChunkCache.DIR
    const val MEDIA = SealedStore.DIR

    /** The alias of the phone's device key behind [Host.wrap], which sealed [SECRETS] and [SHARE_SITE]. */
    const val DEVICE_KEY = "photos_cloud_device"
}
