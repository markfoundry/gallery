package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.FormatRefusal
import com.markfoundry.sealedbucket.backup.cloud.rust.RustFormat
import com.markfoundry.sealedbucket.backup.cloud.rust.RustReaders
import java.io.IOException
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest

/** A cloud object that cannot be opened: a wrong key, a changed byte, a cut or reordered stream, or a damaged header. */
@SealedBucketInternal
class CloudCryptoException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

/**
 * The byte layout of every object in the bucket (spec/FORMAT.md section 4): the constants, the length arithmetic and the header. Every
 * seal, open and key is made by the Rust format layer ([RustFormat]) through the classes below; nothing here names a file or logs a key.
 */
object CloudFormat {
    const val VERSION = 1

    /**
     * The highest `gcb` a `repo.json` may say and still be read (spec/CLOUD_DELETE.md section 4): a bucket that holds a deletion says 2. **Nothing here raises a marker**:
     * a new repository is made with [VERSION], and a repair writes 2 only where the marker or the index already said so.
     */
    const val MARKER_MAX = 2
    const val KIND_ORIGINAL = 1
    const val KIND_THUMB = 2
    const val KIND_INDEX = 3
    const val KIND_KEY = 4

    /** A share manifest, `s/<32 hex>` (spec/WEB_SHARING.md section 3): sealed with a link's own secret, never with the master key. */
    const val KIND_SHARE = 5

    /** A batch of user data, `u/<32 hex>` (docs/USER_DATA_SYNC.md section 2): the container of a segment, sealed with the master key. No version 1 or format 2 reader lists or opens one. */
    const val KIND_USER_DATA = 6

    const val HEADER = 24
    const val SALT = 16
    const val TAG = 16
    const val META_PLAIN = 2048
    const val META_BLOCK = META_PLAIN + TAG
    const val ID_BYTES = 32
    private const val LOG2_ORIGINAL = 20
    private const val LOG2_SMALL = 16

    val NO_ID = ByteArray(ID_BYTES)

    /** What the repository puts first in its folder: `o/`, `t/`, `x/`, `k`, `s/` and `repo.json`. A folder of the same name at the top of a bucket would be read as part of the backup that has no folder. */
    val TOP_NAMES = listOf("o", "t", "x", "k", "s", "repo.json")

    /**
     * A folder name ([prefix], as [com.markfoundry.sealedbucket.net.BucketEndpoint.prefix] makes it) that has one of the repository's own names **as any of its parts**, at
     * any depth: a repository in `phone/o/` would put its objects under `phone/o/o/...`, where the repository of `phone/` lists them as its own.
     */
    fun prefixClashes(prefix: String): Boolean = prefix.split('/').any { it in TOP_NAMES }

    /** The one chunk exponent each kind has; a kind this version does not know has none. */
    fun chunkLog2(kind: Int): Int = when (kind) {
        KIND_ORIGINAL -> LOG2_ORIGINAL
        KIND_THUMB, KIND_INDEX, KIND_KEY, KIND_SHARE, KIND_USER_DATA -> LOG2_SMALL
        else -> throw IllegalArgumentException("no such kind")
    }

    fun chunkSize(kind: Int): Int = 1 shl chunkLog2(kind)

    /** Where the first chunk starts: after the header, and after the metadata block for an original. */
    fun dataStart(kind: Int): Int = HEADER + if (kind == KIND_ORIGINAL) META_BLOCK else 0

    fun chunkCount(plain: Long, chunk: Int): Long = if (plain <= 0) 1 else (plain + chunk - 1) / chunk

    /** What a complete object of [kind] weighs for [plain] bytes of content. */
    fun objectLength(kind: Int, plain: Long): Long = dataStart(kind) + plain + TAG * chunkCount(plain, chunkSize(kind))

    /** The content length an object of [length] bytes holds, or -1 when no content has that length. */
    fun plainLength(kind: Int, length: Long): Long {
        val data = length - dataStart(kind)
        if (data < TAG) return -1
        val step = chunkSize(kind) + TAG.toLong()
        val n = (data + step - 1) / step
        val plain = data - TAG * n
        return if (plain >= 0 && objectLength(kind, plain) == length) plain else -1
    }

    /** Where chunk [index] of an object starts. */
    fun chunkStart(kind: Int, index: Long): Long = dataStart(kind) + index * (chunkSize(kind) + TAG.toLong())

    fun header(kind: Int, salt: ByteArray): ByteArray {
        require(salt.size == SALT)
        return ByteArray(HEADER).also {
            it[0] = 'G'.code.toByte()
            it[1] = 'C'.code.toByte()
            it[2] = 'B'.code.toByte()
            it[3] = VERSION.toByte()
            it[4] = kind.toByte()
            it[5] = chunkLog2(kind).toByte()
            salt.copyInto(it, 8)
        }
    }

    /**
     * The salt of a header read from the bucket, checked by the Rust core ([RustReaders.parseHeader]): `GCB`, this version, [expectedKind] with its chunk
     * exponent, the reserved bytes zero. Throws [CloudCryptoException] when it is not one of ours (a kind this version does not have is another kind).
     */
    fun parseHeader(header: ByteArray, expectedKind: Int): ByteArray = when (val r = RustReaders.parseHeader(header, expectedKind)) {
        is RustReaders.Header.Ok -> r.salt
        RustReaders.Header.NotOurs -> throw CloudCryptoException("not a backup object")
        RustReaders.Header.OtherVersion -> throw CloudCryptoException("a newer backup format")
        RustReaders.Header.OtherKind -> throw CloudCryptoException("a different kind of object")
    }

    /** The JSON of an original's metadata block under [ikm] (the master key), from its header and block; the rest of [headerAndMeta] is not read. */
    @SealedBucketInternal
    fun openMeta(ikm: ByteArray, id: ByteArray, headerAndMeta: ByteArray): ByteArray {
        if (headerAndMeta.size < dataStart(KIND_ORIGINAL)) throw CloudCryptoException("metadata block cut short")
        parseHeader(headerAndMeta.copyOf(HEADER), KIND_ORIGINAL)
        return opening("metadata block does not open") { RustFormat.openMeta(ikm, id, headerAndMeta.copyOf(dataStart(KIND_ORIGINAL))) }
    }
}

/** [block] in the Rust format layer, its refusal the [CloudCryptoException] of an object that does not open. [FormatUnavailable] passes as the IOException it is. */
internal fun <T> opening(message: String, block: () -> T): T = try {
    block()
} catch (e: FormatRefusal) {
    throw when (e.why) {
        FormatRefusal.Why.TAG, FormatRefusal.Why.DAMAGED, FormatRefusal.Why.NEWER -> CloudCryptoException(message, e)
        // The caller's or the bridge's own mistake is never "does not open": that would read as a wrong code or damage.
        FormatRefusal.Why.REFUSED -> IllegalArgumentException(e.message, e)
        FormatRefusal.Why.NO_RANDOM -> IllegalStateException("no random bytes", e)
    }
}

/** [block] in the Rust format layer, its refusal a caller's mistake (as Kotlin's `require` was), or no random bytes to seal with. */
internal fun <T> making(block: () -> T): T = try {
    block()
} catch (e: FormatRefusal) {
    throw if (e.why == FormatRefusal.Why.NO_RANDOM) IllegalStateException("no random bytes", e) else IllegalArgumentException(e.message, e)
}

/**
 * Seals what is written to it onto [out], through a Rust sealer that drew a fresh salt ([fresh]): the header, the metadata block (originals
 * only), then the chunks. Writes are gathered into pieces of [RustFormat.Sealer.MAX_PUSH] bytes before they cross, and Rust alone frames them,
 * counts them and flags the last; so what reaches [out] lags what was written by up to two chunks. [finishStream] ends it (it does not close
 * [out]); [plainBytes] counts the content written.
 */
@SealedBucketInternal
class SealingOutputStream private constructor(
    private val out: OutputStream,
    private val sealer: RustFormat.Sealer,
    /** The content length the caller promised: [finishStream] refuses to seal a stream that came out another length. Null: not checked. */
    private val expectedPlain: Long?,
) : OutputStream() {
    private val batch = ByteArray(RustFormat.Sealer.MAX_PUSH)
    private var held = 0
    private var finished = false
    private var poisoned = false

    var plainBytes = 0L
        private set

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (finished || poisoned) throw IOException("the stream is finished")
        var at = off
        var left = len
        while (left > 0) {
            if (held == batch.size) cross()
            val take = minOf(left, batch.size - held)
            System.arraycopy(b, at, batch, held, take)
            held += take
            at += take
            left -= take
            plainBytes += take
        }
    }

    /** What is held goes to Rust, and what it sealed so far to [out]. Any failure on either side ends the stream: nothing more is sealed. */
    private fun cross() {
        val piece = if (held == batch.size) batch else batch.copyOf(held)
        try {
            out.write(sealed { sealer.push(piece) })
            held = 0
        } catch (e: Throwable) {
            end()
            throw e
        } finally {
            if (piece !== batch) piece.fill(0)
        }
    }

    /**
     * Seals the held chunk as the last one. A stream that was closed without this, or that holds another length than
     * [expectedPlain], is never sealed: a truncated object must not come out valid and authenticated.
     */
    fun finishStream() {
        if (finished) return
        if (poisoned) throw IOException("the stream was closed before it was finished")
        if (expectedPlain != null && plainBytes != expectedPlain) {
            end()
            throw IOException("the content is not the length it was said to be")
        }
        if (held > 0) cross()
        try {
            out.write(sealed { sealer.finish() })
        } catch (e: Throwable) {
            end()
            throw e
        }
        finished = true
        batch.fill(0)
        sealer.close()
    }

    /** Ends the stream unfinished: the held content is zeroed and the sealer destroyed, its key wiped in Rust. */
    private fun end() {
        poisoned = true
        held = 0
        batch.fill(0)
        sealer.close()
    }

    /** Closing is not finishing: an unfinished stream is poisoned, so a `use { }` that ends early or an error path never produces a valid short object. */
    override fun close() {
        if (!finished) end()
    }

    companion object {
        /**
         * A stream that seals an object of [kind] under [ikm] (the master key; the recovery code's secret for the key object, a link's for a
         * manifest) with a fresh salt drawn in Rust, so a key is never used twice with a counter. [metaJson] is the line of
         * an original's metadata block (originals only, at most [CloudFormat.META_PLAIN] - 2 bytes); [expected] the promised content length.
         */
        fun fresh(out: OutputStream, ikm: ByteArray, kind: Int, id: ByteArray, metaJson: ByteArray?, expected: Long?): SealingOutputStream {
            require(metaJson == null || metaJson.size <= CloudFormat.META_PLAIN - 2) { "metadata too long" }
            return SealingOutputStream(out, making { RustFormat.sealer(ikm, kind, id, metaJson, expected) }, expected)
        }

        /** A refusal of the sealer midway is a stream that cannot go on: an IOException, as a failed write is. */
        private fun <T> sealed(block: () -> T): T = try {
            block()
        } catch (e: FormatRefusal) {
            throw IOException("the stream could not be sealed", e)
        }
    }
}

/** The keys made from the master key: ids, tags, the object keys and the journal's. Held in Rust; a copy of the master key is kept here for [master]. */
@SealedBucketInternal
class CloudKeys(master: ByteArray) {
    private val master = master.also { require(it.size == 32) }.copyOf()
    private val rust = try {
        RustFormat.keys(this.master)
    } catch (e: Throwable) {
        // A library that cannot be used leaves no copy of the key behind.
        this.master.fill(0)
        throw e
    }
    private var wiped = false

    /** The id of a file as it was on the phone: the same for the same key, size and modified time, on every phone with this master key. */
    fun id(sourceKey: String, size: Long, modifiedMs: Long): ByteArray {
        live()
        // Bytes as Kotlin encodes them (a lone surrogate is '?'), so an id never changes and a file never uploads twice.
        val k = sourceKey.toByteArray(Charsets.UTF_8)
        require(k.size <= 0xFFFF)
        return making { rust.id(k, size, modifiedMs) }
    }

    /** The keyed tag kept in `x-amz-meta-gcb-m`: proves the object is ours for this size and time without a plaintext hash. */
    fun tag(id: ByteArray, size: Long, modifiedMs: Long): String = live().let { making { rust.tag(id, size, modifiedMs) } }

    /**
     * What the phone's own records of one destination (the index journal, the state file) are stamped with: a keyed hash of the destination's
     * ledger id ([com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud]), so a record is only read for the repository (this master key) and
     * the place (host, bucket, folder) it was written for. Not reversible: nothing of the key or the place can be got from it.
     */
    fun stamp(targetId: String): String = live().let { making { rust.stamp(targetId.toByteArray(Charsets.UTF_8)) } }

    @SealedBucketInternal
    fun objectKey(kind: Int, id: ByteArray, salt: ByteArray): ByteArray = live().let { making { rust.objectKey(kind, id, CloudFormat.header(kind, salt)) } }

    /**
     * Chunk [index] of an object of [kind] whose header is [header] and whose content is [plain] bytes, opened with its key made in Rust (it never
     * leaves): its own counter, the last flag on the object's last chunk only. [CloudCryptoException] when [sealed] is not that chunk.
     */
    @SealedBucketInternal
    fun openChunk(kind: Int, id: ByteArray, header: ByteArray, plain: Long, index: Long, sealed: ByteArray): ByteArray =
        live().let { opening("a chunk does not open") { rust.openChunk(kind, id, header, plain, index, sealed) } }

    /** A copy of the master key; the caller wipes it. */
    fun master(): ByteArray = live().let { master.copyOf() }

    @SealedBucketInternal
    fun journal(): ByteArray = live().let { making { rust.journalKey() } }

    /** A wiped set of keys is all zeros: it must never be used (an id or a seal made with it would be wrong, and silently). */
    private fun live() = check(!wiped) { "the keys were wiped" }

    /** Zeroes every key held (the end of a run). Using this object afterwards throws. */
    fun wipe() {
        wiped = true
        master.fill(0)
        rust.close()
    }

    companion object {
        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        fun fromHex(text: String): ByteArray? =
            if (text.length % 2 != 0 || !text.all { it in '0'..'9' || it in 'a'..'f' }) null else ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}

/** Seals and opens whole small objects (index segments, thumbnails, the key object) held in memory. */
@SealedBucketInternal
object CloudSeal {
    /** A complete object of [kind]: header, then chunks, with a fresh salt. [ikm] is the master key (the recovery code's secret for the key object). */
    fun seal(ikm: ByteArray, kind: Int, id: ByteArray, plain: ByteArray): ByteArray = making { RustFormat.sealObject(ikm, kind, id, plain, null) }

    /** The content of an object of [kind]; an original's metadata block is skipped, not read (its chunks are opened as a window opens them). */
    fun open(ikm: ByteArray, kind: Int, id: ByteArray, bytes: ByteArray): ByteArray {
        if (bytes.size < CloudFormat.HEADER) throw CloudCryptoException("the object is cut short")
        val header = bytes.copyOf(CloudFormat.HEADER)
        CloudFormat.parseHeader(header, kind)
        if (kind != CloudFormat.KIND_ORIGINAL) return opening("the object does not open") { RustFormat.openObject(ikm, kind, id, bytes) }
        val plain = CloudFormat.plainLength(kind, bytes.size.toLong())
        if (plain < 0) throw CloudCryptoException("the object is cut short")
        val keys = CloudKeys(ikm)
        try {
            val out = java.io.ByteArrayOutputStream(plain.toInt())
            val chunk = CloudFormat.chunkSize(kind)
            for (i in 0 until CloudFormat.chunkCount(plain, chunk)) {
                val at = CloudFormat.chunkStart(kind, i)
                val end = minOf(bytes.size.toLong(), at + chunk + CloudFormat.TAG)
                out.write(keys.openChunk(kind, id, header, plain, i, bytes.copyOfRange(at.toInt(), end.toInt())))
            }
            return out.toByteArray()
        } finally {
            keys.wipe()
        }
    }
}

/** What a ranged request came back with: the status, the `Content-Range` header, the bytes, and the provider's `ETag` as it came (null: none). */
@SealedBucketInternal
class RangedAnswer(val status: Int, val contentRange: String?, val bytes: ByteArray, val etag: String? = null)

/**
 * Reads bytes `[start, endInclusive]` of the content of an original without reading the rest, with **one** ranged request.
 * [headAndMeta] is the object's first [CloudFormat.dataStart] bytes (header and metadata block): the content length is taken
 * from the **authenticated** metadata, never from what a server says. [fetch] gets the object's bytes `[from, toInclusive]` and
 * the answer must be `206` with a `Content-Range` that says exactly that: a server that ignores `Range` (and would send the
 * whole object) is an error, not something to read.
 */
internal object CloudRanged {
    fun read(keys: CloudKeys, id: ByteArray, headAndMeta: ByteArray, start: Long, endInclusive: Long, fetch: (Long, Long) -> RangedAnswer): ByteArray {
        val kind = CloudFormat.KIND_ORIGINAL
        if (headAndMeta.size < CloudFormat.dataStart(kind)) throw CloudCryptoException("the object's start is cut short")
        val header = headAndMeta.copyOf(CloudFormat.HEADER)
        CloudFormat.parseHeader(header, kind)
        val master = keys.master()
        val entry = try {
            Utf8.strict(CloudFormat.openMeta(master, id, headAndMeta))?.let(CloudEntry::fromJson)
        } finally {
            master.fill(0)
        } ?: throw CloudCryptoException("the metadata block is not readable")
        if (entry.id != CloudKeys.hex(id)) throw CloudCryptoException("the metadata is for another object")
        val plain = entry.size
        val length = CloudFormat.objectLength(kind, plain)
        if (start < 0 || endInclusive < start || endInclusive >= plain) throw CloudCryptoException("the range is outside the file")
        val chunk = CloudFormat.chunkSize(kind)
        val first = start / chunk
        val last = endInclusive / chunk
        val from = CloudFormat.chunkStart(kind, first)
        val to = minOf(length, CloudFormat.chunkStart(kind, last) + chunk + CloudFormat.TAG) - 1
        val answer = fetch(from, to)
        if (answer.status != 206 || !contentRangeIs(answer.contentRange, from, to, length)) throw CloudCryptoException("the server did not answer the range that was asked")
        if (answer.bytes.size.toLong() != to - from + 1) throw CloudCryptoException("the range came back cut short")
        val out = java.io.ByteArrayOutputStream()
        for (i in first..last) {
            val at = (CloudFormat.chunkStart(kind, i) - from).toInt()
            val size = (minOf(length, CloudFormat.chunkStart(kind, i) + chunk + CloudFormat.TAG) - CloudFormat.chunkStart(kind, i)).toInt()
            val body = keys.openChunk(kind, id, header, plain, i, answer.bytes.copyOfRange(at, at + size))
            val chunkFrom = i * chunk
            val a = maxOf(start, chunkFrom) - chunkFrom
            val b = minOf(endInclusive, chunkFrom + body.size - 1) - chunkFrom
            out.write(body, a.toInt(), (b - a + 1).toInt())
            body.fill(0)
        }
        return out.toByteArray()
    }
}

/**
 * Whether a `Content-Range` header says exactly bytes [from] to [to] of [total], read by the Rust core ([RustReaders.contentRangeIs]). Equivalent
 * spellings are accepted (the unit in any case, more than one space, ASCII spaces around the header); the numbers must be exactly right, ASCII digits
 * without leading zeros, and an unknown total (`*`) is not accepted.
 */
@SealedBucketInternal
fun contentRangeIs(header: String?, from: Long, to: Long, total: Long): Boolean = RustReaders.contentRangeIs(header, from, to, total)

/**
 * Whether a `Content-Range` header says bytes 0 to [count] - 1 of [total]: the spellings [contentRangeIs] accepts ([RustReaders.contentRangeStarts]). A head read whose
 * object length is known (an object the listing named) must say that length as its total; [total] null is a read of an object whose length is not known, and any
 * total written as a number is accepted. A [count] of 0 or less is never a start.
 */
@SealedBucketInternal
fun contentRangeStarts(header: String?, count: Int, total: Long? = null): Boolean = RustReaders.contentRangeStarts(header, count, total)

/** `sha256` of [data], for a part's `x-amz-content-sha256`. */
internal fun sha256Hex(data: ByteArray, off: Int = 0, len: Int = data.size): String =
    MessageDigest.getInstance("SHA-256").also { it.update(data, off, len) }.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
