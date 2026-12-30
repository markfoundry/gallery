package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.library.BucketReads

/**
 * What tests outside this module read of the share code that stays internal: a manifest opened with its link's `S`, the header reads and
 * the item keys made from them, a share id as the 32 bytes the format names it by, and a failed registration as the creator throws it.
 * Test fixtures, so a release never holds them.
 */
object ShareCoreKit {
    /** [ShareSeal.open]: the plaintext of the manifest [bytes] of the share [id], opened with its `S`. */
    fun openManifest(s: ByteArray, id: ShareId, bytes: ByteArray): ByteArray = ShareSeal.open(s, id, bytes)

    /** [ShareHeaders.read]: what the headers of [items] said, by id. */
    fun readHeaders(reads: BucketReads, items: List<CloudEntry>, done: (Int) -> Unit = {}, stop: () -> Boolean): Map<String, ItemHeaders> =
        ShareHeaders.read(reads, items, done, stop)

    /** [ShareHeaders.keys]: `K_o` and `K_t` of the object [id] from its headers' salts. */
    fun itemKeys(keys: CloudKeys, id: ByteArray, salts: ItemHeaders.Salts): ItemKeys = ShareHeaders.keys(keys, id, salts)

    /** [ShareHeaders.LANES]: how many header reads run at once. */
    const val LANES = ShareHeaders.LANES

    /** [ShareId.id32]: the id as the 32 bytes a kind 5 object is named by. */
    fun id32(id: ShareId): ByteArray = id.id32()

    /** A [ShareRegistrationFailed] as the creator throws it: only the creator makes one. */
    fun registrationFailed(id: ShareId, cause: Throwable, salts: Map<String, ItemHeaders.Salts> = emptyMap(), stamp: String? = null): ShareRegistrationFailed =
        ShareRegistrationFailed(id, cause, salts, stamp)

    /** The header salts [failed] kept for its fallback. */
    fun saltsOf(failed: ShareRegistrationFailed): Map<String, ItemHeaders.Salts> = failed.salts
}
