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
