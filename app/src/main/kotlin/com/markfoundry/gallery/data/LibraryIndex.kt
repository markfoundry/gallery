package com.markfoundry.gallery.data

import java.time.ZoneId

/**
 * One state of the library index for the screens. [confirmed]: compared with MediaStore in this process (every id it
 * holds is there and every row there is in it), so it may be used to delete or forget things; the saved index read at
 * start and the first rows of a first build are not. [complete]: the whole library, not a first window of it.
 * [version] only grows: a state with a lower one is older and must not replace a newer one on screen.
 */
class IndexSnapshot(val items: List<MediaItem>, val version: Long, val confirmed: Boolean, val complete: Boolean)

/** What a sync reports while it runs. */
interface IndexListener {
    /** The store's stamp, read before any row (null when it would not say). */
    fun onVolumes(volumes: List<VolumeStamp>?) {}

    /** The first rows of a first build, before the rest is read (only when there is nothing to show yet). */
    fun onWindow(snapshot: IndexSnapshot) {}

    fun onProgress(read: Int, total: Int) {}
}

enum class SyncKind { UNCHANGED, INCREMENTAL, FULL }

sealed interface SyncResult {
    /** [volumes]: the store's stamp read before the rows ([LibraryStamp]); [changed]: rows added, changed or gone. */
    class Done(val snapshot: IndexSnapshot, val volumes: List<VolumeStamp>?, val kind: SyncKind, val changed: Int) : SyncResult

    /** MediaStore could not be read: nothing changed, the last state stays. */
    class Failed(val reason: String) : SyncResult
}

/** What [LibraryIndex.verify] found: equal, or what differed and that the index took the full read instead. */
data class Verification(val index: IndexCheck, val store: IndexCheck, val missing: Int, val phantom: Int, val differing: Int) {
    val ok: Boolean get() = index == store
}

/**
 * The library index (PLAN 2 and 4, docs/PERFORMANCE.md): every photo and video's MediaStore row, kept in [store]
 * between runs and synced with [provider].
 *
 * - Start: [cached] gives the saved rows at once, for the grid's first frames. It is never [IndexSnapshot.confirmed].
 * - [sync]: reads every live id with its `generation_modified` (one light pass), fetches only the rows that are new or
 *   whose generation moved, and drops the ids that are gone (deleted, trashed, moved out of sight). The volume stamp
 *   read before that pass is kept; a later sync compares against it.
 * - A full read replaces everything when the diff cannot be trusted: no saved index, partial access (what the app may
 *   see changes without the store changing), another MediaStore version or set of volumes (ids may name other files
 *   now), a generation that went backwards, a row the store says has not changed since the last sync yet the index
 *   lacks, or more rows to fetch than a full read costs. A saved index that cannot be read is deleted and rebuilt.
 * - The EXIF date step ([exifJobs], [applyExif]): photos whose date is only a fallback (no DATE_TAKEN, no date in the
 *   name) get their DateTimeOriginal read in the background, a capped batch at a time; results are saved per row (also
 *   "no date"), so the work resumes where it stopped and is never done twice for the same file.
 * - Dates the user set ([overrides], design 5.10): ranked first when a row becomes an item, never stored in the rows
 *   (so a rebuild or a damaged index keeps them, and [verify] compares MediaStore's own data). [refreshDates] applies a
 *   change at once.
 *
 * Thread-safe: every call runs under one lock (a sync, an EXIF batch and a rebuild never interleave). Calls block on
 * MediaStore and the store: never on the main thread.
 */
class LibraryIndex(
    private val store: IndexStore,
    private val provider: MediaProvider,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    /** The dates the user set ([DateOverrideStore]); read under the lock, so it must not block. */
    private val overrides: () -> DateOverrides = { DateOverrides.EMPTY },
) {
    private class Entry(val row: IndexRow, val item: MediaItem)

    private val lock = Any()
    private val rows = HashMap<Long, Entry>()
    private var meta: IndexMeta? = null
    private var list: List<MediaItem>? = null
    private var version = 0L
    private var confirmed = false
    private var loaded = false
    private var cacheChecked = false
    private var writeAll = false
    private var resolvedZone: ZoneId? = null
    private var resolvedDay = Long.MIN_VALUE

    /** The dates every item held now was resolved with. */
    private var applied = DateOverrides.EMPTY

    /** Photos whose file could not be opened for EXIF in this process: tried again next start, not every batch. */
    private val exifSkip = HashSet<Long>()

    /** What [cached] returned, once it has run (readable without waiting for the lock). */
    @Volatile
    var cachedNow: IndexSnapshot? = null
        private set

    /** Rows held now. */
    val size: Int get() = synchronized(lock) { rows.size }

    /** The latest state, or null before anything was read. */
    fun snapshot(): IndexSnapshot? = synchronized(lock) { snapshotLocked() }

    /**
     * The saved index, when it can be shown before MediaStore is read: built with full access, which the app still
     * has, from the same MediaStore version and volumes. Asked once; later calls give the same answer.
     */
    fun cached(access: Access): IndexSnapshot? = synchronized(lock) {
        ensureLoaded()
        if (cacheChecked) return cachedNow
        cacheChecked = true
        val m = meta ?: return null
        if (confirmed || access != Access.FULL || m.access != Access.FULL) return null
        val volumes = provider.volumes() ?: return null
        if (volumes.any { v -> m.volumes.any { it.name == v.name && it.version != v.version } }) {
            log("LibraryIndex.cached: MediaStore was rebuilt, the saved index is dropped", null)
            dropLocked()
            return null
        }
        if (volumes.map { it.name } != m.volumes.map { it.name }) return null
        return snapshotLocked()?.also { cachedNow = it }
    }

    /**
     * Brings the index in line with MediaStore for [access] (not NONE): a diff when it can be trusted, else a full read
     * ([listener] hears its progress, and its first rows when nothing was shown yet). [rebuild]: always a full read
     * into a new store file (Settings, "Rebuild library index"); EXIF dates already read for unchanged files are kept.
     */
    fun sync(access: Access, listener: IndexListener? = null, rebuild: Boolean = false): SyncResult = synchronized(lock) {
        ensureLoaded()
        reresolveIfStale()
        val volumes = traced("Index.volumes") { provider.volumes() }
        listener?.onVolumes(volumes)
        val m = meta
        val why = when {
            rebuild -> "rebuild"
            m == null || list == null -> "no saved index"
            access != Access.FULL -> "partial access"
            m.access != Access.FULL -> "access was partial"
            volumes == null -> "volumes unknown"
            volumes.map { it.name to it.version } != m.volumes.map { it.name to it.version } -> "MediaStore version or volumes changed"
            volumes.any { v -> m.volumes.any { it.name == v.name && v.generation < it.generation } } -> "generation went back"
            else -> null
        }
        if (rebuild) {
            store.clear()
            writeAll = true
        }
        if (why == null && m != null) diffLocked(access, volumes!!, m, listener) else fullLocked(access, volumes, listener, why ?: "")
    }

    /** Photos waiting for their EXIF date, newest first (only once the index was confirmed in this process). */
    fun exifJobs(limit: Int): List<ExifJob> = synchronized(lock) {
        if (!confirmed) return emptyList()
        val out = ArrayList<ExifJob>(limit)
        for (item in list.orEmpty()) {
            if (out.size >= limit) break
            val e = rows[item.id] ?: continue
            if (needsExif(e)) out += ExifJob(e.row.id, e.row.mime, e.row.modifiedSec, e.row.sizeBytes, e.row.untyped)
        }
        out
    }

    /** What the EXIF step knows of each of [ids] (UNCHECKED, NONE or FOUND); ids the index does not hold are left out. */
    fun exifStates(ids: Collection<Long>): Map<Long, ExifState> = synchronized(lock) {
        val out = HashMap<Long, ExifState>(ids.size * 2)
        for (id in ids) rows[id]?.let { out[id] = it.row.exif.state }
        out
    }

    /** Photos still waiting for their EXIF date. */
    fun exifPending(): Int = synchronized(lock) { if (!confirmed) 0 else rows.values.count(::needsExif) }

    /**
     * Takes in what [exifJobs] led to. A result for a file that changed since (or is gone) is dropped. Returns the new
     * state when a date moved (the grid regroups), else null.
     */
    fun applyExif(results: List<ExifResult>): IndexSnapshot? = synchronized(lock) {
        val nowMs = now()
        val z = zone()
        val saved = ArrayList<IndexRow>(results.size)
        var moved = false
        for (r in results) {
            val e = rows[r.job.id] ?: continue
            if (e.row.modifiedSec != r.job.modifiedSec || e.row.sizeBytes != r.job.sizeBytes || e.row.exif.state != ExifState.UNCHECKED) continue
            val date = r.date
            if (date == null) {
                exifSkip += r.job.id
                continue
            }
            val row = e.row.copy(exif = date)
            val item = itemOf(row, nowMs, z)
            val kept = if (item == e.item) e.item else item.also { moved = true }
            rows[row.id] = Entry(row, kept)
            saved += row
        }
        if (saved.isNotEmpty()) persist("applyExif") { store.updateExif(saved) }
        if (!moved) return null
        list = sortedLocked()
        version++
        snapshotLocked()
    }

    /**
     * Syncs, then compares the index with a full read of MediaStore (count, ids and content), so what differs is what
     * the sync missed, not a change it has not seen yet. On a difference the index takes the full read, so a sync bug
     * heals itself; the result says what differed. Null when MediaStore could not be read.
     */
    fun verify(access: Access): Verification? = synchronized(lock) {
        if (sync(access) !is SyncResult.Done) return null
        val m = meta ?: return null
        val volumes = provider.volumes()
        val read = provider.readAll(0, {}, { _, _ -> }) ?: return null
        val mine = rows.values.map { it.row }
        val ours = IndexCheck.of(mine)
        val theirs = IndexCheck.of(read)
        if (ours == theirs) return Verification(ours, theirs, 0, 0, 0)
        val byId = read.associateBy { it.id }
        val missing = byId.keys.count { it !in rows }
        val phantom = rows.keys.count { it !in byId }
        val differing = mine.count { r -> byId[r.id]?.let { it != r.fromStore() } ?: false }
        log("LibraryIndex.verify: index differs from MediaStore: missing=$missing phantom=$phantom differing=$differing; taking the full read", null)
        adoptLocked(read, access, volumes ?: m.volumes)
        Verification(ours, theirs, missing, phantom, differing)
    }

    /**
     * The dates the user set changed ([overrides]): every item is resolved again (with the zone and day, as a sync
     * does). Returns the new state when an item moved, else null; null too before anything was read (a later read
     * applies them).
     */
    fun refreshDates(): IndexSnapshot? = synchronized(lock) {
        if (list == null) return null
        val before = version
        reresolveIfStale()
        if (version != before) snapshotLocked() else null
    }

    /** Access is gone: forget every row, here and on disk. */
    fun forget() = synchronized(lock) {
        dropLocked()
        loaded = true
        cacheChecked = true
    }

    // ---------- internals (lock held) ----------

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val saved = try {
            traced("Index.load") { store.load() }
        } catch (e: Exception) {
            log("LibraryIndex.load: saved index unreadable, rebuilding", e)
            store.clear()
            null
        } ?: return
        if (saved.meta.rules != DateResolver.NAME_RULES_VERSION) {
            log("LibraryIndex.load: file-name rules changed (${saved.meta.rules}), rebuilding", null)
            store.clear()
            return
        }
        val nowMs = now()
        val z = zone()
        applied = overrides()
        for (r in saved.rows) rows[r.id] = Entry(r, itemOf(r, nowMs, z))
        markResolved(nowMs, z)
        meta = saved.meta
        list = sortedLocked()
        version++
    }

    private fun diffLocked(access: Access, volumes: List<VolumeStamp>, m: IndexMeta, listener: IndexListener?): SyncResult {
        val gens = traced("Index.ids") { provider.generations() } ?: return SyncResult.Failed("ids not read")
        // A row the index lacks although its generation is not past the last sync's: the index missed it once, so it
        // is not to be trusted. A row whose generation went backwards is the same.
        val lastSync = m.volumes.minOfOrNull { it.generation } ?: Long.MAX_VALUE
        val seen = HashSet<Long>(gens.size * 2)
        val fetch = ArrayList<Long>()
        var suspicious = 0
        for (i in 0 until gens.size) {
            val id = gens.ids[i]
            val g = gens.generations[i]
            seen += id
            val e = rows[id]
            if (e == null) {
                fetch += id
                if (g <= lastSync) suspicious++
            } else if (g != e.row.generation) {
                fetch += id
                if (g < e.row.generation) suspicious++
            }
        }
        if (suspicious > 0) return fullLocked(access, volumes, listener, "$suspicious rows the diff should have seen")
        if (fetch.size > maxFetch()) return fullLocked(access, volumes, listener, "${fetch.size} rows to fetch")
        val fetched = if (fetch.isEmpty()) emptyList() else traced("Index.fetch") { provider.rows(fetch.toLongArray()) } ?: return SyncResult.Failed("rows not read")
        val got = HashSet<Long>(fetched.size * 2)
        val nowMs = now()
        val z = zone()
        val upserts = ArrayList<IndexRow>(fetched.size)
        var changed = 0
        for (r in fetched) {
            got += r.id
            val old = rows[r.id]
            val row = carryExif(old?.row, r)
            val item = itemOf(row, nowMs, z)
            if (old == null || item != old.item || old.row.hidden != row.hidden) changed++
            rows[row.id] = Entry(row, if (old != null && item == old.item) old.item else item)
            upserts += row
        }
        // Gone: not in the id pass, or asked for and no longer there (deleted or trashed since that pass).
        val deletes = ArrayList<Long>()
        for (id in rows.keys) if (id !in seen) deletes += id
        for (id in fetch) if (id !in got && rows.containsKey(id)) deletes += id
        for (id in deletes) rows.remove(id)
        changed += deletes.size
        val nextMeta = IndexMeta(access, volumes)
        val metaMoved = nextMeta != m
        meta = nextMeta
        if (upserts.isNotEmpty() || deletes.isNotEmpty() || metaMoved || writeAll) {
            persist("sync") { if (writeAll) store.replace(rows.values.map { it.row }, nextMeta) else store.apply(upserts, deletes, nextMeta) }
        }
        confirmed = true
        if (changed > 0) {
            list = sortedLocked()
            version++
        }
        val kind = if (changed > 0) SyncKind.INCREMENTAL else SyncKind.UNCHANGED
        return SyncResult.Done(snapshotLocked()!!, volumes, kind, changed)
    }

    private fun fullLocked(access: Access, volumes: List<VolumeStamp>?, listener: IndexListener?, why: String): SyncResult {
        if (why.isNotEmpty() && list != null) log("LibraryIndex.sync: full read ($why)", null)
        val firstBuild = list == null
        val read = traced("Index.readAll") {
            provider.readAll(
                if (firstBuild) FIRST_WINDOW else 0,
                { window -> if (firstBuild && listener != null) listener.onWindow(windowSnapshot(window)) },
                { n, total -> listener?.onProgress(n, total) },
            )
        } ?: return SyncResult.Failed("library not read")
        val changed = adoptLocked(read, access, volumes.orEmpty())
        return SyncResult.Done(snapshotLocked()!!, volumes, SyncKind.FULL, changed)
    }

    /** Replaces every row with [read] (keeping EXIF dates of unchanged files), saves it all; returns rows changed. */
    private fun adoptLocked(read: List<IndexRow>, access: Access, volumes: List<VolumeStamp>): Int {
        val nowMs = now()
        val z = zone()
        applied = overrides()
        val fresh = HashMap<Long, Entry>(read.size * 2)
        var changed = 0
        for (r in read) {
            val old = rows[r.id]
            val row = carryExif(old?.row, r)
            val item = itemOf(row, nowMs, z)
            if (old == null || item != old.item || old.row.hidden != row.hidden) changed++
            fresh[r.id] = Entry(row, if (old != null && item == old.item) old.item else item)
        }
        for (id in rows.keys) if (id !in fresh) changed++
        val hadList = list != null
        rows.clear()
        rows.putAll(fresh)
        markResolved(nowMs, z)
        val nextMeta = IndexMeta(access, volumes)
        meta = nextMeta
        persist("full") { store.replace(rows.values.map { it.row }, nextMeta) }
        confirmed = true
        if (changed > 0 || !hadList) {
            list = sortedLocked()
            version++
        }
        return changed
    }

    /** A first window: shown, never kept (the rows it came from are the start of the full read). */
    private fun windowSnapshot(window: List<IndexRow>): IndexSnapshot {
        val nowMs = now()
        val z = zone()
        val items = window.filter { !it.hidden }.mapTo(ArrayList(window.size)) { itemOf(it, nowMs, z) }
        items.sortWith(NEWEST_FIRST)
        version++
        return IndexSnapshot(items, version, confirmed = false, complete = false)
    }

    /**
     * Dates depend on the zone, on today (a date a day ahead is ignored until then) and on the dates the user set:
     * resolve again when any of them moved.
     */
    private fun reresolveIfStale() {
        val ov = overrides()
        if (list == null) {
            applied = ov
            return
        }
        val nowMs = now()
        val z = zone()
        if (z == resolvedZone && day(nowMs) == resolvedDay && ov == applied) return
        applied = ov
        var moved = false
        for ((id, e) in rows) {
            val item = itemOf(e.row, nowMs, z)
            if (item != e.item) {
                rows[id] = Entry(e.row, item)
                moved = true
            }
        }
        markResolved(nowMs, z)
        if (moved) {
            list = sortedLocked()
            version++
        }
    }

    private fun markResolved(nowMs: Long, z: ZoneId) {
        resolvedZone = z
        resolvedDay = day(nowMs)
    }

    private fun itemOf(row: IndexRow, nowMs: Long, z: ZoneId): MediaItem {
        val set = if (applied.isEmpty) null else applied.find(row.id, row.relativePath, row.name, row.sizeBytes)
        return row.item(nowMs, z, set?.ms, set?.estimated == true)
    }

    /** A new read of [old]'s row keeps what was read from its EXIF while the file is the same. */
    private fun carryExif(old: IndexRow?, fresh: IndexRow): IndexRow =
        if (old != null && old.exif != ExifDate.UNCHECKED && old.sameFile(fresh)) fresh.copy(exif = old.exif) else fresh

    private fun needsExif(e: Entry): Boolean =
        !e.row.isVideo && !e.row.hidden && e.row.exif.state == ExifState.UNCHECKED && e.item.dateSource in FALLBACK &&
            ExifDates.canHold(e.row.mime) && e.row.id !in exifSkip

    private fun maxFetch(): Int = maxOf(FETCH_FLOOR, rows.size / 4)

    private fun sortedLocked(): List<MediaItem> {
        val out = ArrayList<MediaItem>(rows.size)
        // Hidden rows stay in the index for the sync but are never shown (IndexRow.hidden).
        for (e in rows.values) if (!e.row.hidden) out += e.item
        out.sortWith(NEWEST_FIRST)
        return out
    }

    private fun snapshotLocked(): IndexSnapshot? = list?.let { IndexSnapshot(it, version, confirmed, complete = true) }

    private fun dropLocked() {
        rows.clear()
        meta = null
        list = null
        confirmed = false
        cachedNow = null
        exifSkip.clear()
        version++
        store.clear()
    }

    /** A failed write leaves the saved index as it was (writes are all or nothing); the next write saves everything. */
    private inline fun persist(what: String, write: () -> Unit) {
        try {
            traced("Index.write") { write() }
            if (what != "applyExif") writeAll = false
        } catch (e: Exception) {
            log("LibraryIndex.$what: saving failed, the next sync saves everything", e)
            writeAll = true
        }
    }

    companion object {
        /** Rows a first build shows before it has read the rest (several screens, at every density). */
        const val FIRST_WINDOW = 600

        /** Fetching more rows than this (or a quarter of the library) by id costs more than one full read. */
        const val FETCH_FLOOR = 2_000

        private val FALLBACK = setOf(DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN)

        private fun day(ms: Long): Long = Math.floorDiv(ms, 86_400_000L)

        /** Newest first; the id breaks ties so the order is the same on every read (as [MediaSource] sorts). */
        val NEWEST_FIRST: Comparator<MediaItem> = Comparator { a, b ->
            if (a.takenMs != b.takenMs) b.takenMs.compareTo(a.takenMs) else b.id.compareTo(a.id)
        }
    }
}
