package com.markfoundry.gallery.data

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.CleanupFormat
import com.markfoundry.gallery.edit.Raster
import com.markfoundry.gallery.edit.toRaster
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.gallery.perf.ScanThreads
import com.markfoundry.gallery.perf.ScanYielded
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The cleanup hash index: one SQLite table in app-private storage keyed by media id, holding the
 * generation and size the hashes were computed for (see [ScanDiff.isFresh]), and the keys of the sets
 * the user ignored. Not backed up (allowBackup is false for the whole app).
 */
class SqliteHashStore(context: Context) : SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION), HashStore {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE hashes (
                media_id INTEGER PRIMARY KEY, generation INTEGER NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL,
                sha256 TEXT, dhash INTEGER, phash INTEGER, blur REAL, detail REAL, has_gps INTEGER)""",
        )
        createIgnored(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Version 2 only adds the ignored sets: keep the hashes (a full rehash costs minutes on a big library).
            createIgnored(db)
            return
        }
        // A cache: rebuilding it is always safe.
        db.execSQL("DROP TABLE IF EXISTS hashes")
        db.execSQL("DROP TABLE IF EXISTS ignored_sets")
        onCreate(db)
    }

    private fun createIgnored(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS ignored_sets (set_key TEXT PRIMARY KEY)")
    }

    override fun ignoredSets(): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT set_key FROM ignored_sets", null).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }

    override fun setIgnored(key: String, ignored: Boolean) {
        if (ignored) {
            writableDatabase.insertWithOnConflict("ignored_sets", null, ContentValues().apply { put("set_key", key) }, SQLiteDatabase.CONFLICT_IGNORE)
        } else {
            writableDatabase.delete("ignored_sets", "set_key = ?", arrayOf(key))
        }
    }

    override fun loadAll(): Map<Long, HashRecord> {
        val out = HashMap<Long, HashRecord>()
        readableDatabase.rawQuery("SELECT media_id, generation, size, modified, sha256, dhash, phash, blur, detail, has_gps FROM hashes", null).use { c ->
            while (c.moveToNext()) {
                out[c.getLong(0)] = HashRecord(
                    id = c.getLong(0), generation = c.getLong(1), size = c.getLong(2), modifiedSec = c.getLong(3),
                    sha256 = if (c.isNull(4)) null else c.getString(4),
                    dHash = if (c.isNull(5)) null else c.getLong(5),
                    pHash = if (c.isNull(6)) null else c.getLong(6),
                    blur = if (c.isNull(7)) null else c.getFloat(7),
                    detail = if (c.isNull(8)) null else c.getFloat(8),
                    hasLocation = if (c.isNull(9)) null else c.getInt(9) == 1,
                )
            }
        }
        return out
    }

    override fun upsert(records: Collection<HashRecord>) {
        if (records.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in records) {
                val v = ContentValues().apply {
                    put("media_id", r.id); put("generation", r.generation); put("size", r.size); put("modified", r.modifiedSec)
                    put("sha256", r.sha256); put("dhash", r.dHash); put("phash", r.pHash); put("blur", r.blur); put("detail", r.detail)
                    put("has_gps", r.hasLocation?.let { if (it) 1 else 0 })
                }
                db.insertWithOnConflict("hashes", null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun delete(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (id in ids) db.delete("hashes", "media_id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private companion object {
        const val NAME = "cleanup_index.db"
        const val VERSION = 2
    }
}

/** MediaStore behind [ScanSource]: its own small query for GENERATION_MODIFIED, system thumbnails. */
class MediaStoreScanSource(context: Context) : ScanSource {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val canLocate = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun generations(): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        fun args(selection: String) = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
        }
        MediaQuery.both(null, MediaQuery.liveGate) {
            resolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.GENERATION_MODIFIED), args(it), null,
            )
        }?.use { c -> while (c.moveToNext()) out[c.getLong(0)] = c.getLong(1) }
        return out
    }

    // The original bytes (not the GPS-redacted copy) when allowed, so identical files hash the same as on disk.
    override fun open(item: MediaItem): InputStream? =
        resolver.openInputStream(if (canLocate) MediaStore.setRequireOriginal(item.uri) else item.uri)

    override fun thumbnail(item: MediaItem): Raster? = decodeOrNull {
        resolver.loadThumbnail(item.uri, Size(256, 256), null).let { bmp -> bmp.toRaster().also { bmp.recycle() } }
    }

    override fun hasLocation(item: MediaItem): Boolean {
        if (!canLocate) return false
        return try {
            resolver.openFileDescriptor(MediaStore.setRequireOriginal(item.uri), "r")?.use { pfd ->
                ExifInterface(pfd.fileDescriptor).latLong != null
            } ?: false
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * What the Cleanup screens show. [report] keeps the last finished analysis while a new one runs; during a first
 * analysis it is the partial report (see [CleanupReport.ready]).
 */
data class CleanupState(
    val progress: ScanProgress? = null,
    val report: CleanupReport? = null,
    val running: Boolean = false,
    val error: String? = null,
) {
    /**
     * The status line of the Library's Cleanup tool card (5.16): "6.2 GB found" (the overview headline's default
     * selection), "2.1 GB to review" when nothing is pre-selected, "Nothing to clean", "Checking...", or null before the
     * first analysis.
     */
    fun toolStatus(): String? {
        val r = report
        return when {
            r != null && r.complete -> r.total.let { t ->
                when {
                    t.bytes <= 0 -> "Nothing to clean"
                    t.preselected -> "${CleanupFormat.size(t.bytes)} found"
                    else -> "${CleanupFormat.size(t.bytes)} to review"
                }
            }
            running -> "Checking..."
            else -> null
        }
    }
}

/**
 * Process-wide owner of the cleanup analysis, so it keeps running and its result stays when the
 * screen is left and reopened. WorkManager (charging, idle) can drive [start] later.
 */
class CleanupEngine private constructor(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = SqliteHashStore(app)
    private val source = MediaStoreScanSource(app)
    private val _state = MutableStateFlow(CleanupState())
    val state: StateFlow<CleanupState> = _state.asStateFlow()
    private val _ignored = MutableStateFlow<Set<String>>(emptySet())

    /** Keys of the sets the user ignored ([DuplicateSet.key], [SimilarSet.key]); apply with [CleanupReport.live]. */
    val ignored: StateFlow<Set<String>> = _ignored.asStateFlow()
    private var job: Job? = null
    private var lastKey: Long? = null

    init {
        scope.launch {
            val saved = try {
                store.ignoredSets()
            } catch (_: Exception) {
                emptySet()
            }
            _ignored.update { it + saved }
        }
    }

    /** "Ignore this set" and its Undo; kept in the index database so the set stays away after a rescan. */
    fun setIgnored(key: String, ignored: Boolean) {
        _ignored.update { if (ignored) it + key else it - key }
        scope.launch {
            try {
                store.setIgnored(key, ignored)
            } catch (_: Exception) {
                // The choice still holds for this session.
            }
        }
    }

    /**
     * Analyses [library] minus hidden folders (trash is never in the library list; the vault never
     * is either). Does nothing if the same library was already analysed and [force] is false.
     */
    fun start(library: List<MediaItem>, force: Boolean = false) {
        val hidden = OrganizeStores.albumPrefs(app).flow.value.hidden
        val items = library.filterNot { Albums.keyOf(it) in hidden }
        // A fingerprint of ids, sizes and modified times: the same library twice is not scanned twice.
        val key = items.fold(-0x340d631b7bdddcdbL) { h, it -> ((h xor it.id) * 0x100000001b3L xor it.sizeBytes) * 0x100000001b3L xor it.modifiedSec }
        // A partial report (a scan cancelled half way) does not count: that library still needs finishing.
        if (!force && key == lastKey && (_state.value.running || _state.value.report?.complete == true)) return
        lastKey = key
        job?.cancel()
        job = scope.launch {
            _state.update { it.copy(running = true, error = null) }
            val scan = ScanJob(JOB, JobPriority.USER)
            try {
                // Screenshots and large files need no hashing: they show at once, even while another scan holds the gate.
                _state.update { s -> if (s.report == null) s.copy(report = CleanupReport.metadataOnly(items)) else s }
                var report: CleanupReport? = null
                while (report == null) {
                    // One heavy scan at a time (Perf.gate). A "Scan now" elsewhere takes the gate: this scan waits for it and
                    // goes on from the records it saved (every 50 files).
                    report = Perf.gated(scan, busy = { null }) { run ->
                        try {
                            withContext(ScanThreads.dispatcher) {
                                val running = coroutineContext[Job]
                                val pacing = run.pacing { running?.isActive == false || run.shouldYield() }
                                CleanupScanner(source, store, pacing = pacing).scan(
                                    items,
                                    onProgress = { p -> _state.update { it.copy(progress = p) } },
                                    // A finished earlier report stays until this one finishes (5.46: keep the previous state).
                                    onPartial = { partial -> _state.update { s -> if (s.report?.complete == true) s else s.copy(report = partial) } },
                                )
                            }
                        } catch (_: ScanYielded) {
                            null
                        }
                    }
                }
                _state.update { it.copy(report = report, running = false) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(running = false, error = "CleanupEngine.start: ${e.message}") }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        _state.update { it.copy(running = false) }
    }

    companion object {
        const val JOB = "Cleanup"

        @Volatile private var instance: CleanupEngine? = null

        fun get(context: Context): CleanupEngine = instance ?: synchronized(this) {
            instance ?: CleanupEngine(context).also { instance = it }
        }
    }
}
