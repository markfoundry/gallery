package com.markfoundry.gallery.backup.cloud

import org.json.JSONObject

/**
 * What tests outside this module read of the format that stays internal: the raw bytes of a code (to see them wiped), a header made
 * from a fixed salt, the keys of one object, and the strict readers of an index line, a segment header and the marker. Test fixtures,
 * so a release never holds them.
 */
object CoreKit {
    /** The raw bytes behind [code]: tests check they are in use during a run and zeroed after it. */
    fun codeBytes(code: CloudCode): ByteArray = code.secret

    /** [CloudFormat.withSalt]: a header and its key from a salt the test chooses. */
    fun withSalt(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): CloudFormat.Fresh = CloudFormat.withSalt(ikm, kind, id, salt)

    /** [CloudFormat.objectKey]: the key of one object's content. */
    fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray = CloudFormat.objectKey(ikm, kind, id, salt)

    /** [CloudFormat.metaKey]: the key of one object's metadata block. */
    fun metaKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray = CloudFormat.metaKey(ikm, kind, id, salt)

    /** [CloudRanged.read]: bytes [start] to [endInclusive] of an original, read through [fetch]. */
    fun readRanged(keys: CloudKeys, id: ByteArray, headAndMeta: ByteArray, start: Long, endInclusive: Long, fetch: (Long, Long) -> RangedAnswer): ByteArray =
        CloudRanged.read(keys, id, headAndMeta, start, endInclusive, fetch)

    /** [CloudEntry.entryOf]: one index line read strictly. */
    fun entryOf(o: JSONObject): CloudEntry.Companion.Line = CloudEntry.entryOf(o)

    /** [CloudEntry.header]: a segment's number and the numbers it replaces, from its parsed first line. */
    fun segmentHeader(head: JSONObject): Pair<Int, List<Int>>? = CloudEntry.header(head)

    /** [CloudEntry.dropCodePoints]: [text] without its last [n] code points. */
    fun dropCodePoints(text: String, n: Int): String = CloudEntry.dropCodePoints(text, n)

    /** [CloudRepo.repoOf]: `repo.json` read strictly. */
    fun repoOf(o: JSONObject): CloudRepo.Repo? = CloudRepo.repoOf(o)

    /** The format's own SHA-256 in hex. */
    fun sha256Hex(data: ByteArray, off: Int = 0, len: Int = data.size): String = com.markfoundry.gallery.backup.cloud.sha256Hex(data, off, len)
}
