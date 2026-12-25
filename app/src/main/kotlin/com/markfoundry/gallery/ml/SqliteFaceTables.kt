package com.markfoundry.gallery.ml

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import java.io.File

/**
 * [FaceTables] in one SQLite file (People keeps it in noBackupFilesDir). Rows only: embeddings and names
 * arrive already sealed. The SQL is in [FaceSql] (compiled against the schema in a JVM test); this class only runs it,
 * which needs Android. A schema change drops the tables (see [FaceSql.VERSION] before changing it).
 */
class SqliteFaceTables(context: Context, file: File) : FaceTables {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, file.absolutePath, null, FaceSql.VERSION) {
        override fun onCreate(db: SQLiteDatabase) = FaceSql.SCHEMA.forEach(db::execSQL)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            FaceSql.TABLES.forEach { db.execSQL("DROP TABLE IF EXISTS $it") }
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
        db.rawQuery(FaceSql.SELECT_META, arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    override fun setMeta(key: String, value: String?) {
        if (value == null) db.execSQL(FaceSql.DELETE_META, arrayOf(key)) else db.execSQL(FaceSql.UPSERT_META, arrayOf(key, value))
    }

    override fun photos(): List<PhotoMarker> = db.rawQuery(FaceSql.SELECT_PHOTOS, null).use { c ->
        c.rows { PhotoMarker(it.getLong(0), it.getLong(1), it.getInt(2), it.getInt(3) != 0) }
    }

    override fun putPhotos(rows: Collection<PhotoMarker>) = each(FaceSql.UPSERT_PHOTO, rows) { st, r ->
        st.bindLong(1, r.photoId); st.bindLong(2, r.version); st.bindLong(3, r.faces.toLong()); st.bindLong(4, if (r.failed) 1 else 0)
        st.executeInsert()
    }

    override fun deletePhotos(ids: Collection<Long>) = deleteIn("photos", ids)

    // heicconv
    override fun moveFaces(moves: Map<Long, Long>) {
        val st = db.compileStatement("UPDATE faces SET photo_id = ? WHERE photo_id = ?")
        for ((from, to) in moves) {
            st.bindLong(1, to)
            st.bindLong(2, from)
            st.executeUpdateDelete()
        }
        st.close()
    }

    override fun faces(): List<FaceRow> = db.rawQuery(FaceSql.SELECT_FACES, null).use { c ->
        c.rows {
            FaceRow(
                id = it.getLong(0), photoId = it.getLong(1), box = Box(it.getFloat(2), it.getFloat(3), it.getFloat(4), it.getFloat(5)),
                score = it.getFloat(6), yaw = it.getFloat(7), personId = if (it.isNull(8)) null else it.getLong(8),
                userAssigned = it.getInt(9) != 0, confidence = it.getFloat(10), template = it.getBlob(11),
            )
        }
    }

    override fun insertFaces(rows: Collection<FaceRow>) = each(FaceSql.UPSERT_FACE, rows) { st, r ->
        st.bindLong(1, r.id); st.bindLong(2, r.photoId)
        st.bindDouble(3, r.box.x.toDouble()); st.bindDouble(4, r.box.y.toDouble()); st.bindDouble(5, r.box.w.toDouble()); st.bindDouble(6, r.box.h.toDouble())
        st.bindDouble(7, r.score.toDouble()); st.bindDouble(8, r.yaw.toDouble())
        if (r.personId == null) st.bindNull(9) else st.bindLong(9, r.personId)
        st.bindLong(10, if (r.userAssigned) 1 else 0); st.bindDouble(11, r.confidence.toDouble()); st.bindBlob(12, r.template)
        st.executeInsert()
    }

    override fun updateAssignments(rows: Collection<FaceAssignment>) = each(FaceSql.UPDATE_ASSIGNMENT, rows) { st, r ->
        if (r.personId == null) st.bindNull(1) else st.bindLong(1, r.personId)
        st.bindLong(2, if (r.userAssigned) 1 else 0); st.bindDouble(3, r.confidence.toDouble()); st.bindLong(4, r.id)
        st.executeUpdateDelete()
    }

    override fun deleteFaces(ids: Collection<Long>) = deleteIn("faces", ids)

    override fun persons(): List<PersonRow> = db.rawQuery(FaceSql.SELECT_PERSONS, null).use { c ->
        c.rows {
            PersonRow(
                id = it.getLong(0), name = if (it.isNull(1)) null else it.getBlob(1), hidden = it.getInt(2) != 0, userCreated = it.getInt(3) != 0,
                coverFaceId = if (it.isNull(4)) null else it.getLong(4),
                exemplars = FaceSql.exemplars(it.getString(5)),
            )
        }
    }

    override fun putPersons(rows: Collection<PersonRow>) = each(FaceSql.UPSERT_PERSON, rows) { st, r ->
        st.bindLong(1, r.id)
        if (r.name == null) st.bindNull(2) else st.bindBlob(2, r.name)
        st.bindLong(3, if (r.hidden) 1 else 0); st.bindLong(4, if (r.userCreated) 1 else 0)
        if (r.coverFaceId == null) st.bindNull(5) else st.bindLong(5, r.coverFaceId)
        st.bindString(6, FaceSql.exemplarsText(r.exemplars))
        st.executeInsert()
    }

    override fun deletePersons(ids: Collection<Long>) = deleteIn("persons", ids)

    override fun cannotLinks(): List<CannotLink> = db.rawQuery(FaceSql.SELECT_LINKS, null).use { c ->
        c.rows { CannotLink(it.getLong(0), Box(it.getFloat(1), it.getFloat(2), it.getFloat(3), it.getFloat(4)), it.getLong(5)) }
    }

    override fun replaceCannotLinks(rows: Collection<CannotLink>) {
        db.delete("cannot_link", null, null)
        each(FaceSql.INSERT_LINK, rows) { st, l ->
            st.bindLong(1, l.photoId)
            st.bindDouble(2, l.box.x.toDouble()); st.bindDouble(3, l.box.y.toDouble()); st.bindDouble(4, l.box.w.toDouble()); st.bindDouble(5, l.box.h.toDouble())
            st.bindLong(6, l.personId)
            st.executeInsert()
        }
    }

    override fun notSame(): List<PersonPair> = db.rawQuery(FaceSql.SELECT_NOT_SAME, null).use { c ->
        c.rows { PersonPair.of(it.getLong(0), it.getLong(1)) }
    }

    override fun replaceNotSame(rows: Collection<PersonPair>) {
        db.delete("not_same", null, null)
        each(FaceSql.INSERT_NOT_SAME, rows) { st, p ->
            st.bindLong(1, p.a); st.bindLong(2, p.b)
            st.executeInsert()
        }
    }

    override fun clear() {
        for (t in FaceSql.TABLES) if (t != "meta") db.delete(t, null, null)
    }

    override fun close() = helper.close()

    private fun deleteIn(table: String, ids: Collection<Long>) = FaceSql.deleteIn(table, ids).forEach(db::execSQL)

    /** Runs [sql] once per row with fresh bindings, then closes the statement. */
    private inline fun <R> each(sql: String, rows: Collection<R>, bind: (SQLiteStatement, R) -> Unit) {
        val st = db.compileStatement(sql)
        try {
            for (r in rows) {
                st.clearBindings()
                bind(st, r)
            }
        } finally {
            st.close()
        }
    }

    private inline fun <T> Cursor.rows(map: (Cursor) -> T): List<T> {
        val out = ArrayList<T>(count.coerceAtLeast(0))
        while (moveToNext()) out += map(this)
        return out
    }
}
