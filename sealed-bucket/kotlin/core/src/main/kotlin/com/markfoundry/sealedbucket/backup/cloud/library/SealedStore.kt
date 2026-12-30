package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.BitSet
import java.util.concurrent.atomic.AtomicLong

/**
 * Originals opened from the bucket, kept on this phone **sealed** (docs/CLOUD_BACKUP.md section 13.9): the bucket's own bytes of `o/<id>`, never
 * decrypted on the disk. Each object is a sparse file `<root>/<stamp>/<id>` holding exactly the bytes of the object at exactly their offsets (the
 * 2,088-byte head, then chunks of [CloudChunks.CHUNK] + 16 bytes), with a coverage map `<id>.map` beside it (which chunks are there). The map is only a
 * hint: a chunk is believed only after its tag passes when it is read ([CloudChunks]), so a torn write, a changed byte or a file Android took back is a
 * miss, never a wrong byte. A chunk is written only after its tag passed; the data first, then the map (beside, then renamed).
 *
 * One small index `<root>/<stamp>/index` holds, per object, its date taken, when it was last opened and its bytes ([CachePolicy.Kept]), written
 * beside and renamed. What is kept follows [CachePolicy]: up to a day after the last open, a week for what was taken in the last week, at most the
 * owner's cap and never the last gigabyte of free space; an object open now ([open]) never goes. A write that does not fit is not kept.
 *
 * The root is under the app's cache: Android may take any of it back, and a missing file is a miss. No periodic work: [sweep] runs at app start
 * ([sweepAll]), after a write and when a library is opened. Stop using ([forgetAll]) and "Clear saved copies" ([clearAll]) take every stamp's copies.
 */
@SealedBucketInternal
class SealedStore(
    /** `cache/cloud-media`: one folder per stamp under it (another key or place: another folder, removed when a library visit claims its own, [dropOthers]). */
    private val root: File,
    private val stamp: String,
    /** The owner's cap now ([CachePolicy.CAP_CHOICES]). */
    private val capBytes: () -> Long,
    /** The free space of the cache folder's volume now. */
    private val freeBytes: () -> Long,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: CoreLog = CoreLog.None,
) {
    private val dir = File(root, stamp)
    private val objects = HashMap<String, Obj>()
    private val opens = HashMap<String, Int>()
    private var loaded = false

    /**
     * Forgotten ([forgetAll], [dropOthers]): it keeps nothing, writes nothing and deletes nothing from here on, so a lease closed later cannot put a
     * forgotten index back, and an old viewer of it cannot delete what a new store of the same stamp (the same bucket and code set up again) keeps.
     */
    @Volatile private var dead = false

    /** The index on disk is behind what is kept (an object came or went, one was opened): only then is it written again. */
    private var dirty = false

    /** What is kept of one object: [head] (the 2,088 bytes are there), [chunks] (which chunks are there), and the index's fields. */
    private class Obj(val id: String, val objectLength: Long, var takenMs: Long, var lastAccessMs: Long) {
        val chunkCount: Long = CloudFormat.chunkCount(CloudFormat.plainLength(CloudFormat.KIND_ORIGINAL, objectLength), CloudChunks.CHUNK)
        var head = false
        val chunks = BitSet()

        /** The bytes this object holds on the phone: counted from the map, never from the file's length (it is sparse: chunk 4096 alone reads as 4 GiB). */
        fun bytes(): Long {
            var n = if (head) CloudChunks.HEAD.toLong() else 0L
            var i = chunks.nextSetBit(0)
            while (i >= 0) {
                n += sealedLength(objectLength, i.toLong())
                i = chunks.nextSetBit(i + 1)
            }
            return n
        }

        fun kept(): CachePolicy.Kept = CachePolicy.Kept(id, takenMs, lastAccessMs, bytes())
    }

    // ------------------------------------------------------------------------------------------------------------- reading

    /** The head of [id] as kept, or null (none, cut, or taken back by Android: a miss). Counts as an open of it. */
    @Synchronized
    fun head(id: String, objectLength: Long): ByteArray? {
        load()
        val o = objects[id]?.takeIf { it.head && it.objectLength == objectLength } ?: return null
        val bytes = readAt(o, 0, CloudChunks.HEAD) ?: return null.also { forgetLocked(id) }
        touch(o)
        return bytes
    }

    /** A head of [id], an object of [objectLength] bytes, is kept (no read of it). */
    @Synchronized
    fun hasHead(id: String, objectLength: Long): Boolean {
        load()
        return objects[id]?.let { it.head && it.objectLength == objectLength } == true
    }

    /** Chunk [index] of [id] is kept (the map says so: its tag is what decides). */
    @Synchronized
    fun has(id: String, index: Long): Boolean {
        load()
        return objects[id]?.let { index in 0 until it.chunkCount && it.chunks[index.toInt()] } == true
    }

    /**
     * The sealed bytes of chunk [index] of [id], exactly its length, or null when it is not kept or its bytes are not there any more (the map is
     * corrected). The caller opens it; one whose tag fails is [dropChunk]ped.
     */
    fun chunk(id: String, index: Long): ByteArray? {
        val o = synchronized(this) { objects[id]?.takeIf { has(id, index) } } ?: return null
        val start = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, index)
        val bytes = readAt(o, start, sealedLength(o.objectLength, index))
        if (bytes == null) dropChunk(id, index)
        return bytes
    }

    /** [length] bytes of [o]'s file at [position] (a Long: past 2^31 for a big video), or null when the file is gone or shorter. */
    private fun readAt(o: Obj, position: Long, length: Int): ByteArray? = try {
        RandomAccessFile(dataFile(o.id), "r").use { f ->
            val buf = ByteBuffer.allocate(length)
            val ch = f.channel
            while (buf.hasRemaining()) {
                if (ch.read(buf, position + buf.position()) < 0) return null
            }
            buf.array()
        }
    } catch (_: IOException) {
        null
    }

    // ------------------------------------------------------------------------------------------------------------- writing

    /**
     * Keeps [head] (the object's first [CloudChunks.HEAD] bytes, its block opened by the caller) as the head of [id], an object of [objectLength]
     * bytes taken at [takenMs]. Whatever was kept of [id] before goes first: its chunks belong to the head they were sealed under. False: not kept.
     */
    @Synchronized
    fun putHead(id: String, head: ByteArray, objectLength: Long, takenMs: Long): Boolean {
        load()
        require(head.size == CloudChunks.HEAD && objectLength >= CloudChunks.HEAD)
        forgetLocked(id)
        if (!admit(id, head.size.toLong())) return false
        val o = Obj(id, objectLength, takenMs, now())
        if (!write(o, 0, head, 0, head.size)) return false
        o.head = true
        objects[id] = o
        dirty = true
        if (!saveMap(o)) return false.also { forgetLocked(id) }
        saveIndex()
        return true
    }

    /**
     * Keeps the sealed chunk [index] of [id] ([length] bytes of [sealed] from [offset]; its tag passed already). False when it is not kept: no head is
     * kept for [id], the length is not that chunk's, or it does not fit ([CachePolicy.admit]).
     */
    @Synchronized
    fun putChunk(id: String, index: Long, sealed: ByteArray, offset: Int, length: Int): Boolean {
        load()
        val o = objects[id]?.takeIf { it.head } ?: return false
        if (index !in 0 until o.chunkCount || length != sealedLength(o.objectLength, index)) return false
        if (o.chunks[index.toInt()]) return true
        if (!admit(id, length.toLong())) return false
        if (!write(o, CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, index), sealed, offset, length)) return false
        o.chunks.set(index.toInt())
        if (!saveMap(o)) dropLocked(o, index)
        return true
    }

    /** A kept chunk that did not open (changed on the phone, cut): forgotten, so it is asked of the bucket again. */
    @Synchronized
    fun dropChunk(id: String, index: Long) {
        val o = objects[id] ?: return
        dropLocked(o, index)
    }

    /**
     * [dropChunk], from a reader that opened chunk [index] under the head whose first [CloudFormat.HEADER] bytes are [header]: only while that head is
     * still the one kept. A reader holding an older head (the object was read again under a new one meanwhile) fails on the new head's chunks, which
     * are good: they stay.
     */
    @Synchronized
    fun dropChunk(id: String, index: Long, header: ByteArray) {
        val o = objects[id] ?: return
        val kept = readAt(o, 0, CloudFormat.HEADER)
        if (kept != null && !kept.contentEquals(header)) return
        dropLocked(o, index)
    }

    private fun dropLocked(o: Obj, index: Long) {
        if (index !in 0 until o.chunkCount || !o.chunks[index.toInt()]) return
        o.chunks.clear(index.toInt())
        if (!saveMap(o)) forgetLocked(o.id)
    }

    /** Everything kept of [id] goes (its head no longer opens, or the bucket's object was made again under another salt). */
    @Synchronized
    fun forget(id: String) {
        load()
        if (forgetLocked(id)) saveIndex()
    }

    private fun forgetLocked(id: String): Boolean {
        val had = objects.remove(id) != null
        if (had) dirty = true
        if (!dead) {
            dataFile(id).delete()
            mapFile(id).delete()
        }
        return had
    }

    /** Whether [incoming] more bytes of [id] fit; the objects [CachePolicy.admit] names go first. [id] counts as open (it is being written). */
    private fun admit(id: String, incoming: Long): Boolean {
        val kept = objects.values.map { it.kept() }
        val saved = kept.sumOf { it.bytes }
        val cap = CachePolicy.capFor(capBytes(), saved, freeBytes())
        val a = CachePolicy.admit(incoming, kept, opens.keys + id, cap, now())
        if (!a.admitted) return false
        if (a.evict.isNotEmpty()) {
            a.evict.forEach(::forgetLocked)
            saveIndex()
        }
        return true
    }

    private fun write(o: Obj, position: Long, bytes: ByteArray, offset: Int, length: Int): Boolean = if (dead) false else try {
        writing?.invoke()
        dir.mkdirs()
        val file = dataFile(o.id)
        val made = !file.exists()
        RandomAccessFile(file, "rw").use { f ->
            val buf = ByteBuffer.wrap(bytes, offset, length)
            val ch = f.channel
            var at = position
            while (buf.hasRemaining()) at += ch.write(buf, at)
        }
        // Forgotten while it ran (Stop using: its folder moved aside meanwhile, and made again here): what this write made goes, and that folder
        // with it when nothing else is in it. A file it did not make may be a new store's of the same stamp: it stays.
        if (dead) {
            if (made) file.delete()
            dir.delete()
            false
        } else {
            true
        }
    } catch (_: IOException) {
        // A full or failing cache only costs a request next time.
        false
    }

    // ------------------------------------------------------------------------------------------------------------- open objects, sweeps

    /** [id] is open now (a viewer shows it, a video plays it): it never goes until the lease is closed, and it counts as opened now. */
    @Synchronized
    fun open(id: String): AutoCloseable {
        load()
        opens[id] = (opens[id] ?: 0) + 1
        objects[id]?.let(::touch)
        var closed = false
        return AutoCloseable {
            synchronized(this) {
                if (closed) return@AutoCloseable
                closed = true
                val n = (opens[id] ?: 1) - 1
                if (n <= 0) opens.remove(id) else opens[id] = n
                objects[id]?.let(::touch)
                sweepLocked()
            }
        }
    }

    /** What has expired goes, and the store comes back under its cap (never an open object); files no index names go. */
    @Synchronized
    fun sweep() {
        load()
        sweepLocked()
    }

    private fun sweepLocked() {
        clampLocked()
        val kept = objects.values.map { it.kept() }
        val cap = CachePolicy.capFor(capBytes(), kept.sumOf { it.bytes }, freeBytes())
        val gone = CachePolicy.toEvict(kept, opens.keys, cap, now())
        gone.forEach(::forgetLocked)
        // Written only when something changed: a lease closed on an object the store does not keep rewrites nothing.
        if (dirty) saveIndex()
        if (gone.isNotEmpty()) log.d(TAG, "sweep: ${gone.size} went, ${objects.size} kept")
    }

    /** [o] was opened now. */
    private fun touch(o: Obj) {
        o.lastAccessMs = now()
        dirty = true
    }

    /**
     * A last open after now (a clock that ran ahead, then was set back) becomes now, and is written back: otherwise a copy opened under the wrong time
     * would be kept for as long as the clock was ahead.
     */
    private fun clampLocked() {
        val t = now()
        for (o in objects.values) if (o.lastAccessMs > t) {
            o.lastAccessMs = t
            dirty = true
        }
    }

    /** Every original this store keeps goes; it keeps again from the next open. What is open now reads from the bucket from here on. Blocking. */
    fun clear() {
        val trash = trashIn(root)
        emptyInto(trash)
        trash.deleteRecursively()
    }

    /**
     * Under this store's lock only (never the registry's): it keeps nothing, and its folder, if a write made it again after it was set aside, is
     * moved into [trash] under a name of its own (the caller deletes it after letting go of its locks). A forgotten store ([dead], marked under the
     * registry's lock) moves nothing.
     */
    @Synchronized
    private fun emptyInto(trash: File) {
        // A forgotten store moves nothing: its folder was set aside when it was forgotten, and the one there now may be a new store's.
        if (!dead && dir.exists()) {
            trash.mkdirs()
            if (!dir.renameTo(File(trash, stamp + "-" + moves.incrementAndGet()))) dir.deleteRecursively()
        }
        objects.clear()
        loaded = true
        dirty = false
    }

    @Synchronized
    fun saved(): SavedCopies {
        load()
        return savedLocked()
    }

    /** What is kept now, for the counts the screens show: what is past its time goes first (never an open object), as at a [sweep]. */
    @Synchronized
    fun sweptSaved(): SavedCopies {
        load()
        sweepLocked()
        return savedLocked()
    }

    private fun savedLocked() = SavedCopies(objects.values.count { it.head }, objects.values.sumOf { it.bytes() })

    // ------------------------------------------------------------------------------------------------------------- the files

    private fun dataFile(id: String) = File(dir, id)

    private fun mapFile(id: String) = File(dir, "$id$MAP")

    private fun indexFile() = File(dir, INDEX)

    /** The map of [o]: its length, its head, and a bit per chunk. Written beside and renamed. False when it could not be. */
    private fun saveMap(o: Obj): Boolean {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeInt(MAP_MAGIC)
            d.writeLong(o.objectLength)
            d.writeBoolean(o.head)
            val bits = o.chunks.toByteArray()
            d.writeInt(bits.size)
            d.write(bits)
        }
        return replace(mapFile(o.id), out.toByteArray())
    }

    private fun readMap(id: String, objectLength: Long): Obj? = try {
        val bytes = mapFile(id).takeIf { it.isFile && it.length() <= MAX_MAP }?.readBytes() ?: return null
        DataInputStream(bytes.inputStream()).use { d ->
            if (d.readInt() != MAP_MAGIC) return null
            val length = d.readLong()
            if (length != objectLength || length < CloudChunks.HEAD) return null
            val o = Obj(id, length, 0, 0)
            o.head = d.readBoolean()
            val n = d.readInt()
            if (n < 0 || n > (o.chunkCount + 7) / 8) return null
            val bits = ByteArray(n).also { d.readFully(it) }
            o.chunks.or(BitSet.valueOf(bits))
            if (o.chunks.length() > o.chunkCount) return null
            o
        }
    } catch (_: IOException) {
        null
    }

    /** One line per object: id, date taken, last opened, bytes, object length. Written beside and renamed. */
    private fun saveIndex() {
        val text = buildString {
            append(INDEX_VERSION).append('\n')
            for (o in objects.values) append(o.id).append(' ').append(o.takenMs).append(' ').append(o.lastAccessMs).append(' ').append(o.bytes()).append(' ').append(o.objectLength).append('\n')
        }
        if (replace(indexFile(), text.toByteArray(Charsets.US_ASCII))) dirty = false
    }

    /**
     * At first use: the index is read, and every object is checked against its map and its file (an object whose map or file Android took back is
     * not kept); files no index names go, and the leftovers of a write cut by a kill. Other stamps' folders are not this store's ([dropOthers]).
     */
    private fun load() {
        if (loaded) return
        loaded = true
        // Forgotten before its first use: nothing to read, and nothing of the folder (a new store's now, perhaps) to delete.
        if (dead) return
        val lines = try {
            indexFile().takeIf { it.isFile && it.length() <= MAX_INDEX }?.readText(Charsets.US_ASCII)?.lines()
        } catch (_: IOException) {
            null
        }
        var listed = 0
        if (lines != null && lines.firstOrNull() == INDEX_VERSION) {
            for (line in lines.drop(1)) {
                if (line.isNotEmpty()) listed++
                val p = line.split(' ')
                if (p.size != 5 || !isId(p[0])) continue
                val taken = p[1].toLongOrNull() ?: continue
                val access = p[2].toLongOrNull() ?: continue
                val length = p[4].toLongOrNull() ?: continue
                val o = readMap(p[0], length) ?: continue
                if (!dataFile(p[0]).isFile) continue
                o.takenMs = taken
                o.lastAccessMs = access
                objects[o.id] = o
            }
        }
        // An object the index names that is not kept (its map or file went): the index is written again at the next sweep.
        if (listed != objects.size) dirty = true
        // A clock set back since the index was written: what was opened "in the future" counts as opened now.
        clampLocked()
        dir.listFiles()?.forEach { f ->
            val id = f.name.removeSuffix(MAP)
            if (f.name != INDEX && id !in objects) f.delete()
        }
        log.d(TAG, "load: ${objects.size} kept")
    }

    /** [bytes] as [file]: written beside, then renamed (every write of the store is under its lock, so one name beside is enough). */
    private fun replace(file: File, bytes: ByteArray): Boolean = if (dead) false else try {
        dir.mkdirs()
        val tmp = File(dir, "${file.name}$TMP")
        FileOutputStream(tmp).use { it.write(bytes) }
        if (tmp.renameTo(file)) true else false.also { tmp.delete() }
    } catch (_: IOException) {
        false
    }

    companion object {
        /** The folder under the app's cache that holds the kept originals. */
        const val DIR = "cloud-media"
        const val INDEX = "index"
        private const val MAP = ".map"
        private const val TMP = ".tmp"
        private const val INDEX_VERSION = "sealed-store 1"
        private const val MAP_MAGIC = 0x67636d31
        private const val MAX_MAP = 1L shl 22
        private const val MAX_INDEX = 1L shl 24
        private const val TAG = "SealedStore"
        private const val GONE = ".gone-"

        /** The length of chunk [index] as it is sealed in an object of [objectLength] bytes: a chunk and its tag, the last one shorter. */
        fun sealedLength(objectLength: Long, index: Long): Int {
            val start = CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, index)
            return minOf(CloudChunks.CHUNK.toLong() + CloudFormat.TAG, objectLength - start).toInt()
        }

        private fun isId(s: String) = s.length == 2 * CloudFormat.ID_BYTES && s.all { it in '0'..'9' || it in 'a'..'f' }

        /** The stores of this process by root and stamp; every change to it is under its own lock. */
        private val stores = HashMap<String, SealedStore>()

        /** The one store of [root] and [stamp] in this process (every screen and video of it shares what is open and what is kept). */
        fun of(root: File, stamp: String, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis, log: CoreLog = CoreLog.None): SealedStore =
            synchronized(stores) { stores.getOrPut(key(root, stamp)) { SealedStore(root, stamp, capBytes, freeBytes, now, log) } }

        private fun key(root: File, stamp: String) = root.absolutePath + "/" + stamp

        private fun under(root: File): List<SealedStore> = stores.values.filter { it.root.absolutePath == root.absolutePath }

        /**
         * Under the registry's lock: every store of [root] in this process but [keep]'s writes nothing more (a volatile flag: no store's lock is waited
         * for) and the next of its stamp is a new one. The stores, to empty after the lock.
         */
        private fun killUnder(root: File, keep: String?): List<SealedStore> =
            under(root).filter { it.stamp != keep }.onEach {
                it.dead = true
                stores.remove(key(it.root, it.stamp))
            }

        /** This process's mark on what it sets aside: one without it was left by another process (killed in the middle of a delete). */
        private val RUN = java.lang.Long.toHexString(kotlin.random.Random.nextLong() or Long.MIN_VALUE)
        private val moves = AtomicLong()

        /** A folder under [root] for what goes: named so that no stamp is ever taken for it (a stamp is hex), and so that it says which process made it. */
        private fun trashIn(root: File) = File(root, GONE + RUN + "-" + moves.incrementAndGet())

        private fun isTrash(f: File) = f.name.startsWith(GONE)

        /** Set aside by another process, which is gone: never one a call of this process may still be filling. */
        private fun isLeftover(f: File) = isTrash(f) && !f.name.startsWith("$GONE$RUN-")

        /**
         * Under the registry's lock, renames only: what is under [root] and not kept ([keep] says which may stay) is moved into [trash]; what would not
         * move goes into [failed], deleted after the lock.
         */
        private fun setAside(root: File, trash: File, failed: MutableList<File>, keep: (File) -> Boolean) {
            for (f in root.listFiles().orEmpty()) {
                if (isTrash(f) || keep(f)) continue
                trash.mkdirs()
                if (!renaming(f, File(trash, f.name))) failed += f
            }
        }

        /** Tests: how a folder is moved aside. */
        @Volatile internal var renaming: (File, File) -> Boolean = { from, to -> from.renameTo(to) }

        /**
         * After the registry's lock: each of [emptied] keeps nothing more (each waits for its own lock only), then [trash], what would not move
         * ([failed]) and what another process left are deleted; with [andRoot], [root] too when it is empty.
         */
        private fun empty(root: File, trash: File, emptied: List<SealedStore>, failed: List<File>, andRoot: Boolean) {
            emptied.forEach { it.emptyInto(trash) }
            emptying?.invoke()
            trash.deleteRecursively()
            failed.forEach { it.deleteRecursively() }
            deleteLeftovers(root)
            if (andRoot) root.delete()
        }

        private fun deleteLeftovers(root: File) {
            root.listFiles()?.filter(::isLeftover)?.forEach { it.deleteRecursively() }
        }

        /** Tests: runs where the folders set aside are deleted, after every lock is let go. */
        @Volatile internal var emptying: (() -> Unit)? = null

        /** Tests: runs as a write starts, past its check that the store is not forgotten. */
        @Volatile internal var writing: (() -> Unit)? = null

        /**
         * A library visit of [stamp]'s destination: the copies of every other stamp under [root] go (another key or place: a Stop using cut short by a
         * kill left them), and their stores in this process keep nothing more. The registry's lock is held for renames only, never for a delete or
         * for a store's lock.
         */
        fun dropOthers(root: File, stamp: String) {
            val trash = trashIn(root)
            val failed = ArrayList<File>()
            val killed = synchronized(stores) {
                killUnder(root, keep = stamp).also { setAside(root, trash, failed) { it.name == stamp } }
            }
            empty(root, trash, killed, failed, andRoot = false)
        }

        /**
         * App start (no key is at hand, so no stamp is known): what a kill left set aside goes, then each stamp's folder is swept on its own, none
         * removes another's. Blocking.
         */
        fun sweepAll(root: File, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis) {
            deleteLeftovers(root)
            stampsOf(root, capBytes, freeBytes, now).forEach { it.sweep() }
        }

        /**
         * What [stamp]'s destination keeps now, for the screens ("N items, X MB saved on this phone"): a copy past its time is not counted and goes
         * ([sweptSaved]: a long-lived process would show it until a library visit), nor are the copies of any other key or place, which go now
         * ([dropOthers]). Blocking.
         */
        fun savedOf(root: File, stamp: String, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis): SavedCopies {
            dropOthers(root, stamp)
            return of(root, stamp, capBytes, freeBytes, now).sweptSaved()
        }

        /** The folder a visit sets aside between the start sweep's delete and this list is never taken for a stamp. */
        private fun stampsOf(root: File, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long): List<SealedStore> = synchronized(stores) {
            root.listFiles()?.filter { it.isDirectory && !isTrash(it) }?.map { of(root, it.name, capBytes, freeBytes, now) }.orEmpty()
        }

        /** "Clear saved copies": every stamp's copies go; the stores stay and keep again from the next open. Blocking. */
        fun clearAll(root: File) {
            val trash = trashIn(root)
            val failed = ArrayList<File>()
            val live = synchronized(stores) {
                setAside(root, trash, failed) { false }
                under(root)
            }
            empty(root, trash, live, failed, andRoot = true)
        }

        /** Stop using, a new destination: every stamp's copies go, and the stores of this process keep nothing more (one still open writes nothing). Blocking. */
        fun forgetAll(root: File) {
            val trash = trashIn(root)
            val failed = ArrayList<File>()
            val killed = synchronized(stores) {
                killUnder(root, keep = null).also { setAside(root, trash, failed) { false } }
            }
            empty(root, trash, killed, failed, andRoot = true)
        }
    }
}

/** What the saved copies of a destination hold, counts only, for the screens ("N items, X MB saved on this phone"). */
data class SavedCopies(val items: Int, val bytes: Long)
