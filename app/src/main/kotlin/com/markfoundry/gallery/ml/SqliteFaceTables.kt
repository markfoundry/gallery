package com.markfoundry.gallery.ml

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/**
 * [FaceTables] in one SQLite file (People keeps it in noBackupFilesDir). Rows only: embeddings and names
 * arrive already sealed. A schema change drops the tables: face data can always be rebuilt by scanning.
 */
class SqliteFaceTables(context: Context, file: File) : FaceTables {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, file.absolutePath, null, VERSION) {
        override fun onCreate(db: SQLiteDatabase) = SCHEMA.forEach(db::execSQL)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            TABLES.forEach { db.execSQL("DROP TABLE IF EXISTS $it") }
            onCreate(db)
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onUpgrade(db, oldVersion, newVersion)
    }

    private val db: SQLiteDatabase get() = helper.writableDatabase

    override fun <T> transaction(block: () -> T): T {
        val d = db
        d.beginTransaction()
        try {
            val r = block()
            d.setTransactionSuccessful()
            return r
        } finally {
            d.endTransaction()
        }
    }

    override fun meta(key: String): String? =
        db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    override fun setMeta(key: String, value: String?) {
        if (value == null) db.delete("meta", "key = ?", arrayOf(key))
        else db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun photos(): List<PhotoMarker> = db.rawQuery("SELECT id, version, faces, failed FROM photos", null).use { c ->
        c.rows { PhotoMarker(it.getLong(0), it.getLong(1), it.getInt(2), it.getInt(3) != 0) }
    }

    override fun putPhotos(rows: Collection<PhotoMarker>) {
        val st = db.compileStatement("INSERT OR REPLACE INTO photos (id, version, faces, failed) VALUES (?, ?, ?, ?)")
        for (r in rows) {
            st.clearBindings()
            st.bindLong(1, r.photoId); st.bindLong(2, r.version); st.bindLong(3, r.faces.toLong()); st.bindLong(4, if (r.failed) 1 else 0)
            st.executeInsert()
        }
        st.close()
    }

    override fun deletePhotos(ids: Collection<Long>) = deleteIn("photos", ids)

    override fun faces(): List<FaceRow> = db.rawQuery(
        "SELECT id, photo_id, x, y, w, h, score, yaw, person_id, user_assigned, confidence, template FROM faces", null,
    ).use { c ->
        c.rows {
            FaceRow(
                id = it.getLong(0), photoId = it.getLong(1), box = Box(it.getFloat(2), it.getFloat(3), it.getFloat(4), it.getFloat(5)),
                score = it.getFloat(6), yaw = it.getFloat(7), personId = if (it.isNull(8)) null else it.getLong(8),
                userAssigned = it.getInt(9) != 0, confidence = it.getFloat(10), template = it.getBlob(11),
            )
        }
    }

    override fun insertFaces(rows: Collection<FaceRow>) {
        val st = db.compileStatement(
            "INSERT OR REPLACE INTO faces (id, photo_id, x, y, w, h, score, yaw, person_id, user_assigned, confidence, template) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        )
        for (r in rows) {
            st.clearBindings()
            st.bindLong(1, r.id); st.bindLong(2, r.photoId)
            st.bindDouble(3, r.box.x.toDouble()); st.bindDouble(4, r.box.y.toDouble()); st.bindDouble(5, r.box.w.toDouble()); st.bindDouble(6, r.box.h.toDouble())
            st.bindDouble(7, r.score.toDouble()); st.bindDouble(8, r.yaw.toDouble())
            if (r.personId == null) st.bindNull(9) else st.bindLong(9, r.personId)
            st.bindLong(10, if (r.userAssigned) 1 else 0); st.bindDouble(11, r.confidence.toDouble()); st.bindBlob(12, r.template)
            st.executeInsert()
        }
        st.close()
    }

    override fun updateAssignments(rows: Collection<FaceAssignment>) {
        val st = db.compileStatement("UPDATE faces SET person_id = ?, user_assigned = ?, confidence = ? WHERE id = ?")
        for (r in rows) {
            st.clearBindings()
            if (r.personId == null) st.bindNull(1) else st.bindLong(1, r.personId)
            st.bindLong(2, if (r.userAssigned) 1 else 0); st.bindDouble(3, r.confidence.toDouble()); st.bindLong(4, r.id)
            st.executeUpdateDelete()
        }
        st.close()
    }

    override fun deleteFaces(ids: Collection<Long>) = deleteIn("faces", ids)

    override fun persons(): List<PersonRow> = db.rawQuery(
        "SELECT id, name, hidden, user_created, cover_face_id, exemplars FROM persons", null,
    ).use { c ->
        c.rows {
            PersonRow(
                id = it.getLong(0), name = if (it.isNull(1)) null else it.getBlob(1), hidden = it.getInt(2) != 0, userCreated = it.getInt(3) != 0,
                coverFaceId = if (it.isNull(4)) null else it.getLong(4),
                exemplars = it.getString(5).split(',').mapNotNull(String::toLongOrNull),
            )
        }
    }

    override fun putPersons(rows: Collection<PersonRow>) {
        val st = db.compileStatement("INSERT OR REPLACE INTO persons (id, name, hidden, user_created, cover_face_id, exemplars) VALUES (?, ?, ?, ?, ?, ?)")
        for (r in rows) {
            st.clearBindings()
            st.bindLong(1, r.id)
            if (r.name == null) st.bindNull(2) else st.bindBlob(2, r.name)
            st.bindLong(3, if (r.hidden) 1 else 0); st.bindLong(4, if (r.userCreated) 1 else 0)
            if (r.coverFaceId == null) st.bindNull(5) else st.bindLong(5, r.coverFaceId)
            st.bindString(6, r.exemplars.joinToString(","))
            st.executeInsert()
        }
        st.close()
    }

    override fun deletePersons(ids: Collection<Long>) = deleteIn("persons", ids)

    override fun cannotLinks(): List<CannotLink> = db.rawQuery("SELECT photo_id, x, y, w, h, person_id FROM cannot_link", null).use { c ->
        c.rows { CannotLink(it.getLong(0), Box(it.getFloat(1), it.getFloat(2), it.getFloat(3), it.getFloat(4)), it.getLong(5)) }
    }

    override fun replaceCannotLinks(rows: Collection<CannotLink>) {
        db.delete("cannot_link", null, null)
        for (l in rows) {
            db.insert("cannot_link", null, ContentValues().apply {
                put("photo_id", l.photoId); put("x", l.box.x); put("y", l.box.y); put("w", l.box.w); put("h", l.box.h); put("person_id", l.personId)
            })
        }
    }

    override fun notSame(): List<PersonPair> = db.rawQuery("SELECT a, b FROM not_same", null).use { c ->
        c.rows { PersonPair.of(it.getLong(0), it.getLong(1)) }
    }

    override fun replaceNotSame(rows: Collection<PersonPair>) {
        db.delete("not_same", null, null)
        for (p in rows) db.insert("not_same", null, ContentValues().apply { put("a", p.a); put("b", p.b) })
    }

    override fun clear() {
        for (t in TABLES) if (t != "meta") db.delete(t, null, null)
    }

    override fun close() = helper.close()

    private fun deleteIn(table: String, ids: Collection<Long>) {
        for (chunk in ids.chunked(500)) db.execSQL("DELETE FROM $table WHERE id IN (${chunk.joinToString(",")})")
    }

    private inline fun <T> Cursor.rows(map: (Cursor) -> T): List<T> {
        val out = ArrayList<T>(count.coerceAtLeast(0))
        while (moveToNext()) out += map(this)
        return out
    }

    private companion object {
        const val VERSION = 1
        val TABLES = listOf("meta", "photos", "faces", "persons", "cannot_link", "not_same")
        val SCHEMA = listOf(
            "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            "CREATE TABLE photos (id INTEGER PRIMARY KEY, version INTEGER NOT NULL, faces INTEGER NOT NULL, failed INTEGER NOT NULL)",
            "CREATE TABLE faces (id INTEGER PRIMARY KEY, photo_id INTEGER NOT NULL, x REAL NOT NULL, y REAL NOT NULL, w REAL NOT NULL, " +
                "h REAL NOT NULL, score REAL NOT NULL, yaw REAL NOT NULL, person_id INTEGER, user_assigned INTEGER NOT NULL, " +
                "confidence REAL NOT NULL, template BLOB NOT NULL)",
            "CREATE INDEX faces_photo ON faces (photo_id)",
            "CREATE INDEX faces_person ON faces (person_id)",
            "CREATE TABLE persons (id INTEGER PRIMARY KEY, name BLOB, hidden INTEGER NOT NULL, user_created INTEGER NOT NULL, " +
                "cover_face_id INTEGER, exemplars TEXT NOT NULL)",
            "CREATE TABLE cannot_link (photo_id INTEGER NOT NULL, x REAL NOT NULL, y REAL NOT NULL, w REAL NOT NULL, h REAL NOT NULL, person_id INTEGER NOT NULL)",
            "CREATE TABLE not_same (a INTEGER NOT NULL, b INTEGER NOT NULL, PRIMARY KEY (a, b))",
        )
    }
}
