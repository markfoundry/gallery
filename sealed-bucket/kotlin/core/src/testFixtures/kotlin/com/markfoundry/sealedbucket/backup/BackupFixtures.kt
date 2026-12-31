package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSkip
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A destination in a plain folder: the same contract as the drive one, for tests. It runs by the rules of production
 * (SafBackupTarget): no modified time is kept, so a file at the destination says nothing about when it was taken.
 * Tests of a drive that does keep times say so.
 */
class FileBackupTarget(
    private val root: File,
    private val free: () -> Long? = { null },
    override val keepsModifiedTime: Boolean = false,
    override val id: String = "file:${root.path}",
) : BackupTarget {
    private fun dirOf(dir: List<String>): File {
        val d = dir.fold(root) { f, s -> File(f, s) }
        require(d.canonicalPath.startsWith(root.canonicalPath)) { "outside the destination: $dir" }
        return d
    }

    override fun freeBytes(): Long? = free()

    override fun list(dir: List<String>): List<TargetEntry> =
        dirOf(dir).listFiles().orEmpty().map { TargetEntry(it.name, it.length(), it.lastModified(), it.isDirectory) }

    override fun open(dir: List<String>, entry: TargetEntry): InputStream? =
        File(dirOf(dir), entry.name).takeIf { it.isFile }?.inputStream()

    override fun startFile(dir: List<String>, tempName: String): TargetFile {
        val d = dirOf(dir)
        d.mkdirs()
        return PlainFile(File(d, tempName), keepsModifiedTime)
    }

    override fun delete(dir: List<String>, name: String): Boolean = File(dirOf(dir), name).delete()

    private class PlainFile(private val file: File, private val keepsTime: Boolean) : TargetFile {
        override val output: OutputStream = file.outputStream()

        override fun finish(): Long {
            output.close()
            return file.length()
        }

        override fun readBack(): InputStream = file.inputStream()

        override fun commit(name: String, modifiedMs: Long) {
            val to = File(file.parentFile, name)
            if (to.exists()) throw IOException("exists: $name")
            if (!file.renameTo(to)) throw IOException("rename failed")
            if (keepsTime && modifiedMs > 0) to.setLastModified(modifiedMs)
        }

        override fun discard() {
            runCatching { output.close() }
            file.delete()
        }
    }
}

/** Process death stand-in: thrown where the app would simply stop. The engine must not catch it. */
class SimulatedKill : RuntimeException("killed")

/**
 * Wraps a target and breaks it on demand. After a kill nothing the engine does reaches the target (a dead process
 * cleans nothing up) until [restart].
 */
class FaultyTarget(private val inner: BackupTarget) : BackupTarget by inner {
    var killAfterBytes: Long? = null
    var killAfterCommit: Int? = null
    var wrongSizeOnFinish = 0
    /** How many copies come back from the drive with a flipped byte (right size, wrong bytes). */
    var corruptReadBacks = 0
    /** How many files fail to sync to the drive. */
    var syncFailures = 0
    var tooBigAtFile: Int? = null
    var readOnlyAtFile: Int? = null
    var noReadBack = false
    var unavailableAtFile: Int? = null
    var fullAtFile: Int? = null
    var dead = false
    private var written = 0L
    private var commits = 0
    private var starts = 0
    val deleted = mutableListOf<String>()
    val started = mutableListOf<String>()

    fun restart() {
        dead = false
        killAfterBytes = null
        killAfterCommit = null
        written = 0
        commits = 0
    }

    override fun delete(dir: List<String>, name: String): Boolean {
        if (dead) return false
        deleted += name
        return inner.delete(dir, name)
    }

    override fun startFile(dir: List<String>, tempName: String): TargetFile {
        check(!dead) { "the process is dead" }
        starts++
        if (unavailableAtFile == starts) throw TargetUnavailable("unplugged")
        if (fullAtFile == starts) throw TargetFull("no space")
        if (readOnlyAtFile == starts) throw TargetReadOnly("write-protected")
        started += tempName
        return Faulty(inner.startFile(dir, tempName))
    }

    private inner class Faulty(private val file: TargetFile) : TargetFile {
        override val output: OutputStream = object : FilterOutputStream(file.output) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (tooBigAtFile == starts) throw TargetFileTooBig("write failed: EFBIG (File too large)")
                val limit = killAfterBytes
                if (limit != null && written + len > limit) {
                    // Half of this chunk lands, then the process is gone.
                    val part = (limit - written).toInt().coerceAtLeast(0)
                    out.write(b, off, part)
                    out.flush()
                    written = limit
                    dead = true
                    throw SimulatedKill()
                }
                out.write(b, off, len)
                written += len
            }

            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun readBack(): InputStream? {
            if (noReadBack) return null
            val bytes = file.readBack()?.use { it.readBytes() } ?: return null
            if (corruptReadBacks > 0 && bytes.isNotEmpty()) {
                corruptReadBacks--
                bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x55).toByte()
            }
            return ByteArrayInputStream(bytes)
        }

        override fun finish(): Long {
            val size = file.finish()
            if (syncFailures > 0) {
                syncFailures--
                throw IOException("sync failed")
            }
            return if (wrongSizeOnFinish > 0) {
                wrongSizeOnFinish--
                size + 1
            } else {
                size
            }
        }

        override fun commit(name: String, modifiedMs: Long) {
            file.commit(name, modifiedMs)
            commits++
            if (killAfterCommit == commits) {
                dead = true
                throw SimulatedKill()
            }
        }

        override fun discard() {
            if (!dead) file.discard()
        }
    }
}

/** The ledger in memory. */
class MemoryLedger : BackupLedger {
    private val records = HashMap<String, MutableMap<String, BackupRecord>>()
    private val runs = HashMap<String, com.markfoundry.sealedbucket.domain.BackupRun>()
    private val skips = HashMap<String, MutableMap<String, BackupSkip>>()

    /** Writes after this many records fail like a full phone ([LedgerFull]); null: never. */
    var fullAfterRecords: Int? = null
    var room = true
    private var written = 0

    override fun hasRoom(): Boolean = room

    private val finishes = HashMap<String, BackupFinish>()

    override fun lastFinish(target: String): BackupFinish? = finishes[target]

    override fun setFinish(target: String, finish: BackupFinish) {
        finishes[target] = finish
    }

    override fun markFinishShown(target: String, atMs: Long) {
        finishes[target]?.shownIfWrittenAt(atMs)?.let { finishes[target] = it }
    }

    override fun skipped(target: String): Map<String, BackupSkip> = skips[target].orEmpty().toMap()

    override fun skip(target: String, skip: BackupSkip) {
        skips.getOrPut(target) { HashMap() }[skip.key] = skip
    }

    override fun records(target: String): Map<String, BackupRecord> = records[target].orEmpty().toMap()

    override fun record(target: String, record: BackupRecord) {
        if (fullAfterRecords?.let { written >= it } == true) throw LedgerFull()
        written++
        records.getOrPut(target) { HashMap() }[record.key] = record
        // A new copy of the file: what was said of its deleted one no longer holds.
        gone[target]?.remove(record.key)
    }

    override fun lastRun(target: String) = runs[target]

    override fun setLastRun(target: String, run: com.markfoundry.sealedbucket.domain.BackupRun) {
        runs[target] = run
    }

    override fun forget(target: String, key: String) {
        records[target]?.remove(key)
    }

    private val gone = HashMap<String, MutableMap<String, com.markfoundry.sealedbucket.domain.BackupRemoved>>()

    override fun removed(target: String): Map<String, com.markfoundry.sealedbucket.domain.BackupRemoved> = gone[target].orEmpty().toMap()

    override fun markRemoved(target: String, dest: String, atMs: Long): Int {
        val rows = records[target]?.values?.filter { it.destPath == dest }.orEmpty()
        for (r in rows) {
            records.getValue(target).remove(r.key)
            gone.getOrPut(target) { HashMap() }[r.key] = com.markfoundry.sealedbucket.domain.BackupRemoved(r.key, r.sizeBytes, r.modifiedMs, dest, atMs)
        }
        return rows.size
    }

    override fun recordRemoved(target: String, removed: com.markfoundry.sealedbucket.domain.BackupRemoved) {
        gone.getOrPut(target) { HashMap() }[removed.key] = removed
    }

    override fun unremove(target: String, dest: String): Int {
        val rows = gone[target]?.values?.filter { it.destPath == dest }.orEmpty()
        for (r in rows) {
            gone.getValue(target).remove(r.key)
            records.getOrPut(target) { HashMap() }.putIfAbsent(r.key, BackupRecord(r.key, r.sizeBytes, r.modifiedMs, dest, r.atMs))
        }
        return rows.size
    }

    override fun clear(target: String) {
        gone.remove(target)
        records.remove(target)
        runs.remove(target)
        skips.remove(target)
        finishes.remove(target)
    }
}

/**
 * The phone's files, by library id; counts every open. Says each file's size, modified time and generation (one counter for the whole library, moved
 * on by every write, as MediaStore's `GENERATION_MODIFIED`). With [locationAllowed] false it gives what Android gives without photo-location access:
 * a view of the same size with the location blanked.
 */
class MemoryPhone : SourceReader {
    private val bytes = java.util.concurrent.ConcurrentHashMap<Long, ByteArray>()
    private val modified = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val generations = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val generation = java.util.concurrent.atomic.AtomicLong()
    /** Every open, in order. Copy on write: a test counts it from a reader's callback while the run's other threads open files. */
    val opens: MutableList<Long> = java.util.concurrent.CopyOnWriteArrayList()
    var unreadable = emptySet<Long>()

    /** Files whose size and time the library cannot say now. */
    var unknown = emptySet<Long>()

    @Volatile var locationAllowed = true

    fun add(id: Long, name: String = "IMG_$id.jpg", path: String = "DCIM/Camera/", size: Int = 100, dateMs: Long = 1_798_106_400_000L - id * 1000, modifiedMs: Long = 1_700_000_000_000L + id * 1000): BackupSource {
        val data = ByteArray(size) { (it * 31 + id.toInt()).toByte() }
        bytes[id] = data
        modified[id] = modifiedMs
        generations[id] = generation.incrementAndGet()
        return BackupSource(path + name, name, path, size.toLong(), modifiedMs, dateMs, id, "image/jpeg")
    }

    /** The file of [id] is written over with [data] at [modifiedMs] (an edit after the library was read); give it the time it had to keep it. */
    fun edit(id: Long, data: ByteArray, modifiedMs: Long = modified.getValue(id)) {
        bytes[id] = data
        modified[id] = modifiedMs
        generations[id] = generation.incrementAndGet()
    }

    override fun stat(source: BackupSource): FileStat? {
        if (source.mediaId in unknown) return null
        val data = bytes[source.mediaId] ?: return null
        return FileStat(data.size.toLong(), modified[source.mediaId] ?: return null, generations.getValue(source.mediaId))
    }

    fun content(id: Long): ByteArray = bytes.getValue(id)

    /** Another file with exactly the bytes of [id] (the same photo on a memory card). */
    fun put(id: Long, data: ByteArray) {
        bytes[id] = data
        generations[id] = generation.incrementAndGet()
    }

    /** The file changed after the library was read: its bytes are not the size the source says. */
    fun grow(id: Long, by: Int) {
        bytes[id] = bytes.getValue(id) + ByteArray(by)
        generations[id] = generation.incrementAndGet()
    }

    override fun open(source: BackupSource): InputStream? {
        opens += source.mediaId
        if (source.mediaId in unreadable) return null
        return bytes[source.mediaId]?.let { ByteArrayInputStream(if (locationAllowed) it else blanked(it)) }
    }

    /** The bytes of [id] as Android gives them without photo-location access. */
    fun blankedContent(id: Long): ByteArray = blanked(bytes.getValue(id))

    /** The same size, its first 8 bytes zeroed: where this fake keeps a photo's place. */
    private fun blanked(data: ByteArray): ByteArray = data.copyOf().also { it.fill(0, 0, minOf(8, it.size)) }
}
