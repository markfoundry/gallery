package com.markfoundry.gallery.data

import android.content.Context
import android.database.Cursor
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import java.io.File

/**
 * The library index on disk: one SQLite file in the app's no-backup folder (`noBackupFilesDir/library-index.db`, so
 * Android never backs it up or moves it to another phone; the backup rules exclude every domain anyway). It holds the
 * light rows of [IndexRow] and a small meta table. Plain SQLiteOpenHelper, no Room.
 *
 * Versioning: the file is a cache of MediaStore, so a schema change is a rebuild, not a migration. [SCHEMA] moving
 * either way (an update or a downgrade) drops both tables; the index then reads MediaStore again. A damaged file is
 * deleted by the error handler, and any failure to read it makes [LibraryIndex] delete it and rebuild.
 */
class SqliteIndexStore(context: Context) : IndexStore {
    private val app = context.applicationContext
    private val file = File(app.noBackupFilesDir, FILE_NAME)
    private var helper: Helper? = null

    private inner class Helper : SQLiteOpenHelper(app, file.path, null, SCHEMA, DefaultDatabaseErrorHandler()) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE media (
                    id INTEGER PRIMARY KEY, video INTEGER NOT NULL, mime TEXT NOT NULL, name TEXT NOT NULL,
                    taken INTEGER NOT NULL, added INTEGER NOT NULL, modified INTEGER NOT NULL, size INTEGER NOT NULL,
                    width INTEGER NOT NULL, height INTEGER NOT NULL, duration INTEGER NOT NULL, bucket TEXT NOT NULL,
                    path TEXT NOT NULL, favorite INTEGER NOT NULL, expires INTEGER NOT NULL, gen INTEGER NOT NULL,
                    name_ms INTEGER, name_local INTEGER NOT NULL, exif_state INTEGER NOT NULL, exif_local INTEGER NOT NULL,
                    exif_offset INTEGER, untyped INTEGER NOT NULL, hidden INTEGER NOT NULL
                )""",
            )
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = recreate(db)

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = recreate(db)

        private fun recreate(db: SQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS media")
            db.execSQL("DROP TABLE IF EXISTS meta")
            onCreate(db)
        }
    }

    private fun db(): SQLiteDatabase = (helper ?: Helper().also { helper = it }).writableDatabase

    @Synchronized
    override fun load(): SavedIndex? {
        val db = db()
        val meta = readMeta(db) ?: return null
        val rows = ArrayList<IndexRow>()
        val strings = HashMap<String, String>()
        // Pages by id (the table's own order, free to seek): small cursor windows, never one huge one.
        var after = Long.MIN_VALUE
        while (true) {
            var n = 0
            db.rawQuery("SELECT $COLUMNS FROM media WHERE id > ? ORDER BY id LIMIT $PAGE", arrayOf(after.toString())).use { c ->
                while (c.moveToNext()) {
                    val r = row(c, strings)
                    rows += r
                    after = r.id
                    n++
                }
            }
            if (n < PAGE) break
        }
        return SavedIndex(rows, meta)
    }

    @Synchronized
    override fun replace(rows: Collection<IndexRow>, meta: IndexMeta) {
        write { db ->
            db.execSQL("DELETE FROM media")
            val insert = db.compileStatement(INSERT)
            for (r in rows) bind(insert, r).executeInsert()
            writeMeta(db, meta)
        }
        // A full write fills the write-ahead log with the whole table: fold it into the file now, so the size on disk
        // (Settings > Privacy) is the index's own.
        // (Size only: a failed checkpoint is no failed write.)
        runCatching { db().rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
    }

    @Synchronized
    override fun apply(upserts: Collection<IndexRow>, deletes: Collection<Long>, meta: IndexMeta) = write { db ->
        val insert = db.compileStatement(INSERT)
        for (r in upserts) bind(insert, r).executeInsert()
        val delete = db.compileStatement("DELETE FROM media WHERE id = ?")
        for (id in deletes) {
            delete.bindLong(1, id)
            delete.executeUpdateDelete()
        }
        writeMeta(db, meta)
    }

    @Synchronized
    override fun updateExif(rows: Collection<IndexRow>) = write { db ->
        val update = db.compileStatement("UPDATE media SET exif_state = ?, exif_local = ?, exif_offset = ? WHERE id = ?")
        for (r in rows) {
            update.bindLong(1, r.exif.state.ordinal.toLong())
            update.bindLong(2, r.exif.localMs)
            r.exif.offsetMinutes?.let { update.bindLong(3, it.toLong()) } ?: update.bindNull(3)
            update.bindLong(4, r.id)
            update.executeUpdateDelete()
        }
    }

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

    private fun readMeta(db: SQLiteDatabase): IndexMeta? {
        val values = HashMap<String, String>()
        db.rawQuery("SELECT key, value FROM meta", null).use { c -> while (c.moveToNext()) values[c.getString(0)] = c.getString(1) }
        val access = values["access"]?.let { a -> Access.entries.firstOrNull { it.name == a } } ?: return null
        val rules = values["rules"]?.toIntOrNull() ?: return null
        val volumes = values["volumes"].orEmpty().lines().filter { it.isNotEmpty() }.map { line ->
            val (name, version, generation) = line.split('\t')
            VolumeStamp(name, version, generation.toLong())
        }
        return IndexMeta(access, volumes, rules)
    }

    private fun writeMeta(db: SQLiteDatabase, meta: IndexMeta) {
        db.execSQL("DELETE FROM meta")
        val volumes = meta.volumes.joinToString("\n") { "${it.name}\t${it.version}\t${it.generation}" }
        for ((k, v) in listOf("access" to meta.access.name, "rules" to meta.rules.toString(), "volumes" to volumes)) {
            db.execSQL("INSERT INTO meta (key, value) VALUES (?, ?)", arrayOf(k, v))
        }
    }

    private fun bind(s: SQLiteStatement, r: IndexRow): SQLiteStatement {
        s.clearBindings()
        s.bindLong(1, r.id)
        s.bindLong(2, if (r.isVideo) 1 else 0)
        s.bindString(3, r.mime)
        s.bindString(4, r.name)
        s.bindLong(5, r.takenMs)
        s.bindLong(6, r.addedSec)
        s.bindLong(7, r.modifiedSec)
        s.bindLong(8, r.sizeBytes)
        s.bindLong(9, r.width.toLong())
        s.bindLong(10, r.height.toLong())
        s.bindLong(11, r.durationMs)
        s.bindString(12, r.bucket)
        s.bindString(13, r.relativePath)
        s.bindLong(14, if (r.favorite) 1 else 0)
        s.bindLong(15, r.expiresSec)
        s.bindLong(16, r.generation)
        r.nameDate?.let { s.bindLong(17, it.ms) } ?: s.bindNull(17)
        s.bindLong(18, if (r.nameDate?.local == true) 1 else 0)
        s.bindLong(19, r.exif.state.ordinal.toLong())
        s.bindLong(20, r.exif.localMs)
        r.exif.offsetMinutes?.let { s.bindLong(21, it.toLong()) } ?: s.bindNull(21)
        s.bindLong(22, if (r.untyped) 1 else 0)
        s.bindLong(23, if (r.hidden) 1 else 0)
        return s
    }

    private fun row(c: Cursor, strings: HashMap<String, String>): IndexRow {
        fun shared(i: Int): String = c.getString(i).let { s -> strings.getOrPut(s) { s } }
        val exifState = ExifState.entries.getOrElse(c.getInt(18)) { ExifState.UNCHECKED }
        return IndexRow(
            id = c.getLong(0),
            isVideo = c.getInt(1) == 1,
            mime = shared(2),
            name = c.getString(3),
            takenMs = c.getLong(4),
            addedSec = c.getLong(5),
            modifiedSec = c.getLong(6),
            sizeBytes = c.getLong(7),
            width = c.getInt(8),
            height = c.getInt(9),
            durationMs = c.getLong(10),
            bucket = shared(11),
            relativePath = shared(12),
            favorite = c.getInt(13) == 1,
            expiresSec = c.getLong(14),
            generation = c.getLong(15),
            nameDate = if (c.isNull(16)) null else NameDate(c.getLong(16), c.getInt(17) == 1),
            exif = if (exifState == ExifState.UNCHECKED) ExifDate.UNCHECKED else ExifDate(exifState, c.getLong(19), if (c.isNull(20)) null else c.getInt(20)),
            untyped = c.getInt(21) == 1,
            hidden = c.getInt(22) == 1,
        )
    }

    companion object {
        /** Bump on any change to the tables: the file is then rebuilt from MediaStore. 2: untyped and hidden (formats). */
        const val SCHEMA = 2
        const val FILE_NAME = "library-index.db"
        private const val PAGE = 4_000
        private const val COLUMNS = "id, video, mime, name, taken, added, modified, size, width, height, duration, bucket, path, " +
            "favorite, expires, gen, name_ms, name_local, exif_state, exif_local, exif_offset, untyped, hidden"
        private const val INSERT = "INSERT OR REPLACE INTO media ($COLUMNS) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    }
}
