package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudKeys
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * Decrypted chunks of the one original that is open now (a video), in a folder of its own, `cache/cloud-open/<random>/` (design sections 3.3 and 4):
 * one file per chunk, at most [capBytes] in all; when more come in, the chunks **farthest from the playhead** go first. [close] deletes the folder (the
 * viewer moved on or closed); [sweep] deletes every such folder (app start, for a killed process; Stop using). The plain bytes live nowhere else on disk.
 */
class ChunkCache(root: File, private val capBytes: Long) : AutoCloseable {
    val dir: File = newFolder(root)
    private val sizes = HashMap<Long, Int>()
    private var total = 0L
    private var closed = false

    @Synchronized
    fun has(index: Long): Boolean = index in sizes

    /** The bytes held now. */
    @Synchronized
    fun bytes(): Long = total

    @Synchronized
    fun indexes(): Set<Long> = sizes.keys.toSet()

    /** Keeps [length] bytes of [plain] as chunk [index], then trims to the cap around [playhead] (the chunk just kept is never the one that goes). */
    @Synchronized
    fun put(index: Long, plain: ByteArray, length: Int, playhead: Long) {
        if (closed) return
        dir.mkdirs()
        val tmp = File(dir, "c$index.tmp")
        FileOutputStream(tmp).use { it.write(plain, 0, length) }
        if (!tmp.renameTo(file(index))) {
            tmp.delete()
            throw IOException("could not keep a chunk")
        }
        sizes.put(index, length)?.let { total -= it }
        total += length
        while (total > capBytes && sizes.size > 1) {
            val far = sizes.keys.filter { it != index }.maxByOrNull { abs(it - playhead) } ?: break
            file(far).delete()
            total -= sizes.remove(far) ?: 0
        }
    }

    /** Up to [length] bytes of chunk [index] from [offset] into [buffer]: how many, or -1 when the chunk is not here (never kept, or gone). */
    @Synchronized
    fun read(index: Long, offset: Int, buffer: ByteArray, at: Int, length: Int): Int {
        val size = sizes[index] ?: return -1
        if (offset >= size) return 0
        return RandomAccessFile(file(index), "r").use { f ->
            f.seek(offset.toLong())
            f.read(buffer, at, minOf(length, size - offset)).coerceAtLeast(0)
        }
    }

    private fun file(index: Long) = File(dir, "c$index")

    @Synchronized
    override fun close() {
        closed = true
        sizes.clear()
        total = 0
        dir.deleteRecursively()
    }

    companion object {
        /** The folder under the app's cache that holds what is open now. */
        const val DIR = "cloud-open"
        const val MAX_BYTES = 512L * 1024 * 1024

        /** Free space that is never used for it. */
        const val RESERVE_BYTES = 1L shl 30

        /** `min(512 MB, free space - 1 GB)`: what a video may hold now (it may be below what it needs: the caller refuses then). */
        fun capFor(freeBytes: Long): Long = minOf(MAX_BYTES, freeBytes - RESERVE_BYTES)

        /** A new folder of its own under [root], with a random name. */
        fun newFolder(root: File): File = File(root, CloudKeys.hex(com.markfoundry.gallery.vault.Rng.bytes(16)))

        /** Every folder of what was open (app start: a killed process left it; Stop using). */
        fun sweep(root: File) {
            root.deleteRecursively()
        }
    }
}
