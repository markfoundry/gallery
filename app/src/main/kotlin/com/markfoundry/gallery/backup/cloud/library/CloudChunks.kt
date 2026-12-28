package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudCryptoException
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.RangedAnswer
import com.markfoundry.gallery.backup.cloud.S3Error
import com.markfoundry.gallery.backup.cloud.Utf8
import com.markfoundry.gallery.backup.cloud.contentRangeIs
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/** Bytes `[from, toInclusive]` of one object, as one ranged GET answered them ([BucketReads.getRanged], or a test's own maker). */
fun interface RangeFetch {
    @Throws(IOException::class)
    fun fetch(from: Long, toInclusive: Long): RangedAnswer
}

/** A ranged read or an object that must not be read: [why] is [OpenWhy.DAMAGED], [OpenWhy.BAD_ANSWERS] or [OpenWhy.NO_ROOM] (the phone could not keep it). Never a guess at what was meant. */
class ChunkRefused(val why: OpenWhy, message: String) : IOException(message)

/** An original as its own authenticated block describes it: what [CloudChunks.window] needs to open its chunks. */
class ChunkedObject internal constructor(
    val idHex: String,
    internal val id: ByteArray,
    internal val header: ByteArray,
    internal val salt: ByteArray,
    /** The content length, from the block (authenticated, and equal to the list's). */
    val size: Long,
    /** The block's own entry (a cut name and folder, no hash). */
    val block: CloudEntry,
) {
    val objectLength: Long = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, size)
    val chunkCount: Long = CloudFormat.chunkCount(size, CloudChunks.CHUNK)

    /** The content bytes chunk [index] holds. */
    fun plainOf(index: Long): Int = if (size == 0L) 0 else minOf(CloudChunks.CHUNK.toLong(), size - index * CloudChunks.CHUNK).toInt()
}

/**
 * The one windowed reader of originals, for opening and for restore (design section 3.3, docs/CLOUD_BACKUP.md section 4): the 2088-byte head once per
 * item, then **windows of whole chunks**, one ranged GET each, every chunk opened with **its own counter** and the **last flag of chunk n - 1 only**.
 * Every answer must be a `206` whose `Content-Range` says **exactly** the range asked and the object's length, with **exactly** that many bytes: a `200`
 * (a server that ignored `Range`), another range or a short body is [OpenWhy.BAD_ANSWERS] and is never read; a length other than the list's is
 * [OpenWhy.DAMAGED]. Memory: one window and one chunk.
 */
object CloudChunks {
    const val CHUNK = 1 shl 20

    /** The header and the metadata block: 2088 bytes. */
    val HEAD: Int = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)

    /** Chunks per window for a photo or a restore (8 MiB) and for a video (4 MiB). */
    const val PHOTO_WINDOW = 8
    const val VIDEO_WINDOW = 4

    /**
     * The head of `o/<[idHex]>`, whose list entry says [listedSize]: one ranged read of the first [HEAD] bytes, whose total must be the length that size
     * makes; the block must open under this phone's key, name this id, and say this size.
     */
    fun head(reader: CloudReader, idHex: String, listedSize: Long, fetch: RangeFetch): ChunkedObject {
        val id = CloudKeys.fromHex(idHex)?.takeIf { it.size == CloudFormat.ID_BYTES && idHex.length == 2 * CloudFormat.ID_BYTES } ?: throw ChunkRefused(OpenWhy.DAMAGED, "not an id")
        if (listedSize < 0) throw ChunkRefused(OpenWhy.DAMAGED, "no size")
        val total = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, listedSize)
        val answer = ask(fetch, 0, HEAD - 1L)
        check(answer, 0, HEAD - 1L, total)
        val header = answer.bytes.copyOf(CloudFormat.HEADER)
        try {
            val salt = CloudFormat.parseHeader(header, CloudFormat.KIND_ORIGINAL)
            val json = reader.withMaster { CloudFormat.openMeta(it, id, answer.bytes) }
            val block = Utf8.strict(json)?.let(CloudEntry::fromJson) ?: throw ChunkRefused(OpenWhy.DAMAGED, "the block is not an entry")
            if (block.id != idHex) throw ChunkRefused(OpenWhy.DAMAGED, "the block is another object's")
            if (block.size != listedSize) throw ChunkRefused(OpenWhy.DAMAGED, "the block says another size")
            return ChunkedObject(idHex, id, header, salt, block.size, block)
        } catch (e: CloudCryptoException) {
            throw ChunkRefused(OpenWhy.DAMAGED, "the head does not open")
        }
    }

    /**
     * Chunks [first] to `first + count - 1` (cut at the last chunk) of [obj], in one ranged GET; each is opened and handed to [sink] in order as
     * (index, a buffer of the plain bytes, how many). [sink] copies what it keeps: the buffer is reused and zeroed after. A chunk that does not open
     * ends the window there ([OpenWhy.DAMAGED]); the chunks before it were handed over.
     */
    fun window(reader: CloudReader, obj: ChunkedObject, first: Long, count: Int, fetch: RangeFetch, sink: (index: Long, plain: ByteArray, length: Int) -> Unit) {
        require(first in 0 until obj.chunkCount && count >= 1) { "no such chunks" }
        val kind = CloudFormat.KIND_ORIGINAL
        val last = minOf(obj.chunkCount - 1, first + count - 1)
        val from = CloudFormat.chunkStart(kind, first)
        val to = minOf(obj.objectLength, CloudFormat.chunkStart(kind, last) + CHUNK + CloudFormat.TAG) - 1
        val answer = ask(fetch, from, to)
        check(answer, from, to, obj.objectLength)
        val key = reader.withKeys { it.objectKey(kind, obj.id, obj.salt) }
        val aad = CloudFormat.aad(obj.header, obj.id)
        val plain = ByteArray(CHUNK)
        try {
            for (i in first..last) {
                val start = CloudFormat.chunkStart(kind, i)
                val at = (start - from).toInt()
                val size = (minOf(obj.objectLength, start + CHUNK + CloudFormat.TAG) - start).toInt()
                val n = try {
                    CloudFormat.gcm(Cipher.DECRYPT_MODE, key, CloudFormat.nonce(i, i == obj.chunkCount - 1), aad).doFinal(answer.bytes, at, size, plain, 0)
                } catch (e: GeneralSecurityException) {
                    throw ChunkRefused(OpenWhy.DAMAGED, "a chunk does not open")
                }
                sink(i, plain, n)
            }
        } finally {
            key.fill(0)
            plain.fill(0)
        }
    }

    /**
     * An answer that may be read: a `206`, a `Content-Range` of exactly `[from, to]` of [total], and exactly that many bytes. The same range of another
     * total is an object of another length than the list says (damage); anything else is an answer that cannot be used.
     */
    private fun check(answer: RangedAnswer, from: Long, to: Long, total: Long) {
        if (answer.status != 206) throw ChunkRefused(OpenWhy.BAD_ANSWERS, "not a 206")
        val range = answer.contentRange
        if (!contentRangeIs(range, from, to, total)) {
            // The object is another length than the list says (cut, or replaced): a server answers such a range clamped to what it holds, so the range
            // differs too. That is this object's damage, not a bucket that misreads ranges.
            val said = RANGE_TOTAL.matchEntire(range?.trim(' ') ?: "")?.groupValues?.get(1)?.toLongOrNull()
            if (said != null && said != total) throw ChunkRefused(OpenWhy.DAMAGED, "the object is another length")
            throw ChunkRefused(OpenWhy.BAD_ANSWERS, "another range")
        }
        if (answer.bytes.size.toLong() != to - from + 1) throw ChunkRefused(OpenWhy.BAD_ANSWERS, "another byte count")
    }

    /** One ranged read: a 416 (nothing of the range is there) is an object shorter than the list says; a body longer than asked is refused unread. */
    private fun ask(fetch: RangeFetch, from: Long, to: Long): RangedAnswer = try {
        fetch.fetch(from, to)
    } catch (e: S3Error) {
        when {
            e.status == 416 -> throw ChunkRefused(OpenWhy.DAMAGED, "the object is shorter")
            e.code == TOO_LARGE -> throw ChunkRefused(OpenWhy.BAD_ANSWERS, "more bytes than asked")
            else -> throw e
        }
    }

    /** A `Content-Range` with a numeric total (the spellings [contentRangeIs] knows, any numbers): only to tell another length from another range. */
    private val RANGE_TOTAL = Regex("""(?i)bytes +[0-9]+-[0-9]+/([0-9]+)""")
    private const val TOO_LARGE = "TooLarge"
}
