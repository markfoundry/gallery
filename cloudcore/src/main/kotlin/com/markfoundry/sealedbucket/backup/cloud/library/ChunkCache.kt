package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.File

/**
 * `cache/cloud-open`: the one place a decrypted original may touch the disk, a photo too big to open in memory (design sections 3.3 and 4,
 * docs/CLOUD_BACKUP.md section 13.9), each in a folder of its own, `cache/cloud-open/<random>/`, deleted when its result is closed. A video's
 * decrypted chunks are in memory only ([CloudOriginals]); what is kept to open again is sealed ([SealedStore]). [sweepOnce] deletes what a killed
 * process left (app start, and before a process's first folder in any case); [sweep] deletes every such folder (Stop using).
 */
@SealedBucketInternal
object ChunkCache {
    /** The folder under the app's cache that holds what is open now. */
    const val DIR = "cloud-open"

    /** Free space that is never used for it. */
    const val RESERVE_BYTES = 1L shl 30

    private val swept = HashSet<String>()

    /** A new folder of its own under [root], with a random name. The first one of a process clears what a killed process left in [root]. */
    fun newFolder(root: File): File = synchronized(swept) {
        sweepOnce(root)
        File(root, CloudKeys.hex(com.markfoundry.sealedbucket.backup.cloud.Rng.bytes(16)))
    }

    /**
     * App start: every folder a killed process left in [root] is deleted. Once per process, and never after its first folder (that one
     * waits for it), so it may run on a thread of its own at start without deleting what was opened since.
     */
    fun sweepOnce(root: File) = synchronized(swept) { if (swept.add(root.absolutePath)) sweep(root) }

    /** Every folder of what was open (Stop using; [sweepOnce] at app start). */
    fun sweep(root: File) {
        root.deleteRecursively()
    }
}
