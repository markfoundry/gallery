package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CoreKit
import com.markfoundry.gallery.backup.cloud.RangedAnswer
import com.markfoundry.gallery.backup.cloud.SealingOutputStream
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher

/** Originals as a backup writes them, for the library and restore tests: an id of the test's own, the entry of a video, the sealed object. */
object OriginalKit {
    fun id(n: Int) = "%064x".format(n)

    fun entry(idHex: String, size: Long) = CloudEntry(idHex, "IMG_1.jpg", "DCIM/Camera/", "video/mp4", size, 1_700_000_000_000, 0, 0, 0, false, null, false, 1_735_300_000_000)

    /** An original of [plain] exactly as a backup writes it: header, sealed block, sealed chunks. */
    fun seal(master: ByteArray, idHex: String, plain: ByteArray): ByteArray {
        val id = CloudKeys.fromHex(idHex)!!
        val fresh = CloudFormat.fresh(master, CloudFormat.KIND_ORIGINAL, id)
        val block = CloudFormat.sealMeta(master, id, fresh.header, entry(idHex, plain.size.toLong()).blockJson())
        val out = ByteArrayOutputStream()
        SealingOutputStream(out, fresh.key, fresh.header, id, block, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL), plain.size.toLong()).apply {
            write(plain)
            finishStream()
        }
        return out.toByteArray()
    }
}

/**
 * A 4 GiB-sized original that exists only as a rule: chunk `i` is made and sealed (with a fixed salt, `CloudFormat.withSalt`) when a range asks for it,
 * so a test reads any part of it without the object, or its content, ever being in memory.
 */
class SyntheticOriginal(master: ByteArray, idHex: String, val size: Long) : RangeFetch {
    private val id = CloudKeys.fromHex(idHex)!!
    private val fresh = CoreKit.withSalt(master, CloudFormat.KIND_ORIGINAL, id, ByteArray(CloudFormat.SALT) { 7 })
    private val head = fresh.header + CloudFormat.sealMeta(master, id, fresh.header, OriginalKit.entry(idHex, size).blockJson())
    private val aad = CloudFormat.aad(fresh.header, id)
    private val c = CloudChunks.CHUNK
    val objectLength = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, size)
    private val count = CloudFormat.chunkCount(size, c)
    val asked = java.util.concurrent.CopyOnWriteArrayList<Pair<Long, Long>>()

    /** Chunk [i]'s content: a pattern of its index, so a chunk read in the wrong place does not match. */
    fun plain(i: Long): ByteArray = ByteArray(if (i == count - 1) (size - i * c).toInt() else c) { j -> (j * 7 + i * 13 + (i ushr 7)).toByte() }

    private fun sealed(i: Long): ByteArray = CloudFormat.gcm(Cipher.ENCRYPT_MODE, fresh.key, CloudFormat.nonce(i, i == count - 1), aad).doFinal(plain(i))

    override fun fetch(from: Long, toInclusive: Long): RangedAnswer {
        asked += from to toInclusive
        val out = ByteArrayOutputStream()
        if (from < head.size) {
            out.write(head, from.toInt(), (minOf(toInclusive + 1, head.size.toLong()) - from).toInt())
        } else {
            val step = c + CloudFormat.TAG.toLong()
            val first = (from - head.size) / step
            val last = minOf(count - 1, (toInclusive - head.size) / step)
            val start = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, first)
            val buf = ByteArrayOutputStream()
            for (i in first..last) buf.write(sealed(i))
            val bytes = buf.toByteArray()
            out.write(bytes, (from - start).toInt(), (minOf(toInclusive, objectLength - 1) - from + 1).toInt())
        }
        return RangedAnswer(206, "bytes $from-$toInclusive/$objectLength", out.toByteArray())
    }
}
