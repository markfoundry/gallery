package com.markfoundry.sealedbucket.oracle.diff

import com.markfoundry.sealedbucket.oracle.backup.cloud.CloudFormat
import javax.crypto.Cipher

/** One changed object and what every opener must do with it: refuse it, or (a valid object no test expects to fail) open it to [plain]. */
class Tampered(val label: String, val kind: Int, val ikm: ByteArray, val id: ByteArray, val bytes: ByteArray, val plain: ByteArray? = null)

/**
 * The tamper catalogue of one sealed object ([sealed] is [c] sealed with [c]'s salt): a flipped bit in each header byte, in the block and in
 * each chunk (body and tag) and at random places; cuts at every chunk boundary; bytes added; chunks swapped or doubled; and forgeries made
 * with the object's own key that only the nonce and length rules catch: a wrong counter, the last flag dropped or set early, an empty last
 * chunk after a full one, another id in the associated data, a block that says too much or has dirt in its padding. Opening with a wrong
 * key, id or kind belongs here too.
 */
object Tamper {
    private const val H = CloudFormat.HEADER
    private const val T = CloudFormat.TAG

    fun catalogue(c: SealCase, sealed: ByteArray, g: Gen): List<Tampered> {
        val kind = c.kind
        val out = ArrayList<Tampered>()
        fun refuse(label: String, b: ByteArray) = out.add(Tampered(label, kind, c.ikm, c.id, b))
        fun flip(at: Int) = sealed.copyOf().also { it[at] = (it[at].toInt() xor (1 shl g.int(8))).toByte() }

        val start = CloudFormat.dataStart(kind)
        val chunk = CloudFormat.chunkSize(kind)
        val n = CloudFormat.chunkCount(c.plain.size.toLong(), chunk).toInt()
        fun chunkAt(i: Int) = CloudFormat.chunkStart(kind, i.toLong()).toInt()
        fun chunkEnd(i: Int) = minOf(sealed.size, chunkAt(i) + chunk + T)

        for (i in 0 until H) refuse("header byte $i flipped", flip(i))
        if (kind == CloudFormat.KIND_ORIGINAL) for (at in listOf(H, H + 1, H + 2, H + 1000, start - T, start - 1)) refuse("block byte ${at - H} flipped", flip(at))
        for (i in listOf(0, 1, n / 2, n - 2, n - 1).filter { it in 0 until n }.distinct()) {
            refuse("chunk $i first byte flipped", flip(chunkAt(i)))
            refuse("chunk $i tag byte flipped", flip(chunkEnd(i) - 1))
            if (chunkEnd(i) - chunkAt(i) > T + 2) refuse("chunk $i middle byte flipped", flip(chunkAt(i) + 1 + g.int(chunkEnd(i) - chunkAt(i) - T - 1)))
        }
        repeat(4) { val at = g.int(sealed.size); refuse("byte $at flipped", flip(at)) }

        val cuts = sortedSetOf(0, 1, H - 1, H, start - 1, start, start + T - 1, sealed.size - 1)
        for (i in 1 until n) cuts.addAll(listOf(chunkAt(i) - 1, chunkAt(i), chunkAt(i) + 1))
        for (cut in cuts.filter { it in 0 until sealed.size }) refuse("cut to $cut bytes", sealed.copyOf(cut))
        refuse("one byte added", sealed + g.bytes(1))
        refuse("a tag's worth added", sealed + g.bytes(T))
        refuse("the last chunk twice", sealed + sealed.copyOfRange(chunkAt(n - 1), sealed.size))
        if (n >= 2 && chunkEnd(1) - chunkAt(1) == chunk + T) {
            val b = sealed.copyOf()
            sealed.copyInto(b, chunkAt(1), chunkAt(0), chunkEnd(0))
            sealed.copyInto(b, chunkAt(0), chunkAt(1), chunkEnd(1))
            refuse("chunks 0 and 1 swapped", b)
            refuse("chunk 0 twice", sealed.copyOf(chunkEnd(0)) + sealed.copyOfRange(chunkAt(0), sealed.size))
        }

        // Forgeries with the object's own key.
        val salt = CloudFormat.parseHeader(sealed.copyOf(H), kind)
        val key = CloudFormat.objectKey(c.ikm, kind, c.id, salt)
        val header = sealed.copyOf(H)
        val aad = CloudFormat.aad(header, c.id)
        fun piece(i: Int) = c.plain.copyOfRange(minOf(c.plain.size, i * chunk), minOf(c.plain.size, (i + 1) * chunk))
        fun sealChunk(i: Int, counter: Long, last: Boolean, ad: ByteArray = aad) = CloudFormat.gcm(Cipher.ENCRYPT_MODE, key, CloudFormat.nonce(counter, last), ad).doFinal(piece(i))
        fun withChunk(i: Int, chunkBytes: ByteArray) = sealed.copyOf(chunkAt(i)) + chunkBytes + sealed.copyOfRange(chunkEnd(i), sealed.size)
        try {
            refuse("last chunk with the counter one higher", withChunk(n - 1, sealChunk(n - 1, n.toLong(), true)))
            refuse("last chunk without the last flag", withChunk(n - 1, sealChunk(n - 1, (n - 1).toLong(), false)))
            refuse("last chunk with another id in the associated data", withChunk(n - 1, sealChunk(n - 1, (n - 1).toLong(), true, CloudFormat.aad(header, flipId(c.id)))))
            if (n >= 2) {
                refuse("chunk 0 with the counter of chunk 1", withChunk(0, sealChunk(0, 1, false)))
                refuse("chunk 0 flagged last, the rest kept", withChunk(0, sealChunk(0, 0, true)))
                val early = sealed.copyOf(chunkAt(0)) + sealChunk(0, 0, true)
                // A full first chunk flagged last with the rest dropped is a valid shorter small object: every opener must open it the same.
                // An original's block says the size, so there it is refused.
                if (kind == CloudFormat.KIND_ORIGINAL) refuse("chunk 0 flagged last, the rest dropped", early)
                else out.add(Tampered("chunk 0 flagged last, the rest dropped (a valid shorter object)", kind, c.ikm, c.id, early, piece(0)))
            }
            if (c.plain.size >= chunk && c.plain.size % chunk == 0) {
                val empty = CloudFormat.gcm(Cipher.ENCRYPT_MODE, key, CloudFormat.nonce(n.toLong(), true), aad).doFinal(ByteArray(0))
                refuse("an empty last chunk after a full one", withChunk(n - 1, sealChunk(n - 1, (n - 1).toLong(), false)) + empty)
            }
            if (kind == CloudFormat.KIND_ORIGINAL) {
                val meta = c.meta ?: ByteArray(0)
                refuse("a block that says 2047 bytes", withBlock(c, header, meta, 2047))
                refuse("a block with dirt in its padding", withBlock(c, header, meta, meta.size, dirt = true))
                refuse("a block sealed with counter 1", withBlock(c, header, meta, meta.size, counter = 1))
            }
        } finally {
            key.fill(0)
        }

        out.add(Tampered("opened with another key", kind, flipId(c.ikm), c.id, sealed))
        out.add(Tampered("opened with another id", kind, c.ikm, flipId(c.id), sealed))
        val other = when (kind) {
            CloudFormat.KIND_ORIGINAL -> CloudFormat.KIND_THUMB
            CloudFormat.KIND_THUMB -> CloudFormat.KIND_INDEX
            else -> CloudFormat.KIND_THUMB
        }
        out.add(Tampered("opened as kind $other", other, c.ikm, c.id, sealed))
        if (kind == CloudFormat.KIND_SHARE) {
            // ShareSeal.open's own check: a link's key is 32 bytes, so one byte short or over is refused before anything opens.
            out.add(Tampered("opened with a 31-byte S", kind, c.ikm.copyOf(31), c.id, sealed))
            out.add(Tampered("opened with a 33-byte S", kind, c.ikm + byteArrayOf(0), c.id, sealed))
        }
        return out
    }

    private fun flipId(b: ByteArray) = b.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }

    /** The object with its block made again under the block's own key: [said] as the length field, padding [dirt]y, or another nonce. */
    private fun withBlock(c: SealCase, header: ByteArray, meta: ByteArray, said: Int, dirt: Boolean = false, counter: Long = 0): ByteArray {
        val plain = ByteArray(CloudFormat.META_PLAIN)
        plain[0] = (said ushr 8).toByte()
        plain[1] = said.toByte()
        meta.copyInto(plain, 2)
        if (dirt) plain[plain.size - 1] = 1
        val salt = header.copyOfRange(8, H)
        val key = CloudFormat.metaKey(c.ikm, CloudFormat.KIND_ORIGINAL, c.id, salt)
        try {
            val block = CloudFormat.gcm(Cipher.ENCRYPT_MODE, key, CloudFormat.nonce(counter, false), "gcb1/meta".toByteArray() + CloudFormat.aad(header, c.id)).doFinal(plain)
            val sealed = Oracle.seal(c, salt)
            return header + block + sealed.copyOfRange(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL), sealed.size)
        } finally {
            key.fill(0)
        }
    }
}
