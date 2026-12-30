package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudErrors
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.S3Error
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.contentRangeStarts
import com.markfoundry.sealedbucket.backup.cloud.library.BucketReads
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkRefused
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** What the headers of one chosen item said (spec/WEB_SHARING.md section 3). */
@SealedBucketInternal
sealed interface ItemHeaders {
    /** The salts of `o/<id>` and of `t/<id>`; [thumb] null: the item is shared without a thumbnail. */
    class Salts(val original: ByteArray, val thumb: ByteArray?) : ItemHeaders

    /** `o/<id>` is not in the bucket. */
    data object Missing : ItemHeaders

    /** `o/<id>` is not an original of ours, or not the length its entry says. */
    data object Damaged : ItemHeaders
}

/** `K_o` and `K_t` of one item, 32 bytes each: what a link gives for it, and nothing else made from the master key. */
@SealedBucketInternal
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
 * not say, a `206` of bytes 0 to 23 of any total. A read that fails in a way that clears up by itself is tried [TRIES] times.
 *
 * **A thumbnail that is not there, shorter than a header, of a length no thumbnail has, or not ours makes the item go without one**, never the share fail.
 * A thumbnail cut short inside its one chunk keeps a length a thumbnail can have (nothing authenticates its length here): it is shared, and the viewer's
 * tag check finds it.
 */
internal object ShareHeaders {
    const val LANES = 6
    const val TRIES = 3
    const val BACK_OFF_MS = 250L
    private const val POLL_MS = 200L

    /**
     * What the headers of [items] said, by id. Throws what the bucket said ([BucketReads] classifies it), a [ChunkRefused] of [OpenWhy.BAD_ANSWERS] for a
     * bucket whose ranged answers cannot be used, and an [InterruptedIOException] once [stop] says so (checked before each item and while waiting for one).
     * [done] is told how many items are read so far, from the lanes' threads. [reads] is these reads' own client: it is cancelled when they end, so a stop
     * or a failure lets go of every read still in flight at once.
     */
    fun read(reads: BucketReads, items: List<CloudEntry>, done: (Int) -> Unit = {}, stop: () -> Boolean): Map<String, ItemHeaders> {
        var pool: ExecutorService? = null
        try {
            if (items.isEmpty()) return emptyMap()
            val lanes = Executors.newFixedThreadPool(minOf(LANES, items.size)) { Thread(it, "share-headers").apply { isDaemon = true } }.also { pool = it }
            val count = AtomicInteger()
            val asked = items.map { e -> lanes.submit(Callable { (e.id to item(reads, e, stop)).also { done(count.incrementAndGet()) } }) }
            return asked.associate { answer(it, stop) }
        } finally {
            pool?.shutdownNow()
            reads.cancel()
        }
    }

    /** `K_o` (kind 1) and, with a thumbnail, `K_t` (kind 2) of the object [id]: `HKDF(M, salt, "gcb1/obj" || kind || id)`. */
    fun keys(keys: CloudKeys, id: ByteArray, salts: ItemHeaders.Salts): ItemKeys =
        ItemKeys(keys.objectKey(CloudFormat.KIND_ORIGINAL, id, salts.original), salts.thumb?.let { keys.objectKey(CloudFormat.KIND_THUMB, id, it) })

    /** [f]'s answer, waited for a little at a time: a stop ends the wait at once whatever the network does (the cancel of the client lets go of the read). */
    private fun <T> answer(f: Future<T>, stop: () -> Boolean): T {
        while (true) {
            if (stop()) throw InterruptedIOException("stopped")
            try {
                return f.get(POLL_MS, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
            } catch (x: ExecutionException) {
                // A read the stop broke off fails as a broken connection would: it is the stop.
                if (stop()) throw InterruptedIOException("stopped")
                throw x.cause ?: x
            } catch (_: InterruptedException) {
                throw InterruptedIOException("stopped")
            }
        }
    }

    private fun item(reads: BucketReads, e: CloudEntry, stop: () -> Boolean): ItemHeaders {
        if (stop()) throw InterruptedIOException("stopped")
        val original = when (val o = salt(reads, "o/${e.id}", CloudFormat.KIND_ORIGINAL, CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, e.size), stop)) {
            null -> return ItemHeaders.Missing
            DAMAGED -> return ItemHeaders.Damaged
            else -> o
        }
        val thumb = if (e.thumbnail) salt(reads, "t/${e.id}", CloudFormat.KIND_THUMB, null, stop)?.takeIf { it !== DAMAGED } else null
        return ItemHeaders.Salts(original, thumb)
    }

    /** What [salt] answers for an object that is there and is not one of ours (cut short, another kind, another length). */
    private val DAMAGED = ByteArray(0)

    /** [once], tried again after a failure that clears up by itself (a 503, a dropped connection), [BACK_OFF_MS] and then twice that later. */
    private fun salt(reads: BucketReads, name: String, kind: Int, total: Long?, stop: () -> Boolean): ByteArray? {
        var tries = 0
        while (true) {
            try {
                return once(reads, name, kind, total)
            } catch (x: IOException) {
                if (++tries >= TRIES || !CloudErrors.isTransient(x)) throw x
            }
            val until = System.nanoTime() + BACK_OFF_MS * tries * 1_000_000
            while (System.nanoTime() < until) {
                if (stop()) throw InterruptedIOException("stopped")
                Thread.sleep(minOf(50L, (until - System.nanoTime()) / 1_000_000 + 1))
            }
        }
    }

    /** The salt of [name], null when it is not there, or [DAMAGED]. [total] is the object's length when the index says it. */
    private fun once(reads: BucketReads, name: String, kind: Int, total: Long?): ByteArray? = try {
        val last = CloudFormat.HEADER - 1L
        val answer = CloudChunks.ask({ from, to -> reads.getRanged(name, from, to) }, 0, last)
        if (total != null) {
            CloudChunks.check(answer, 0, last, total)
        } else {
            if (answer.status != 206) throw ChunkRefused(OpenWhy.BAD_ANSWERS, "not a 206")
            val got = answer.bytes.size
            // The whole object, shorter than a header: a thumbnail cut short, not a bucket that misreads ranges.
            if (got in 1 until CloudFormat.HEADER && contentRangeStarts(answer.contentRange, got, got.toLong())) throw ChunkRefused(OpenWhy.DAMAGED, "shorter than a header")
            if (got != CloudFormat.HEADER || !contentRangeStarts(answer.contentRange, CloudFormat.HEADER)) throw ChunkRefused(OpenWhy.BAD_ANSWERS, "not the range that was asked")
            // A total too long for a number is the bucket's answer, not this thumbnail's: like any other answer that cannot be used.
            val length = answer.contentRange!!.trim(' ').substringAfterLast('/').toLongOrNull() ?: throw ChunkRefused(OpenWhy.BAD_ANSWERS, "a total that is no number")
            if (CloudFormat.plainLength(kind, length) < 0) throw ChunkRefused(OpenWhy.DAMAGED, "a length no object of this kind has")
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
