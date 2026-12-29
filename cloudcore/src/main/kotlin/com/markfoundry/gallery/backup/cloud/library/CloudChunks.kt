package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudCryptoException
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudWhy
import com.markfoundry.gallery.backup.cloud.RangedAnswer
import com.markfoundry.gallery.backup.cloud.S3Error
import com.markfoundry.gallery.backup.cloud.SealedBucketInternal
import com.markfoundry.gallery.backup.cloud.Utf8
import com.markfoundry.gallery.backup.cloud.contentRangeIs
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/** Bytes `[from, toInclusive]` of one object, as one ranged GET answered them ([BucketReads.getRanged], or a test's own maker). */
@SealedBucketInternal
fun interface RangeFetch {
    @Throws(IOException::class)
    fun fetch(from: Long, toInclusive: Long): RangedAnswer
}

/**
 * A ranged read or an object that must not be read: [why] is [OpenWhy.DAMAGED], [OpenWhy.BAD_ANSWERS] or [OpenWhy.NO_ROOM] (the phone could not keep
 * it), or a network rule or a refusal asked before a request ([OpenWhy.OFFLINE], [OpenWhy.NEEDS_METERED], [OpenWhy.REFUSED] with [refused]). Never a
 * guess at what was meant.
 */
@SealedBucketInternal
open class ChunkRefused(val why: OpenWhy, message: String, val refused: CloudWhy? = null) : IOException(message)

/**
 * A chunk fetched from the bucket does not open under a head kept on this phone: the bucket's object may have been made again (a backup uploads an id
 * again when it could not tell it was there, with a new salt). [CloudChunks.headAgain] tells that from damage.
 */
internal class HeadMayBeOld(message: String) : ChunkRefused(OpenWhy.DAMAGED, message)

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
    /** The head came from the phone's sealed copy ([SealedStore]), not from the bucket now. */
    val keptHead: Boolean = false,
) {
    val objectLength: Long = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, size)
    val chunkCount: Long = CloudFormat.chunkCount(size, CloudChunks.CHUNK)

    /** The content bytes chunk [index] holds. */
    fun plainOf(index: Long): Int = if (size == 0L) 0 else minOf(CloudChunks.CHUNK.toLong(), size - index * CloudChunks.CHUNK).toInt()
}

/**
 * The one windowed reader of originals, for opening and for restore (design section 3.3, docs/CLOUD_BACKUP.md sections 4 and 13.9): the 2088-byte head
 * once per item, then **windows of whole chunks**, every chunk opened with **its own counter** and the **last flag of chunk n - 1 only**. Every answer
 * must be a `206` whose `Content-Range` says **exactly** the range asked and the object's length, with **exactly** that many bytes: a `200` (a server
 * that ignored `Range`), another range or a short body is [OpenWhy.BAD_ANSWERS] and is never read; a length other than the list's is
 * [OpenWhy.DAMAGED]. Memory: one window and one chunk.
 *
 * Given a [SealedStore], it reads **through** it: what the phone keeps is opened from there (and checked again, tag by tag: a kept chunk that does not
 * open is forgotten and fetched), only the runs of chunks not kept are fetched, and each fetched chunk is kept after its tag passed. Without one (the
 * restore) every byte comes from the bucket, as before.
 */
object CloudChunks {
    const val CHUNK = 1 shl 20

    /** The header and the metadata block: 2088 bytes. */
    val HEAD: Int = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)

    /** Chunks per window for a photo or a restore (8 MiB) and for a video (4 MiB). */
    const val PHOTO_WINDOW = 8
    const val VIDEO_WINDOW = 4

    /**
     * The head of `o/<[idHex]>`, whose list entry says [listedSize]: the phone's kept copy when [store] has one that still opens, else one ranged read
     * of the first [HEAD] bytes, whose total must be the length that size makes (kept after it opened). The block must open under this phone's key,
     * name this id, and say this size.
     */
    fun head(reader: CloudReader, idHex: String, listedSize: Long, fetch: RangeFetch, store: SealedStore? = null): ChunkedObject {
        val id = CloudKeys.fromHex(idHex)?.takeIf { it.size == CloudFormat.ID_BYTES && idHex.length == 2 * CloudFormat.ID_BYTES } ?: throw ChunkRefused(OpenWhy.DAMAGED, "not an id")
        if (listedSize < 0) throw ChunkRefused(OpenWhy.DAMAGED, "no size")
        val total = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, listedSize)
        store?.head(idHex, total)?.let { kept ->
            try {
                return parse(reader, idHex, id, kept, listedSize, keptHead = true)
            } catch (_: ChunkRefused) {
                // Changed on the phone, or not this key's: everything kept of it goes, and the bucket is asked.
                store.forget(idHex)
            }
        }
        return fetchHead(reader, idHex, id, listedSize, total, fetch, store)
    }

    private fun fetchHead(reader: CloudReader, idHex: String, id: ByteArray, listedSize: Long, total: Long, fetch: RangeFetch, store: SealedStore?): ChunkedObject {
        val answer = ask(fetch, 0, HEAD - 1L)
        check(answer, 0, HEAD - 1L, total)
        val obj = parse(reader, idHex, id, answer.bytes, listedSize, keptHead = false)
        store?.putHead(idHex, answer.bytes, total, obj.block.takenMs)
        return obj
    }

    /**
     * [obj]'s head came from the phone, and a chunk fetched from the bucket did not open under it: the head is read from the bucket again. The same
     * header: the chunk is damaged ([OpenWhy.DAMAGED]). Another one (the object was made again): what the phone kept of it goes, and the new head is
     * the one to read with.
     */
    fun headAgain(reader: CloudReader, obj: ChunkedObject, fetch: RangeFetch, store: SealedStore?): ChunkedObject {
        val answer = ask(fetch, 0, HEAD - 1L)
        check(answer, 0, HEAD - 1L, obj.objectLength)
        val fresh = parse(reader, obj.idHex, obj.id, answer.bytes, obj.size, keptHead = false)
        if (fresh.header.contentEquals(obj.header)) throw ChunkRefused(OpenWhy.DAMAGED, "a chunk does not open")
        // What was kept belongs to the old head: it goes with it.
        store?.putHead(obj.idHex, answer.bytes, obj.objectLength, fresh.block.takenMs)
        return fresh
    }

    /** The head's checks, wherever its bytes came from: the header's kind, the block opened under this phone's key, this id, this size. */
    private fun parse(reader: CloudReader, idHex: String, id: ByteArray, bytes: ByteArray, listedSize: Long, keptHead: Boolean): ChunkedObject {
        val header = bytes.copyOf(CloudFormat.HEADER)
        try {
            val salt = CloudFormat.parseHeader(header, CloudFormat.KIND_ORIGINAL)
            val json = reader.withMaster { CloudFormat.openMeta(it, id, bytes) }
            val block = Utf8.strict(json)?.let(CloudEntry::fromJson) ?: throw ChunkRefused(OpenWhy.DAMAGED, "the block is not an entry")
            if (block.id != idHex) throw ChunkRefused(OpenWhy.DAMAGED, "the block is another object's")
            if (block.size != listedSize) throw ChunkRefused(OpenWhy.DAMAGED, "the block says another size")
            return ChunkedObject(idHex, id, header, salt, block.size, block, keptHead)
        } catch (e: CloudCryptoException) {
            throw ChunkRefused(OpenWhy.DAMAGED, "the head does not open")
        }
    }

    /**
     * Chunks [first] to `first + count - 1` (cut at the last chunk) of [obj], in one ranged GET; each is opened and handed to [sink] in order as
     * (index, a buffer of the plain bytes, how many). [sink] copies what it keeps: the buffer is reused and zeroed after. A chunk that does not open
     * ends the window there ([OpenWhy.DAMAGED]); the chunks before it were handed over.
     */
    fun window(reader: CloudReader, obj: ChunkedObject, first: Long, count: Int, fetch: RangeFetch, sink: (index: Long, plain: ByteArray, length: Int) -> Unit) =
        window(reader, obj, first, count, fetch, null, sink)

    /**
     * [window] through [store]: kept chunks are opened from the phone (one that does not open is forgotten and fetched), the runs of chunks not kept
     * are fetched with one ranged GET each, and every fetched chunk is kept once its tag passed. In order, as [window]. A fetched chunk that does not
     * open under a head the phone kept is [HeadMayBeOld].
     */
    fun window(reader: CloudReader, obj: ChunkedObject, first: Long, count: Int, fetch: RangeFetch, store: SealedStore?, sink: (index: Long, plain: ByteArray, length: Int) -> Unit) {
        require(first in 0 until obj.chunkCount && count >= 1) { "no such chunks" }
        val kind = CloudFormat.KIND_ORIGINAL
        val last = minOf(obj.chunkCount - 1, first + count - 1)
        val key = reader.withKeys { it.objectKey(kind, obj.id, obj.salt) }
        val aad = CloudFormat.aad(obj.header, obj.id)
        val plain = ByteArray(CHUNK)
        try {
            var i = first
            while (i <= last) {
                if (store != null) {
                    val n = kept(key, aad, obj, i, store, plain)
                    if (n >= 0) {
                        sink(i, plain, n)
                        i++
                        continue
                    }
                }
                // The run of chunks from i that the phone does not keep (all of them, without a store), in one ranged GET.
                var end = i
                while (end < last && (store == null || !store.has(obj.idHex, end + 1))) end++
                val from = CloudFormat.chunkStart(kind, i)
                val to = minOf(obj.objectLength, CloudFormat.chunkStart(kind, end) + CHUNK + CloudFormat.TAG) - 1
                val answer = ask(fetch, from, to)
                check(answer, from, to, obj.objectLength)
                for (j in i..end) {
                    val start = CloudFormat.chunkStart(kind, j)
                    val at = (start - from).toInt()
                    val size = (minOf(obj.objectLength, start + CHUNK + CloudFormat.TAG) - start).toInt()
                    val n = open(key, aad, obj, j, answer.bytes, at, size, plain)
                    if (n < 0) throw if (store != null && obj.keptHead) HeadMayBeOld("a fetched chunk does not open under the kept head") else ChunkRefused(OpenWhy.DAMAGED, "a chunk does not open")
                    store?.putChunk(obj.idHex, j, answer.bytes, at, size)
                    sink(j, plain, n)
                }
                i = end + 1
            }
        } finally {
            key.fill(0)
            plain.fill(0)
        }
    }

    /**
     * Chunk [index] of [obj] from [store] alone (no request): opened as [window] opens it and handed to [sink], true; false when it is not kept or
     * does not open (it is forgotten then, and the caller fetches it).
     */
    fun fromStore(reader: CloudReader, obj: ChunkedObject, index: Long, store: SealedStore, sink: (index: Long, plain: ByteArray, length: Int) -> Unit): Boolean {
        require(index in 0 until obj.chunkCount) { "no such chunk" }
        if (!store.has(obj.idHex, index)) return false
        val key = reader.withKeys { it.objectKey(CloudFormat.KIND_ORIGINAL, obj.id, obj.salt) }
        val plain = ByteArray(CHUNK)
        try {
            val n = kept(key, CloudFormat.aad(obj.header, obj.id), obj, index, store, plain)
            if (n < 0) return false
            sink(index, plain, n)
            return true
        } finally {
            key.fill(0)
            plain.fill(0)
        }
    }

    /**
     * Chunk [i] of [obj] as [store] keeps it, opened into [plain]: its length, or -1 when it is not kept or does not open (it is forgotten then, unless
     * the store keeps the object under another head by now: then it is that head's, and good).
     */
    private fun kept(key: ByteArray, aad: ByteArray, obj: ChunkedObject, i: Long, store: SealedStore, plain: ByteArray): Int {
        val sealed = store.chunk(obj.idHex, i) ?: return -1
        val n = open(key, aad, obj, i, sealed, 0, sealed.size, plain)
        if (n < 0) store.dropChunk(obj.idHex, i, obj.header)
        return n
    }

    /**
     * The one way a chunk is opened, from the bucket or from the phone: its own counter [i], the last flag only on the object's last chunk, the head's
     * header and id as associated data. The plain length, or -1 when the tag does not pass.
     */
    private fun open(key: ByteArray, aad: ByteArray, obj: ChunkedObject, i: Long, src: ByteArray, at: Int, size: Int, plain: ByteArray): Int = try {
        CloudFormat.gcm(Cipher.DECRYPT_MODE, key, CloudFormat.nonce(i, i == obj.chunkCount - 1), aad).doFinal(src, at, size, plain, 0)
    } catch (e: GeneralSecurityException) {
        -1
    }

    /**
     * An answer that may be read: a `206`, a `Content-Range` of exactly `[from, to]` of [total], and exactly that many bytes. The same range of another
     * total is an object of another length than the list says (damage); anything else is an answer that cannot be used.
     */
    internal fun check(answer: RangedAnswer, from: Long, to: Long, total: Long) {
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
    internal fun ask(fetch: RangeFetch, from: Long, to: Long): RangedAnswer = try {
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
