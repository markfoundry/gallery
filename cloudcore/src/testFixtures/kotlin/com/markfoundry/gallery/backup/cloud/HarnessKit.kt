package com.markfoundry.gallery.backup.cloud

/**
 * What a host app's debug harnesses read of the format that is not its API. Test fixtures, so only a debug build holds them, never a
 * release, and the format's internals stay internal.
 */
object HarnessKit {
    /** The key of one object from the master key and the salt of its header ([CloudFormat.objectKey]). The caller wipes it. */
    fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray = CloudFormat.objectKey(ikm, kind, id, salt)
}
