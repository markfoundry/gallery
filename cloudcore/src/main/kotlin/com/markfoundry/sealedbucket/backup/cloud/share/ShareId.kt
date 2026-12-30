package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys

/**
 * The name of one share: 16 random bytes, kept in the bucket as `s/<32 lower-case hex>` (docs/WEB_SHARING.md section 3). Not a secret (the share service
 * and the provider see it), but it is an id, so [toString] never prints it.
 */
class ShareId private constructor(private val raw: ByteArray) {
    val hex: String = CloudKeys.hex(raw)

    /** The manifest's object name, relative to the folder prefix. */
    val objectName: String get() = PREFIX + hex

    /** What the name binds in the manifest's key and its authentication: the 16 bytes, then 16 zero bytes (a segment's rule, CLOUD_BACKUP.md section 2). */
    internal fun id32(): ByteArray = CloudIndex.segmentId(raw)

    override fun equals(other: Any?): Boolean = other is ShareId && other.hex == hex

    override fun hashCode(): Int = hex.hashCode()

    override fun toString(): String = "ShareId(hidden)"

    companion object {
        const val BYTES = 16
        const val PREFIX = "s/"

        fun random(rng: (Int) -> ByteArray): ShareId = ShareId(rng(BYTES).also { require(it.size == BYTES) }.copyOf())

        /** Exactly 32 lower-case hex characters, or null. */
        fun parse(hex: String): ShareId? = if (hex.length == 2 * BYTES) CloudKeys.fromHex(hex)?.let(::ShareId) else null
    }
}
