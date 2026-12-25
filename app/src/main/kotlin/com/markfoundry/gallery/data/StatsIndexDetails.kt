package com.markfoundry.gallery.data

import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.domain.CameraDetail
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.yield

/** What a photo's EXIF said about the camera. Null fields: the tag is not there. */
data class CameraRead(val make: String?, val model: String?, val lens: String?)

/** Reads the camera details of one photo. null: it could not be opened now (a passing failure, so try again later). */
fun interface CameraReader {
    fun read(item: MediaItem): CameraRead?
}

/**
 * Where the camera details are kept between runs ([SqliteCameraStore] on the phone). It is only a cache of what the
 * photos say: losing it costs a new pass, never a photo.
 */
interface CameraDetailStore {
    fun load(): Map<Long, CameraDetail>

    /** Upserts [rows], all or nothing. */
    fun put(rows: Map<Long, CameraDetail>)

    /** Drops every row whose id is not in [keep]; returns how many. */
    fun prune(keep: Set<Long>): Int

    /** The external volumes the rows may belong to ([CameraPrune]). Empty when none was saved yet. */
    fun volumes(): Set<String> = emptySet()

    fun saveVolumes(volumes: Set<String>) {}

    fun count(): Int

    /** Deletes everything, including the file. Never throws. */
    fun clear()

    fun sizeBytes(): Long
}

/**
 * The camera details pass (docs/STATS.md): reads make, model and lens from each photo's EXIF, [batch] at a time, and
 * saves every batch before the next, so a stop (the screen closed, the phone left the charger, the app killed) loses at
 * most one batch and the next pass goes on with the rest. A photo is read again only when its file changed. The newest
 * photos come first (the library is newest first), so the names of recent cameras appear early. Pure over its
 * [store] and [reader]; the scheduling is in [CameraDetails].
 */
class CameraDetailsPass(private val store: CameraDetailStore, private val reader: CameraReader, private val batch: Int = BATCH) {
    /** [done] photos have details of [total] that can hold EXIF. */
    data class Progress(val done: Int, val total: Int) {
        val fraction: Float get() = if (total <= 0) 1f else (done.toFloat() / total).coerceIn(0f, 1f)

        /** "Reading camera details 4,200 of 15,306" (design 5.46: a count, not a spinner). */
        fun line(locale: Locale = Locale.getDefault()): String {
            val f = NumberFormat.getIntegerInstance(locale)
            return "Reading camera details ${f.format(done)} of ${f.format(total)}"
        }
    }

    enum class Outcome { DONE, STOPPED }

    /** A photo ExifInterface can read the camera from. Videos, GIFs and the rest have none. */
    private fun eligible(item: MediaItem) = isEligible(item)

    fun progress(items: List<MediaItem>, known: Map<Long, CameraDetail>): Progress = progressOf(items, known)

    /**
     * Reads what is missing from [items] (the whole confirmed library when [prune] is on: rows of photos that are gone
     * are dropped). [active] is asked before every batch; false stops the pass. [pause] runs between batches, so the
     * caller can slow it down. A photo that cannot be opened now is skipped for this pass and tried at the next.
     * [onRows] gets each batch once it is saved, so a live count can follow the store without reading it again.
     */
    suspend fun run(
        items: List<MediaItem>,
        onProgress: (Progress) -> Unit = {},
        active: () -> Boolean = { true },
        prune: Boolean = true,
        pause: suspend () -> Unit = { yield() },
        onRows: (Map<Long, CameraDetail>) -> Unit = {},
    ): Outcome {
        if (prune) store.prune(items.mapTo(HashSet(items.size)) { it.id })
        val known = HashMap(store.load())
        val total = progress(items, known)
        val todo = items.filter { eligible(it) && known[it.id]?.sameFileAs(it) != true }
        if (todo.isEmpty()) {
            onProgress(total)
            return Outcome.DONE
        }
        var done = total.done
        for (chunk in todo.chunked(batch)) {
            if (!active()) return Outcome.STOPPED
            val rows = HashMap<Long, CameraDetail>()
            for (item in chunk) {
                val read = reader.read(item) ?: continue
                rows[item.id] = CameraDetail(read.make, read.model, read.lens, item.modifiedSec, item.sizeBytes)
            }
            if (rows.isNotEmpty()) {
                store.put(rows)
                onRows(rows)
            }
            known += rows
            done += rows.size
            onProgress(Progress(done, total.total))
            pause()
        }
        return Outcome.DONE
    }

    companion object {
        const val BATCH = 25

        /** A photo ExifInterface can read the camera from. */
        fun isEligible(item: MediaItem): Boolean = !item.isVideo && ExifDates.canHold(item.mime)

        /** What a pass over [items] still has to read, given the [known] details: pure, so a screen can ask without a pass. */
        fun progressOf(items: List<MediaItem>, known: Map<Long, CameraDetail>): Progress {
            var total = 0
            var done = 0
            for (item in items) {
                if (!isEligible(item)) continue
                total++
                if (known[item.id]?.sameFileAs(item) == true) done++
            }
            return Progress(done, total)
        }

        /**
         * A fingerprint of the work a pass over [items] would do: the photos it can read, each with the file it is now
         * (id, modified time, size). It does not move for a heart, a rename, a move or a video, so a library sync that
         * changes only those does not start the pass again (a start loads the whole camera table).
         */
        fun workKey(items: List<MediaItem>): Long {
            var sum = 0L
            var count = 0
            for (item in items) {
                if (!isEligible(item)) continue
                count++
                sum += IndexCheck.mix(CameraFingerprint.row(item.id, item.modifiedSec, item.sizeBytes))
            }
            return sum * 31 + count
        }
    }
}

/**
 * A fingerprint of the stored camera details (id, modified time and size of each row): it moves when a photo is read
 * again after an edit, which the number of rows never does. The same rows give the same number in any order.
 */
object CameraFingerprint {
    internal fun row(id: Long, modifiedSec: Long, sizeBytes: Long): Long = (id * 31 + modifiedSec) * 31 + sizeBytes

    fun of(rows: Map<Long, CameraDetail>): Long {
        var sum = 0L
        for ((id, d) in rows) sum += IndexCheck.mix(row(id, d.modifiedSec, d.sizeBytes))
        return sum * 31 + rows.size
    }
}

/**
 * Reads make, model and lens with ExifInterface from the file's descriptor (only the EXIF block is read). A failure
 * that may pass (the file is busy, the permission is gone for a moment) is null; anything else (damaged metadata, a
 * format with none) is "read, nothing there", so the same file never makes every pass fail.
 */
class ExifCameraReader(private val context: Context) : CameraReader {
    override fun read(item: MediaItem): CameraRead? {
        val table = if (item.untyped) MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL) else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(table, item.id)
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                val exif = ExifInterface(fd.fileDescriptor)
                CameraRead(
                    make = clean(exif.getAttribute(ExifInterface.TAG_MAKE)),
                    model = clean(exif.getAttribute(ExifInterface.TAG_MODEL)),
                    lens = clean(exif.getAttribute(ExifInterface.TAG_LENS_MODEL)),
                )
            }
        } catch (t: Throwable) {
            if (ExifDates.afterFailure(t) == null) null else CameraRead(null, null, null)
        }
    }

    /** EXIF text is padded with spaces and nulls; an empty or absurdly long value is no value. */
    private fun clean(text: String?): String? = text?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT }

    private companion object {
        const val MAX_TEXT = 80
    }
}

/**
 * The camera details in the library's own folder next to the index: `stats-index.db` in `noBackupFilesDir`, so Android
 * never backs it up. A separate file from `library-index.db` on purpose: that one is a cache of MediaStore that is
 * rebuilt (and emptied) on every schema change or "Rebuild library index", and each row here costs a file read.
 */
class SqliteCameraStore(context: Context) : CameraDetailStore {
    private val app = context.applicationContext
    private val file = File(app.noBackupFilesDir, FILE_NAME)
    private var helper: Helper? = null

    private inner class Helper : SQLiteOpenHelper(app, file.path, null, SCHEMA) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE camera (id INTEGER PRIMARY KEY, modified INTEGER NOT NULL, size INTEGER NOT NULL, make TEXT, model TEXT, lens TEXT)")
            db.execSQL(CREATE_VOLUMES)
        }

        // 1 to 2 adds the volumes table and keeps every row: the cache costs a file read per photo, never throw it away.
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 1) recreate(db) else db.execSQL(CREATE_VOLUMES)
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = recreate(db)

        private fun recreate(db: SQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS camera")
            db.execSQL("DROP TABLE IF EXISTS volume")
            onCreate(db)
        }
    }

    private fun db(): SQLiteDatabase = (helper ?: Helper().also { helper = it }).writableDatabase

    @Synchronized
    override fun load(): Map<Long, CameraDetail> {
        val out = HashMap<Long, CameraDetail>()
        var after = Long.MIN_VALUE
        while (true) {
            var n = 0
            db().rawQuery("SELECT id, modified, size, make, model, lens FROM camera WHERE id > ? ORDER BY id LIMIT $PAGE", arrayOf(after.toString())).use { c ->
                while (c.moveToNext()) {
                    after = c.getLong(0)
                    out[after] = CameraDetail(
                        make = c.getString(3), model = c.getString(4), lens = c.getString(5), modifiedSec = c.getLong(1), sizeBytes = c.getLong(2),
                    )
                    n++
                }
            }
            if (n < PAGE) return out
        }
    }

    @Synchronized
    override fun put(rows: Map<Long, CameraDetail>) = write { db ->
        val insert = db.compileStatement("INSERT OR REPLACE INTO camera (id, modified, size, make, model, lens) VALUES (?, ?, ?, ?, ?, ?)")
        for ((id, d) in rows) {
            insert.clearBindings()
            insert.bindLong(1, id)
            insert.bindLong(2, d.modifiedSec)
            insert.bindLong(3, d.sizeBytes)
            d.make?.let { insert.bindString(4, it) }
            d.model?.let { insert.bindString(5, it) }
            d.lens?.let { insert.bindString(6, it) }
            insert.executeInsert()
        }
    }

    @Synchronized
    override fun prune(keep: Set<Long>): Int {
        val gone = load().keys.filter { it !in keep }
        if (gone.isEmpty()) return 0
        write { db ->
            val delete = db.compileStatement("DELETE FROM camera WHERE id = ?")
            for (id in gone) {
                delete.bindLong(1, id)
                delete.executeUpdateDelete()
            }
        }
        return gone.size
    }

    @Synchronized
    override fun volumes(): Set<String> {
        val out = HashSet<String>()
        db().rawQuery("SELECT name FROM volume", null).use { while (it.moveToNext()) out += it.getString(0) }
        return out
    }

    @Synchronized
    override fun saveVolumes(volumes: Set<String>) = write { db ->
        db.execSQL("DELETE FROM volume")
        val insert = db.compileStatement("INSERT INTO volume (name) VALUES (?)")
        for (v in volumes) {
            insert.clearBindings()
            insert.bindString(1, v)
            insert.executeInsert()
        }
    }

    @Synchronized
    override fun count(): Int = db().rawQuery("SELECT COUNT(*) FROM camera", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    @Synchronized
    override fun clear() {
        runCatching { helper?.close() }
        helper = null
        runCatching { SQLiteDatabase.deleteDatabase(file) }
    }

    override fun sizeBytes(): Long = listOf("", "-wal", "-shm", "-journal").sumOf { File(file.path + it).length() }

    private inline fun write(block: (SQLiteDatabase) -> Unit) {
        val db = db()
        db.beginTransactionNonExclusive()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        const val FILE_NAME = "stats-index.db"
        private const val SCHEMA = 2
        private const val CREATE_VOLUMES = "CREATE TABLE IF NOT EXISTS volume (name TEXT PRIMARY KEY)"
        private const val PAGE = 4_000
    }
}
