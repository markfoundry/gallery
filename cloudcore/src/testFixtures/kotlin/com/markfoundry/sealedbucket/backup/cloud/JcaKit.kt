package com.markfoundry.sealedbucket.backup.cloud

import java.io.InputStream
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The format's JCA pieces as the app shipped them before the Rust swap (the same code as `:cloudcore-oracle`, which fixtures cannot take), for
 * what the fixtures must do apart from the Rust layer: seal with a salt they choose (a 4 GiB original made a chunk at a time) and read what a
 * run wrote with a second implementation, so an engine test checks Rust's bytes instead of Rust agreeing with itself. JcaKitTest holds it
 * byte for byte to the oracle. Test fixtures: only a debug build holds them, never a release.
 */
object JcaKit {
    private const val NONCE = 12

    /** A header and the key that goes with it. */
    class Fresh(val header: ByteArray, val key: ByteArray)

    fun withSalt(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): Fresh = Fresh(CloudFormat.header(kind, salt), objectKey(ikm, kind, id, salt))

    fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray =
        hkdfSha256(ikm, salt, "gcb1/obj".toByteArray() + byteArrayOf(kind.toByte()) + id, 32)

    fun metaKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray =
        hkdfSha256(ikm, salt, "gcb1/meta".toByteArray() + byteArrayOf(kind.toByte()) + id, 32)

    fun nonce(counter: Long, last: Boolean): ByteArray = ByteArray(NONCE).also {
        for (i in 0 until 8) it[10 - i] = (counter ushr (8 * i)).toByte()
        it[11] = if (last) 1 else 0
    }

    fun aad(header: ByteArray, id: ByteArray): ByteArray = "gcb1".toByteArray() + header.copyOf(CloudFormat.HEADER) + id

    fun gcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").also {
            it.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(CloudFormat.TAG * 8, nonce))
            it.updateAAD(aad)
        }

    /** An original's metadata block: [json] padded to [CloudFormat.META_PLAIN] bytes, sealed under its own key. */
    fun sealMeta(ikm: ByteArray, id: ByteArray, header: ByteArray, json: ByteArray): ByteArray {
        require(json.size <= CloudFormat.META_PLAIN - 2) { "metadata too long" }
        val plain = ByteArray(CloudFormat.META_PLAIN)
        plain[0] = (json.size ushr 8).toByte()
        plain[1] = json.size.toByte()
        json.copyInto(plain, 2)
        val key = metaKey(ikm, CloudFormat.KIND_ORIGINAL, id, header.copyOfRange(8, CloudFormat.HEADER))
        try {
            return gcm(Cipher.ENCRYPT_MODE, key, ByteArray(NONCE), "gcb1/meta".toByteArray() + aad(header, id)).doFinal(plain)
        } finally {
            key.fill(0)
        }
    }

    /** Decrypts an object's chunks from [input] (positioned at the first chunk). A cut, changed or reordered stream throws [CloudCryptoException]. */
    class Opening(private val input: InputStream, private val key: ByteArray, header: ByteArray, id: ByteArray, chunk: Int) : InputStream() {
        private val raw = ByteArray(chunk + CloudFormat.TAG + 1)
        private val plain = ByteArray(chunk)
        private val aad = aad(header, id)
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
            // No writer ends an object with an empty last chunk after a full one: only an empty content is one empty chunk, and that is the first.
            if (last && size == CloudFormat.TAG && counter > 0) throw CloudCryptoException("the last chunk is empty")
            try {
                have = gcm(Cipher.DECRYPT_MODE, key, nonce(counter, last), aad).doFinal(raw, 0, size, plain, 0)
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
}
