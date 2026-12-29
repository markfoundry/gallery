package com.markfoundry.gallery.backup.cloud.share

import com.markfoundry.gallery.backup.cloud.CloudCryptoException
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.S3Error
import com.markfoundry.gallery.backup.cloud.contentRangeStarts
import com.markfoundry.gallery.backup.cloud.library.BucketReads
import com.markfoundry.gallery.backup.cloud.library.ChunkRefused
import com.markfoundry.gallery.backup.cloud.library.CloudChunks
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import java.io.InterruptedIOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** What the headers of one chosen item said (docs/WEB_SHARING.md section 3). */
sealed interface ItemHeaders {
    /** The salts of `o/<id>` and of `t/<id>`; [thumb] null: the item is shared without a thumbnail. */
    class Salts(val original: ByteArray, val thumb: ByteArray?) : ItemHeaders

    /** `o/<id>` is not in the bucket. */
    data object Missing : ItemHeaders

    /** `o/<id>` is not an original of ours, or not the length its entry says. */
    data object Damaged : ItemHeaders
}

/** `K_o` and `K_t` of one item, 32 bytes each: what a link gives for it, and nothing else made from the master key. */
class ItemKeys internal constructor(val original: ByteArray, val thumb: ByteArray?) {
    fun wipe() {
        original.fill(0)
        thumb?.fill(0)
    }
}

/**
 * The header salts of the chosen items, and the item keys made from them. One ranged read of the first 24 bytes of `o/<id>` and of `t/<id>` each, [LANES]
 * at a time, checked as every ranged read of the library is ([CloudChunks.check]): an original's answer must be a `206` whose `Content-Range` is exactly
 * `bytes 0-23/<the length its entry implies>` (another total is damage, anything else an answer that cannot be used); a thumbnail's, whose length the index does
 * not say, a `206` of bytes 0 to 23 of any total. **A thumbnail that is not there, cut short or not ours makes the item go without one**, never the share fail.
 */
internal object ShareHeaders {
    const val LANES = 6

    /**
     * What the headers of [items] said, by id. Throws what the bucket said ([BucketReads] classifies it), a [ChunkRefused] of [OpenWhy.BAD_ANSWERS] for a
     * bucket whose ranged answers cannot be used, and an [InterruptedIOException] once [stop] says so (checked before each item). [done] is told how many
     * items are read so far, from the lanes' threads.
     */
    fun read(reads: BucketReads, items: List<CloudEntry>, done: (Int) -> Unit = {}, stop: () -> Boolean): Map<String, ItemHeaders> {
        if (items.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(minOf(LANES, items.size)) { Thread(it, "share-headers").apply { isDaemon = true } }
        val count = AtomicInteger()
        try {
            val asked = items.map { e -> pool.submit(Callable { (e.id to item(reads, e, stop)).also { done(count.incrementAndGet()) } }) }
            return asked.associate { f ->
                try {
                    f.get()
                } catch (x: ExecutionException) {
                    throw x.cause ?: x
                } catch (_: InterruptedException) {
                    throw InterruptedIOException("stopped")
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** `K_o` (kind 1) and, with a thumbnail, `K_t` (kind 2) of the object [id]: `HKDF(M, salt, "gcb1/obj" || kind || id)`. */
    fun keys(keys: CloudKeys, id: ByteArray, salts: ItemHeaders.Salts): ItemKeys =
        ItemKeys(keys.objectKey(CloudFormat.KIND_ORIGINAL, id, salts.original), salts.thumb?.let { keys.objectKey(CloudFormat.KIND_THUMB, id, it) })

    private fun item(reads: BucketReads, e: CloudEntry, stop: () -> Boolean): ItemHeaders {
        if (stop()) throw InterruptedIOException("stopped")
        val original = when (val o = salt(reads, "o/${e.id}", CloudFormat.KIND_ORIGINAL, CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, e.size))) {
            null -> return ItemHeaders.Missing
            DAMAGED -> return ItemHeaders.Damaged
            else -> o
        }
        val thumb = if (e.thumbnail) salt(reads, "t/${e.id}", CloudFormat.KIND_THUMB, null)?.takeIf { it !== DAMAGED } else null
        return ItemHeaders.Salts(original, thumb)
    }

    /** What [salt] answers for an object that is there and is not one of ours (cut short, another kind, another length). */
    private val DAMAGED = ByteArray(0)

    /** The salt of [name], null when it is not there, or [DAMAGED]. [total] is the object's length when the index says it. */
    private fun salt(reads: BucketReads, name: String, kind: Int, total: Long?): ByteArray? = try {
        val last = CloudFormat.HEADER - 1L
        val answer = CloudChunks.ask({ from, to -> reads.getRanged(name, from, to) }, 0, last)
        if (total != null) {
            CloudChunks.check(answer, 0, last, total)
        } else if (answer.status != 206 || !contentRangeStarts(answer.contentRange, CloudFormat.HEADER) || answer.bytes.size != CloudFormat.HEADER) {
            throw ChunkRefused(OpenWhy.BAD_ANSWERS, "not the range that was asked")
        }
        CloudFormat.parseHeader(answer.bytes, kind)
    } catch (x: S3Error) {
        if (x.status == 404) null else throw x
    } catch (x: ChunkRefused) {
        if (x.why == OpenWhy.DAMAGED) DAMAGED else throw x
    } catch (_: CloudCryptoException) {
        DAMAGED
    }
}
