package com.markfoundry.gallery.ml.smart

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Callable
import java.util.concurrent.ForkJoinPool
import java.util.zip.CRC32

/**
 * What identifies the file a vector was made from. [size] and [print] (a hash of the file name and its folder, see
 * [SmartPlanner.print]) apply the app's same-file rule (`data/SameFile`); [version] changes when the file is edited.
 */
data class PhotoKey(val id: Long, val size: Long, val version: Long, val print: Long)

/** One stored photo: its key, whether it has a vector, and the two marks (epoch ms, 0 = not set). */
data class StoredMeta(val key: PhotoKey, val hasVector: Boolean, val unreadableAtMs: Long, val missingSinceMs: Long)

/**
 * The Smart search index: one file, one record per photo, each a 512-number CLIP image vector in int8 with its own
 * scale (564 bytes a photo, so 60,000 photos take about 34 MB). Made on this phone, kept in the no-backup folder.
 *
 * Layout (little-endian): a [HEADER_BYTES] header (magic, [SCHEMA], dimension, record size, preprocessing version, the
 * SHA-256 of the image model), then records. Records are only appended; the last one for an id wins, and a tombstone
 * removes it. Each record ends with a CRC32 of the rest.
 * - A crash during an append leaves a partial or unfinished last record: a partial one is ignored and cut off before
 *   the next write, a record whose CRC fails is skipped (counted in [damagedRecords]).
 * - [compact] writes only the live records to `index.bin.tmp`, fsyncs it and renames it over the index, so the file is
 *   always the old one or the new one.
 * - A file from a newer schema is never written ([Opened.Newer]). A file made with another model or preprocessing
 *   holds vectors that cannot be compared with this model's: it is replaced by an empty index ([Opened.Ready.invalidated]).
 * - [search] reads the vectors through a read-only memory map, so they do not sit on the Java heap.
 * Pure Kotlin and java.nio: unit tested on the JVM. One instance per file and process; every method is thread-safe.
 */
class EmbeddingStore private constructor(private val file: File, private val modelId: ByteArray, private val pipeline: Int) {
    sealed interface Opened {
        /** [invalidated]: what was there could not be used (another model, a damaged header) and was replaced. */
        class Ready(val store: EmbeddingStore, val invalidated: Boolean) : Opened

        /** Made by a newer version of the app: left exactly as it is. */
        data object Newer : Opened
    }

    private class Entry(val meta: StoredMeta, val offset: Long)

    private val lock = Any()
    private val latest = HashMap<Long, Entry>()
    private var records = 0

    /** Records whose CRC failed when the file was read. */
    var damagedRecords = 0
        private set

    private var mapped: MappedByteBuffer? = null
    private var mappedLength = 0L
    private var liveOffsets: LongArray? = null
    private var liveIds: LongArray? = null

    val recordCount: Int get() = synchronized(lock) { records }
    val vectorCount: Int get() = synchronized(lock) { latest.values.count { it.meta.hasVector } }

    /** Every stored photo by id (a copy). */
    fun meta(): Map<Long, StoredMeta> = synchronized(lock) { latest.mapValues { it.value.meta } }

    fun bytesOnDisk(): Long = if (file.isFile) file.length() else 0L

    /** New or redone vectors (unit length; normalised again here to be safe). */
    fun put(items: List<Pair<PhotoKey, FloatArray>>) {
        if (items.isEmpty()) return
        val out = ArrayList<Pair<StoredMeta, SmartVectors.Quantized>>(items.size)
        for ((key, v) in items) {
            val unit = SmartVectors.normalized(v) ?: continue
            out += StoredMeta(key, hasVector = true, unreadableAtMs = 0, missingSinceMs = 0) to SmartVectors.quantize(unit)
        }
        append(out)
    }

    /** Photos that could not be read at [nowMs]: no vector, tried again after a while. */
    fun markUnreadable(keys: List<PhotoKey>, nowMs: Long) {
        append(keys.map { StoredMeta(it, hasVector = false, unreadableAtMs = nowMs, missingSinceMs = 0) to EMPTY })
    }

    /** Sets (or with 0 clears) when each stored photo was first missed. Unknown ids are ignored. */
    fun setMissing(since: Map<Long, Long>) {
        val out = ArrayList<Pair<StoredMeta, SmartVectors.Quantized>>()
        synchronized(lock) {
            reading { raf ->
                for ((id, ms) in since) {
                    val e = latest[id] ?: continue
                    if (e.meta.missingSinceMs == minuteMs(ms)) continue
                    out += e.meta.copy(missingSinceMs = ms) to readVector(e, raf)
                }
            }
        }
        append(out)
    }

    /** The same file under a new id (MediaStore renumbered it): its vector moves, nothing is redone. */
    fun rekey(moves: List<Pair<Long, PhotoKey>>) {
        val out = ArrayList<Pair<StoredMeta, SmartVectors.Quantized>>()
        val gone = ArrayList<Long>()
        synchronized(lock) {
            reading { raf ->
                for ((old, key) in moves) {
                    val e = latest[old] ?: continue
                    out += StoredMeta(key, e.meta.hasVector, e.meta.unreadableAtMs, 0) to readVector(e, raf)
                    if (old != key.id) gone += old
                }
            }
        }
        append(out + gone.map { tombstone(it) })
    }

    fun forget(ids: Collection<Long>) {
        val known = synchronized(lock) { ids.filter { it in latest } }
        append(known.map { tombstone(it) })
    }

    /** Compacts when at least [minDead] records (and a quarter of all) are superseded or removed. */
    fun compactIfWorthIt(minDead: Int = COMPACT_MIN_DEAD): Boolean {
        val worth = synchronized(lock) {
            val dead = records - latest.size
            dead >= minDead && dead * 4 >= records
        }
        if (worth) compact()
        return worth
    }

    /** Rewrites the file with only the live records (temp file, fsync, rename). */
    fun compact() = synchronized(lock) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val entries = latest.values.sortedBy { it.offset }
        reading { raf ->
            FileOutputStream(tmp).use { out ->
                val ch = out.channel
                ch.write(header())
                val buf = ByteBuffer.allocate(RECORD_BYTES * 256).order(ByteOrder.LITTLE_ENDIAN)
                for (e in entries) {
                    if (buf.remaining() < RECORD_BYTES) flush(ch, buf)
                    encode(buf, e.meta, readVector(e, raf))
                }
                flush(ch, buf)
                ch.force(true)
            }
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("EmbeddingStore.compact: could not replace the index")
        }
        records = 0
        latest.clear()
        damagedRecords = 0
        unmap()
        readAll()
    }

    /** "Delete the index": the file goes; this store is empty and can be written again. */
    fun delete() = synchronized(lock) {
        unmap()
        latest.clear()
        records = 0
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    fun close() = synchronized(lock) { unmap() }

    /** The stored direction of [id] (dequantised, unit length), or null. */
    fun vector(id: Long): FloatArray? = synchronized(lock) {
        val e = latest[id]?.takeIf { it.meta.hasVector } ?: return null
        reading { SmartVectors.dequantize(readVector(e, it)) }
    }

    /**
     * The [k] stored photos closest to the unit vector [query] by cosine, best first, among those [allowed] accepts
     * (checked only for a score that would make the list). Brute force over the memory map, split over [threads].
     */
    fun search(
        query: FloatArray,
        k: Int,
        allowed: ((Long) -> Boolean)? = null,
        threads: Int = 1,
        minPerThread: Int = MIN_PER_THREAD,
    ): List<SmartHit> {
        require(query.size == SmartVectors.DIM) { "EmbeddingStore.search: query has ${query.size} numbers" }
        val (buffer, offsets, ids) = synchronized(lock) { snapshot() } ?: return emptyList()
        val parts = threads.coerceIn(1, maxOf(1, offsets.size / minPerThread))
        if (parts == 1) return scan(buffer, offsets, ids, 0, offsets.size, query, k, allowed).sorted()
        val step = (offsets.size + parts - 1) / parts
        val tasks = (0 until parts).map { p ->
            Callable { scan(buffer, offsets, ids, p * step, minOf(offsets.size, (p + 1) * step), query, k, allowed) }
        }
        val all = TopK(k)
        for (f in ForkJoinPool.commonPool().invokeAll(tasks)) all.addAll(f.get())
        return all.sorted()
    }

    private fun scan(
        buffer: ByteBuffer, offsets: LongArray, ids: LongArray, from: Int, to: Int,
        query: FloatArray, k: Int, allowed: ((Long) -> Boolean)?,
    ): TopK {
        val top = TopK(k)
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val v = ByteArray(SmartVectors.DIM)
        for (i in from until to) {
            val off = offsets[i].toInt()
            val scale = b.getFloat(off + SCALE_AT)
            b.position(off + VECTOR_AT)
            b.get(v, 0, SmartVectors.DIM)
            var s0 = 0f
            var s1 = 0f
            var s2 = 0f
            var s3 = 0f
            var j = 0
            while (j < SmartVectors.DIM) {
                s0 += query[j] * v[j]
                s1 += query[j + 1] * v[j + 1]
                s2 += query[j + 2] * v[j + 2]
                s3 += query[j + 3] * v[j + 3]
                j += 4
            }
            val score = (s0 + s1 + s2 + s3) * scale
            if (score > top.threshold && (allowed == null || allowed(ids[i]))) top.offer(ids[i], score)
        }
        return top
    }

    /** The map over the whole file and the live vector records; remapped only when the file has grown. */
    private fun snapshot(): Triple<ByteBuffer, LongArray, LongArray>? {
        if (!file.isFile) return null
        val length = file.length()
        if (mapped == null || mappedLength != length) {
            mapped = RandomAccessFile(file, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, length) }
            mappedLength = length
        }
        if (liveOffsets == null) {
            val live = latest.values.filter { it.meta.hasVector }.sortedBy { it.offset }
            liveOffsets = LongArray(live.size) { live[it].offset }
            liveIds = LongArray(live.size) { live[it].meta.key.id }
        }
        return Triple(mapped!!, liveOffsets!!, liveIds!!)
    }

    private fun unmap() {
        mapped = null
        mappedLength = 0
        liveOffsets = null
        liveIds = null
    }

    private fun append(items: List<Pair<StoredMeta, SmartVectors.Quantized>>) {
        if (items.isEmpty()) return
        synchronized(lock) {
            val length = file.length()
            val usable = HEADER_BYTES + (length - HEADER_BYTES).coerceAtLeast(0) / RECORD_BYTES * RECORD_BYTES
            RandomAccessFile(file, "rw").use { raf ->
                // A partial record left by a crash is cut off, so every record stays on its boundary.
                if (usable != length) raf.setLength(usable)
                val ch = raf.channel
                ch.position(usable)
                val buf = ByteBuffer.allocate(RECORD_BYTES * minOf(items.size, 256)).order(ByteOrder.LITTLE_ENDIAN)
                var offset = usable
                for ((meta, q) in items) {
                    if (buf.remaining() < RECORD_BYTES) flush(ch, buf)
                    encode(buf, meta, q)
                    records++
                    if (q === TOMB) {
                        latest.remove(meta.key.id)
                    } else {
                        val m = meta.copy(unreadableAtMs = minuteMs(meta.unreadableAtMs), missingSinceMs = minuteMs(meta.missingSinceMs))
                        latest[m.key.id] = Entry(m, offset)
                    }
                    offset += RECORD_BYTES
                }
                flush(ch, buf)
                ch.force(false)
            }
            liveOffsets = null
            liveIds = null
        }
    }

    private fun tombstone(id: Long) = StoredMeta(PhotoKey(id, 0, 0, 0), false, 0, 0) to TOMB

    private fun flush(ch: FileChannel, buf: ByteBuffer) {
        buf.flip()
        while (buf.hasRemaining()) ch.write(buf)
        buf.clear()
    }

    private fun encode(buf: ByteBuffer, meta: StoredMeta, q: SmartVectors.Quantized) {
        val start = buf.position()
        val k = meta.key
        buf.putLong(k.id).putLong(k.size).putLong(k.version).putLong(k.print)
        val flags = when {
            q === TOMB -> FLAG_TOMBSTONE
            !meta.hasVector -> FLAG_NO_VECTOR
            else -> 0
        }
        buf.putInt(flags)
        buf.putInt((meta.unreadableAtMs / MINUTE).toInt())
        buf.putInt((meta.missingSinceMs / MINUTE).toInt())
        buf.putFloat(if (flags == 0) q.scale else 0f)
        if (flags == 0) buf.put(q.values) else buf.put(ByteArray(SmartVectors.DIM))
        val crc = CRC32()
        crc.update(buf.array(), buf.arrayOffset() + start, CRC_AT)
        buf.putInt(crc.value.toInt())
    }

    private inline fun <T> reading(block: (RandomAccessFile) -> T): T = RandomAccessFile(file, "r").use(block)

    private fun readVector(e: Entry, raf: RandomAccessFile): SmartVectors.Quantized {
        if (!e.meta.hasVector) return EMPTY
        val b = ByteArray(SmartVectors.DIM + 4)
        raf.seek(e.offset + SCALE_AT)
        raf.readFully(b)
        val scale = ByteBuffer.wrap(b, 0, 4).order(ByteOrder.LITTLE_ENDIAN).float
        return SmartVectors.Quantized(scale, b.copyOfRange(4, 4 + SmartVectors.DIM))
    }

    /** Reads every record of a file whose header is already known to be ours. */
    private fun readAll() {
        val length = file.length()
        val count = ((length - HEADER_BYTES).coerceAtLeast(0) / RECORD_BYTES).toInt()
        RandomAccessFile(file, "r").use { raf ->
            val ch = raf.channel
            ch.position(HEADER_BYTES.toLong())
            val chunk = ByteBuffer.allocate(RECORD_BYTES * 512).order(ByteOrder.LITTLE_ENDIAN)
            var i = 0
            val crc = CRC32()
            while (i < count) {
                chunk.clear()
                val n = minOf(512, count - i)
                chunk.limit(n * RECORD_BYTES)
                while (chunk.hasRemaining()) if (ch.read(chunk) < 0) break
                for (r in 0 until n) {
                    val base = r * RECORD_BYTES
                    crc.reset()
                    crc.update(chunk.array(), base, CRC_AT)
                    val offset = HEADER_BYTES + (i + r).toLong() * RECORD_BYTES
                    records++
                    if (crc.value.toInt() != chunk.getInt(base + CRC_AT)) {
                        damagedRecords++
                        continue
                    }
                    val id = chunk.getLong(base)
                    val flags = chunk.getInt(base + FLAGS_AT)
                    if (flags and FLAG_TOMBSTONE != 0) {
                        latest.remove(id)
                        continue
                    }
                    val key = PhotoKey(id, chunk.getLong(base + 8), chunk.getLong(base + 16), chunk.getLong(base + 24))
                    val meta = StoredMeta(
                        key,
                        hasVector = flags and FLAG_NO_VECTOR == 0,
                        unreadableAtMs = chunk.getInt(base + FLAGS_AT + 4).toLong() * MINUTE,
                        missingSinceMs = chunk.getInt(base + FLAGS_AT + 8).toLong() * MINUTE,
                    )
                    latest[id] = Entry(meta, offset)
                }
                i += n
            }
        }
    }

    private fun header(): ByteBuffer = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(MAGIC)
        putInt(SCHEMA)
        putInt(SmartVectors.DIM)
        putInt(RECORD_BYTES)
        putInt(pipeline)
        putInt(0)
        put(modelId)
        // The rest of the 64 bytes stay zero (reserved); write all of them.
        position(0)
    }

    private fun writeEmpty() {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.channel.write(header())
            out.channel.force(true)
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("EmbeddingStore: could not create the index")
        }
    }

    companion object {
        const val SCHEMA = 1
        const val HEADER_BYTES = 64

        // id, size, version, print (8 each), flags, unreadable minute, missing minute (4 each), scale, vector, CRC32.
        private const val FLAGS_AT = 32
        private const val SCALE_AT = 44
        private const val VECTOR_AT = 48
        private const val CRC_AT = VECTOR_AT + SmartVectors.DIM
        const val RECORD_BYTES = CRC_AT + 4

        private const val FLAG_TOMBSTONE = 1
        private const val FLAG_NO_VECTOR = 2
        private const val MINUTE = 60_000L
        private const val COMPACT_MIN_DEAD = 2_000
        private const val MIN_PER_THREAD = 4_096
        private val MAGIC = byteArrayOf('S'.code.toByte(), 'M'.code.toByte(), 'S'.code.toByte(), 'I'.code.toByte())
        private val EMPTY = SmartVectors.Quantized(0f, ByteArray(SmartVectors.DIM))
        private val TOMB = SmartVectors.Quantized(0f, ByteArray(SmartVectors.DIM))

        private fun minuteMs(ms: Long) = ms / MINUTE * MINUTE

        private fun hexBytes(hex: String): ByteArray {
            require(hex.length == 64) { "EmbeddingStore: model id must be a SHA-256 in hex" }
            return ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        /**
         * Opens (or creates) the index at [file] for the image model whose SHA-256 is [modelSha256] and preprocessing
         * [pipeline]. Throws IOException only when the folder cannot be written.
         */
        fun open(file: File, modelSha256: String, pipeline: Int): Opened {
            val model = hexBytes(modelSha256)
            val store = EmbeddingStore(file, model, pipeline)
            if (!file.isFile) {
                store.writeEmpty()
                return Opened.Ready(store, invalidated = false)
            }
            val head = ByteArray(HEADER_BYTES)
            val read = RandomAccessFile(file, "r").use { raf -> if (raf.length() >= HEADER_BYTES) raf.read(head) else -1 }
            val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val ours = read == HEADER_BYTES && head.copyOf(4).contentEquals(MAGIC)
            if (ours && h.getInt(4) > SCHEMA) return Opened.Newer
            val same = ours && h.getInt(4) == SCHEMA && h.getInt(8) == SmartVectors.DIM && h.getInt(12) == RECORD_BYTES &&
                h.getInt(16) == pipeline && head.copyOfRange(24, 56).contentEquals(model)
            if (!same) {
                store.writeEmpty()
                return Opened.Ready(store, invalidated = true)
            }
            synchronized(store.lock) { store.readAll() }
            return Opened.Ready(store, invalidated = false)
        }
    }
}
