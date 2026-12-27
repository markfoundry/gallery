package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.hkdfSha256
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A cloud object that cannot be opened: a wrong key, a changed byte, a cut or reordered stream, or a damaged header. */
class CloudCryptoException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

/**
 * The byte layout of every object in the bucket (docs/CLOUD_BACKUP.md section 4). Pure JCA: AES-256-GCM, HMAC-SHA256 and the
 * vault's hand-written HKDF. Nothing here names a file or logs a key.
 */
object CloudFormat {
    const val VERSION = 1
    const val KIND_ORIGINAL = 1
    const val KIND_THUMB = 2
    const val KIND_INDEX = 3
    const val KIND_KEY = 4

    const val HEADER = 24
    const val SALT = 16
    const val TAG = 16
    const val META_PLAIN = 2048
    const val META_BLOCK = META_PLAIN + TAG
    const val ID_BYTES = 32
    private const val LOG2_ORIGINAL = 20
    private const val LOG2_SMALL = 16
    private const val NONCE = 12

    val NO_ID = ByteArray(ID_BYTES)

    fun chunkLog2(kind: Int): Int = if (kind == KIND_ORIGINAL) LOG2_ORIGINAL else LOG2_SMALL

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

    /** The kind and salt of a header read from the bucket; throws when it is not one of ours. */
    fun parseHeader(header: ByteArray, expectedKind: Int): ByteArray {
        if (header.size < HEADER || header[0] != 'G'.code.toByte() || header[1] != 'C'.code.toByte() || header[2] != 'B'.code.toByte()) {
            throw CloudCryptoException("not a backup object")
        }
        if (header[3].toInt() != VERSION) throw CloudCryptoException("a newer backup format")
        if (header[4].toInt() != expectedKind || header[5].toInt() != chunkLog2(expectedKind) || header[6].toInt() != 0 || header[7].toInt() != 0) {
            throw CloudCryptoException("a different kind of object")
        }
        return header.copyOfRange(8, HEADER)
    }

    internal fun nonce(counter: Long, last: Boolean): ByteArray = ByteArray(NONCE).also {
        for (i in 0 until 8) it[10 - i] = (counter ushr (8 * i)).toByte()
        it[11] = if (last) 1 else 0
    }

    internal fun aad(header: ByteArray, id: ByteArray): ByteArray = "gcb1".toByteArray() + header.copyOf(HEADER) + id

    /** The key of one object, from the master key (or, for the key object, the recovery code's secret) and the header's salt. */
    internal fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray =
        hkdfSha256(ikm, salt, "gcb1/obj".toByteArray() + byteArrayOf(kind.toByte()) + id, 32)

    internal fun metaKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray =
        hkdfSha256(ikm, salt, "gcb1/meta".toByteArray() + byteArrayOf(kind.toByte()) + id, 32)

    internal fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").also {
            it.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, nonce))
            it.updateAAD(aad)
        }

    /** The object's one metadata block: [json] padded to [META_PLAIN] bytes, sealed under its own key. */
    internal fun sealMeta(ikm: ByteArray, id: ByteArray, header: ByteArray, json: ByteArray): ByteArray {
        require(json.size <= META_PLAIN - 2) { "metadata too long" }
        val plain = ByteArray(META_PLAIN)
        plain[0] = (json.size ushr 8).toByte()
        plain[1] = json.size.toByte()
        json.copyInto(plain, 2)
        val key = metaKey(ikm, KIND_ORIGINAL, id, header.copyOfRange(8, HEADER))
        try {
            return gcm(Cipher.ENCRYPT_MODE, key, ByteArray(NONCE), "gcb1/meta".toByteArray() + aad(header, id)).doFinal(plain)
        } finally {
            key.fill(0)
        }
    }

    internal fun openMeta(ikm: ByteArray, id: ByteArray, headerAndMeta: ByteArray): ByteArray {
        if (headerAndMeta.size < dataStart(KIND_ORIGINAL)) throw CloudCryptoException("metadata block cut short")
        val header = headerAndMeta.copyOf(HEADER)
        val salt = parseHeader(header, KIND_ORIGINAL)
        val key = metaKey(ikm, KIND_ORIGINAL, id, salt)
        try {
            val plain = gcm(Cipher.DECRYPT_MODE, key, ByteArray(NONCE), "gcb1/meta".toByteArray() + aad(header, id)).doFinal(headerAndMeta, HEADER, META_BLOCK)
            val n = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
            if (n > META_PLAIN - 2) throw CloudCryptoException("metadata block damaged")
            return plain.copyOfRange(2, 2 + n)
        } catch (e: GeneralSecurityException) {
            throw CloudCryptoException("metadata block does not open", e)
        } finally {
            key.fill(0)
        }
    }
}

/**
 * Encrypts what is written to it, chunk by chunk, onto [out]: the header, the metadata block ([metaBlock], originals only),
 * then the chunks. One chunk is held back, so the last one can carry the "last" flag. [finishStream] ends it (it does
 * not close [out]); [plainBytes] counts the content written.
 */
class SealingOutputStream(
    private val out: OutputStream,
    private val key: ByteArray,
    private val header: ByteArray,
    private val id: ByteArray,
    private val metaBlock: ByteArray?,
    chunk: Int,
) : OutputStream() {
    private val chunkSize = chunk
    private val hold = ByteArray(chunk)
    private val sealed = ByteArray(chunk + CloudFormat.TAG)
    private val aad = CloudFormat.aad(header, id)
    private var held = 0
    private var counter = 0L
    private var started = false
    private var finished = false

    var plainBytes = 0L
        private set

    private fun start() {
        if (started) return
        started = true
        out.write(header)
        metaBlock?.let(out::write)
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (finished) throw IOException("the stream is finished")
        start()
        var at = off
        var left = len
        while (left > 0) {
            // A full chunk is sealed only once more data follows: the last chunk must be able to say it is the last.
            if (held == chunkSize) emit(last = false)
            val take = minOf(left, chunkSize - held)
            System.arraycopy(b, at, hold, held, take)
            held += take
            at += take
            left -= take
            plainBytes += take
        }
    }

    fun finishStream() {
        if (finished) return
        start()
        emit(last = true)
        finished = true
        hold.fill(0)
    }

    private fun emit(last: Boolean) {
        val cipher = CloudFormat.gcm(Cipher.ENCRYPT_MODE, key, CloudFormat.nonce(counter, last), aad)
        val n = cipher.doFinal(hold, 0, held, sealed, 0)
        out.write(sealed, 0, n)
        counter++
        held = 0
    }

    override fun close() = finishStream()
}

/** Decrypts an object's chunks from [input] (positioned at the first chunk). A cut, changed or reordered stream throws [CloudCryptoException]. */
class OpeningInputStream(
    private val input: InputStream,
    private val key: ByteArray,
    private val header: ByteArray,
    private val id: ByteArray,
    chunk: Int,
) : InputStream() {
    private val chunkSize = chunk
    private val raw = ByteArray(chunk + CloudFormat.TAG + 1)
    private val plain = ByteArray(chunk)
    private val aad = CloudFormat.aad(header, id)
    private var carry = 0
    private var counter = 0L
    private var at = 0
    private var have = 0
    private var done = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (at == have) {
            if (done) return -1
            nextChunk()
        }
        val n = minOf(len, have - at)
        System.arraycopy(plain, at, b, off, n)
        at += n
        return n
    }

    private fun nextChunk() {
        // One byte more than a chunk is read: a full chunk with nothing after it is the last one.
        var got = carry
        while (got < raw.size) {
            val n = input.read(raw, got, raw.size - got)
            if (n < 0) break
            got += n
        }
        val last = got < raw.size
        val size = if (last) got else raw.size - 1
        if (size < CloudFormat.TAG) throw CloudCryptoException("the object is cut short")
        try {
            have = CloudFormat.gcm(Cipher.DECRYPT_MODE, key, CloudFormat.nonce(counter, last), aad).doFinal(raw, 0, size, plain, 0)
        } catch (e: GeneralSecurityException) {
            throw CloudCryptoException("a chunk does not open", e)
        }
        at = 0
        counter++
        if (last) {
            done = true
            carry = 0
        } else {
            raw[0] = raw[raw.size - 1]
            carry = 1
        }
    }

    override fun close() = input.close()
}

/** The keys made from the master key: ids, tags, the object keys and the journal's. */
class CloudKeys(master: ByteArray) {
    private val master = master.also { require(it.size == 32) }.copyOf()
    private val idKey = hkdfSha256(master, ByteArray(32), "gcb1/id".toByteArray(), 32)
    private val macKey = hkdfSha256(master, ByteArray(32), "gcb1/mac".toByteArray(), 32)
    private val journalKey = hkdfSha256(master, ByteArray(32), "gcb1/journal".toByteArray(), 32)

    private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach(mac::update)
        return mac.doFinal()
    }

    /** The id of a file as it was on the phone: the same for the same key, size and modified time, on every phone with this master key. */
    fun id(sourceKey: String, size: Long, modifiedMs: Long): ByteArray {
        val k = sourceKey.toByteArray(Charsets.UTF_8)
        require(k.size <= 0xFFFF)
        return hmac(idKey, "gcb1/id".toByteArray(), byteArrayOf((k.size ushr 8).toByte(), k.size.toByte()), k, u64(size), u64(modifiedMs))
    }

    /** The keyed tag kept in `x-amz-meta-gcb-m`: proves the object is ours for this size and time without a plaintext hash. */
    fun tag(id: ByteArray, size: Long, modifiedMs: Long): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(macKey, "gcb1/m".toByteArray(), id, u64(size), u64(modifiedMs)).copyOf(16))

    internal fun objectKey(kind: Int, id: ByteArray, salt: ByteArray): ByteArray = CloudFormat.objectKey(master, kind, id, salt)

    internal fun master(): ByteArray = master.copyOf()

    internal fun journal(): ByteArray = journalKey.copyOf()

    fun wipe() {
        master.fill(0)
        idKey.fill(0)
        macKey.fill(0)
        journalKey.fill(0)
    }

    companion object {
        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        fun fromHex(text: String): ByteArray? =
            if (text.length % 2 != 0 || !text.all { it in '0'..'9' || it in 'a'..'f' }) null else ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        private fun u64(v: Long): ByteArray = ByteArray(8) { (v ushr (56 - 8 * it)).toByte() }
    }
}

/** Seals and opens whole small objects (index segments, thumbnails, the key object) held in memory. */
internal object CloudSeal {
    /** A complete object of [kind]: header, then chunks. [ikm] is the master key (the recovery code's secret for the key object). */
    fun seal(ikm: ByteArray, kind: Int, id: ByteArray, plain: ByteArray, salt: ByteArray = com.markfoundry.gallery.vault.Rng.bytes(CloudFormat.SALT)): ByteArray {
        val header = CloudFormat.header(kind, salt)
        val key = CloudFormat.objectKey(ikm, kind, id, salt)
        val out = java.io.ByteArrayOutputStream(CloudFormat.objectLength(kind, plain.size.toLong()).toInt())
        try {
            SealingOutputStream(out, key, header, id, null, CloudFormat.chunkSize(kind)).use { it.write(plain) }
        } finally {
            key.fill(0)
        }
        return out.toByteArray()
    }

    fun open(ikm: ByteArray, kind: Int, id: ByteArray, bytes: ByteArray): ByteArray {
        if (bytes.size < CloudFormat.HEADER) throw CloudCryptoException("the object is cut short")
        val header = bytes.copyOf(CloudFormat.HEADER)
        val salt = CloudFormat.parseHeader(header, kind)
        val key = CloudFormat.objectKey(ikm, kind, id, salt)
        try {
            return OpeningInputStream(bytes.inputStream(CloudFormat.dataStart(kind), bytes.size - CloudFormat.dataStart(kind)), key, header, id, CloudFormat.chunkSize(kind)).readBytes()
        } finally {
            key.fill(0)
        }
    }

    private fun ByteArray.inputStream(from: Int, length: Int) = java.io.ByteArrayInputStream(this, from, length)
}

/**
 * Reads bytes `[start, endInclusive]` of the content of an original without reading the rest: [fetch] returns the object's bytes
 * `[from, toInclusive]` (a ranged request). [header] is the object's first 24 bytes and [length] its full length (from a `HEAD`).
 */
internal object CloudRanged {
    fun read(keys: CloudKeys, id: ByteArray, header: ByteArray, length: Long, start: Long, endInclusive: Long, fetch: (Long, Long) -> ByteArray): ByteArray {
        val kind = CloudFormat.KIND_ORIGINAL
        val salt = CloudFormat.parseHeader(header, kind)
        val plain = CloudFormat.plainLength(kind, length)
        if (plain < 0) throw CloudCryptoException("the length is not an object's")
        if (start < 0 || endInclusive < start || endInclusive >= plain) throw CloudCryptoException("the range is outside the file")
        val chunk = CloudFormat.chunkSize(kind)
        val first = start / chunk
        val last = endInclusive / chunk
        val total = CloudFormat.chunkCount(plain, chunk)
        val key = keys.objectKey(kind, id, salt)
        val aad = CloudFormat.aad(header, id)
        try {
            val out = java.io.ByteArrayOutputStream()
            for (i in first..last) {
                val from = CloudFormat.chunkStart(kind, i)
                val to = minOf(length, from + chunk + CloudFormat.TAG) - 1
                val sealed = fetch(from, to)
                if (sealed.size.toLong() != to - from + 1) throw CloudCryptoException("the range came back cut short")
                val isLast = i == total - 1
                val body = try {
                    CloudFormat.gcm(Cipher.DECRYPT_MODE, key, CloudFormat.nonce(i, isLast), aad).doFinal(sealed)
                } catch (e: GeneralSecurityException) {
                    throw CloudCryptoException("a chunk does not open", e)
                }
                val chunkFrom = i * chunk
                val a = maxOf(start, chunkFrom) - chunkFrom
                val b = minOf(endInclusive, chunkFrom + body.size - 1) - chunkFrom
                out.write(body, a.toInt(), (b - a + 1).toInt())
            }
            return out.toByteArray()
        } finally {
            key.fill(0)
        }
    }
}

/** `sha256` of [data], for a part's `x-amz-content-sha256`. */
internal fun sha256Hex(data: ByteArray, off: Int = 0, len: Int = data.size): String =
    MessageDigest.getInstance("SHA-256").also { it.update(data, off, len) }.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
