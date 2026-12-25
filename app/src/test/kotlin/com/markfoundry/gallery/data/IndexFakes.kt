package com.markfoundry.gallery.data

import java.io.IOException
import java.time.ZoneId

/**
 * MediaStore as the library index sees it, in memory: live rows, the trash and pending rows, a version and a
 * generation that grows with every insert and change (a delete does not move it, as MediaStore does not promise it).
 * Counts what the index asked, so tests can tell a diff from a full read.
 */
class FakeMediaStore(private val volume: String = "external_primary") : MediaProvider {
    var version = "v1"
    var generation = 1_000L
    var volumeNames = listOf(volume)
    private var nextId = 1L
    private val live = HashMap<Long, IndexRow>()
    private val trash = HashMap<Long, IndexRow>()
    private val pending = HashMap<Long, IndexRow>()

    /** When true, an update keeps the row's generation (a store that forgot to bump it). */
    var forgetGenerationOnUpdate = false

    /** Every read fails while set (MediaProvider restarting). */
    var failing = false

    var fullReads = 0
        private set
    var idPasses = 0
        private set
    var fetchedRows = 0
        private set

    val liveCount: Int get() = live.size

    fun ids(): List<Long> = live.keys.sorted()

    fun row(id: Long): IndexRow? = live[id]

    fun insert(
        name: String = "IMG_${nextId}.jpg",
        takenMs: Long = 1_700_000_000_000L - nextId * 60_000L,
        modifiedSec: Long = takenMs / 1000,
        sizeBytes: Long = 1_000 + nextId,
        video: Boolean = false,
        mime: String = if (video) "video/mp4" else "image/jpeg",
        bucket: String = "Camera",
        isPending: Boolean = false,
    ): Long {
        val id = nextId++
        val row = IndexRow(
            id = id, isVideo = video, mime = mime, name = name, takenMs = takenMs, addedSec = modifiedSec,
            modifiedSec = modifiedSec, sizeBytes = sizeBytes, width = 4000, height = 3000, durationMs = if (video) 5_000 else 0,
            bucket = bucket, relativePath = "DCIM/$bucket/", favorite = false, expiresSec = 0, generation = ++generation,
        )
        if (isPending) pending[id] = row else live[id] = row
        return id
    }

    fun update(id: Long, change: (IndexRow) -> IndexRow) {
        val old = live[id] ?: error("no live row $id")
        val next = change(old)
        live[id] = if (forgetGenerationOnUpdate) next.copy(generation = old.generation) else next.copy(generation = ++generation)
    }

    fun favorite(id: Long, on: Boolean) = update(id) { it.copy(favorite = on) }

    /** The file was rewritten (an edit saved over it): new size and time, so its EXIF must be read again. */
    fun rewrite(id: Long) = update(id) { it.copy(sizeBytes = it.sizeBytes + 7, modifiedSec = it.modifiedSec + 60) }

    fun delete(id: Long) {
        live.remove(id)
    }

    fun trash(id: Long) {
        val row = live.remove(id) ?: error("no live row $id")
        trash[id] = row.copy(generation = ++generation, expiresSec = 2_000_000_000L)
    }

    fun restore(id: Long) {
        val row = trash.remove(id) ?: error("no trashed row $id")
        live[id] = row.copy(generation = ++generation, expiresSec = 0)
    }

    fun publishPending(id: Long) {
        val row = pending.remove(id) ?: error("no pending row $id")
        live[id] = row.copy(generation = ++generation)
    }

    /** MediaStore rebuilt its database: a new version, generations from the start, and every id means another file. */
    fun rebuildDatabase() {
        version = "v" + (version.drop(1).toInt() + 1)
        generation = 10
        val rows = live.values.sortedBy { it.id }
        live.clear()
        for (r in rows) {
            val id = nextId++
            live[id] = r.copy(id = id, generation = ++generation)
        }
    }

    /** What the screens should show: a full read, resolved the way [MediaSource] does. */
    fun truth(nowMs: Long, zone: ZoneId): List<MediaItem> =
        live.values.filter { !it.hidden }.map { it.item(nowMs, zone) }.sortedWith(LibraryIndex.NEWEST_FIRST)

    override fun volumes(): List<VolumeStamp>? = if (failing) null else volumeNames.map { VolumeStamp(it, version, generation) }

    override fun readAll(window: Int, onWindow: (List<IndexRow>) -> Unit, onProgress: (read: Int, total: Int) -> Unit): List<IndexRow>? {
        if (failing) return null
        fullReads++
        val all = live.values.sortedByDescending { it.modifiedSec }
        val out = ArrayList<IndexRow>(all.size)
        for (r in all) {
            out += r
            if (out.size % 250 == 0) onProgress(out.size, all.size)
            if (window > 0 && out.size == window) onWindow(out.toList())
        }
        onProgress(out.size, all.size)
        return out
    }

    override fun generations(): IdGenerations? {
        if (failing) return null
        idPasses++
        val rows = live.values.toList()
        return IdGenerations(LongArray(rows.size) { rows[it].id }, LongArray(rows.size) { rows[it].generation })
    }

    override fun rows(ids: LongArray): List<IndexRow>? {
        if (failing) return null
        val out = ids.toList().mapNotNull { live[it] }
        fetchedRows += out.size
        return out
    }
}

/** A saved index in memory that outlives one [LibraryIndex] (a new one over it is the next app start). */
class FakeIndexStore : IndexStore {
    private val rows = HashMap<Long, IndexRow>()
    private var meta: IndexMeta? = null

    /** The next [load] throws (a damaged file). */
    var corrupt = false

    /** Writes throw while set (disk full). */
    var failWrites = false

    var clears = 0
        private set
    var replaces = 0
        private set
    var applies = 0
        private set

    val savedRows: Map<Long, IndexRow> get() = rows
    val savedMeta: IndexMeta? get() = meta

    override fun load(): SavedIndex? {
        if (corrupt) throw IllegalStateException("database disk image is malformed")
        val m = meta ?: return null
        return SavedIndex(rows.values.toList(), m)
    }

    override fun replace(rows: Collection<IndexRow>, meta: IndexMeta) {
        if (failWrites) throw IOException("disk full")
        replaces++
        this.rows.clear()
        for (r in rows) this.rows[r.id] = r
        this.meta = meta
    }

    override fun apply(upserts: Collection<IndexRow>, deletes: Collection<Long>, meta: IndexMeta) {
        if (failWrites) throw IOException("disk full")
        applies++
        for (r in upserts) rows[r.id] = r
        for (id in deletes) rows.remove(id)
        this.meta = meta
    }

    override fun updateExif(rows: Collection<IndexRow>) {
        if (failWrites) throw IOException("disk full")
        for (r in rows) if (r.id in this.rows) this.rows[r.id] = r
    }

    override fun clear() {
        clears++
        rows.clear()
        meta = null
        corrupt = false
    }

    override fun sizeBytes(): Long = rows.size * 200L
}
