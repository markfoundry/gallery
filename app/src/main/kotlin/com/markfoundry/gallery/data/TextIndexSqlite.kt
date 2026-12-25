package com.markfoundry.gallery.data

import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.markfoundry.gallery.domain.TextSnapshot
import com.markfoundry.gallery.ml.PhotoMarker
import java.io.File

/**
 * [TextIndexStore] in one SQLite file in the app's no-backup folder (`noBackupFilesDir/livetext/text-index.db`: Android
 * never backs it up or moves it to another phone). Its own file, not the library index's: that one is a cache of
 * MediaStore that is rebuilt freely, while this one holds hours of work.
 *
 * One row per photo (`id`, `version`, `lines`, `failed`, `missing`, `raw`, `norm`). A search reads every `norm` once into a
 * [TextSnapshot] and scans it in memory ([snapshot]), so no SQLite full-text module is involved (docs/LIVE-TEXT.md says why).
 * The text is stored as it was read, not encrypted: the file is private to the app, like the library index beside it, and
 * the Privacy page says so. A damaged file is deleted by the error handler and starts again empty.
 */
class SqliteTextIndexStore(context: Context) : TextIndexStore {
    private val app = context.applicationContext
    private val file = File(File(app.noBackupFilesDir, DIR), FILE_NAME)
    private var helper: Helper? = null

    /** Changes with every write, so a search can tell whether the snapshot it holds is still current. */
    @Volatile var generation: Long = 0
        private set

    private inner class Helper : SQLiteOpenHelper(app, file.path, null, SCHEMA, DefaultDatabaseErrorHandler()) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE text (id INTEGER PRIMARY KEY, version INTEGER NOT NULL, lines INTEGER NOT NULL, " +
                    "failed INTEGER NOT NULL, missing INTEGER NOT NULL, raw TEXT NOT NULL, norm TEXT NOT NULL)",
            )
        }

        // A schema change is a rebuild: the text is read from the photos again.
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = recreate(db)

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = recreate(db)

        private fun recreate(db: SQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS text")
            onCreate(db)
        }
    }

    private fun db(): SQLiteDatabase {
        file.parentFile?.mkdirs()
        return (helper ?: Helper().also { helper = it }).writableDatabase
    }

    /** Whether the file exists: reading the state of an index nobody has built must not create it. */
    fun exists(): Boolean = file.isFile

    @Synchronized
    override fun markers(): Map<Long, PhotoMarker> {
        val out = HashMap<Long, PhotoMarker>()
        db().rawQuery("SELECT id, version, lines, failed FROM text", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = PhotoMarker(c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3) == 1)
        }
        return out
    }

    @Synchronized
    override fun missingSince(): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        db().rawQuery("SELECT id, missing FROM text WHERE missing != 0", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = c.getLong(1)
        }
        return out
    }

    @Synchronized
    override fun put(records: List<TextRecord>) {
        if (records.isEmpty()) return
        write { db ->
            val insert = db.compileStatement("INSERT OR REPLACE INTO text (id, version, lines, failed, missing, raw, norm) VALUES (?, ?, ?, ?, 0, ?, ?)")
            for (r in records) {
                insert.clearBindings()
                insert.bindLong(1, r.photoId)
                insert.bindLong(2, r.version)
                insert.bindLong(3, r.lines.toLong())
                insert.bindLong(4, if (r.failed) 1 else 0)
                insert.bindString(5, r.raw)
                insert.bindString(6, r.norm)
                insert.executeInsert()
            }
        }
    }

    @Synchronized
    override fun forget(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        write { db ->
            val delete = db.compileStatement("DELETE FROM text WHERE id = ?")
            for (id in ids) {
                delete.bindLong(1, id)
                delete.executeUpdateDelete()
            }
        }
    }

    @Synchronized
    override fun setMissing(since: Map<Long, Long>) {
        val current = missingSince()
        if (current == since) return
        write { db ->
            val update = db.compileStatement("UPDATE text SET missing = ? WHERE id = ?")
            for ((id, t) in since) if (current[id] != t) {
                update.bindLong(1, t)
                update.bindLong(2, id)
                update.executeUpdateDelete()
            }
            for (id in current.keys) if (id !in since) {
                update.bindLong(1, 0)
                update.bindLong(2, id)
                update.executeUpdateDelete()
            }
        }
    }

    @Synchronized
    override fun snapshot(): TextSnapshot {
        val ids = ArrayList<Long>()
        val norms = ArrayList<String>()
        db().rawQuery("SELECT id, norm FROM text WHERE norm != '' ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                ids += c.getLong(0)
                norms += c.getString(1)
            }
        }
        return TextSnapshot(ids.toLongArray(), norms.toTypedArray())
    }

    @Synchronized
    override fun raw(ids: Collection<Long>): Map<Long, String> {
        val out = HashMap<Long, String>()
        for (chunk in ids.chunked(CHUNK)) {
            val marks = chunk.joinToString(",") { "?" }
            db().rawQuery("SELECT id, raw FROM text WHERE id IN ($marks)", chunk.map { it.toString() }.toTypedArray()).use { c ->
                while (c.moveToNext()) out[c.getLong(0)] = c.getString(1)
            }
        }
        return out
    }

    @Synchronized
    override fun counts(): TextCounts =
        db().rawQuery("SELECT COUNT(*), COALESCE(SUM(CASE WHEN norm != '' THEN 1 ELSE 0 END), 0) FROM text", null).use { c ->
            if (c.moveToFirst()) TextCounts(c.getInt(0), c.getInt(1)) else TextCounts(0, 0)
        }

    @Synchronized
    override fun clear() {
        generation++
        runCatching { helper?.close() }
        helper = null
        runCatching { SQLiteDatabase.deleteDatabase(file) }
    }

    override fun sizeBytes(): Long = listOf("", "-wal", "-shm", "-journal").sumOf { File(file.path + it).length() }

    private inline fun write(block: (SQLiteDatabase) -> Unit) {
        generation++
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
        /** Bump on any change to the table: the index is then rebuilt from the photos. */
        const val SCHEMA = 1
        const val DIR = "livetext"
        const val FILE_NAME = "text-index.db"
        private const val CHUNK = 500
    }
}
