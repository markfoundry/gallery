package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.cloud.library.ChunkedObject

/**
 * What a host app's debug harnesses read of the format that is not its API. Test fixtures, so only a debug build holds them, never a
 * release, and the format's internals stay internal.
 */
object HarnessKit {
    /** The key of one object from the master key and the salt of its header ([CloudFormat.objectKey]). The caller wipes it. */
    fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray = CloudFormat.objectKey(ikm, kind, id, salt)

    /** An original as its block describes it, for a harness that reads its own copy of a bucket ([ChunkedObject] is made by the library only). */
    fun chunkedObject(idHex: String, id: ByteArray, header: ByteArray, salt: ByteArray, size: Long, block: CloudEntry): ChunkedObject =
        ChunkedObject(idHex, id, header, salt, size, block)

    /** The parts of [obj] a harness needs to open its chunks itself: the id's bytes, its header and the header's salt. */
    fun idOf(obj: ChunkedObject): ByteArray = obj.id

    fun headerOf(obj: ChunkedObject): ByteArray = obj.header

    fun saltOf(obj: ChunkedObject): ByteArray = obj.salt
}
