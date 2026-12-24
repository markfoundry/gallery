package com.markfoundry.gallery.ml

/**
 * The SQL behind [SqliteFaceTables], apart from it so the JVM tests can compile every statement against the schema
 * (FaceSqlTest uses the desktop sqlite3 tool). Running them needs Android's SQLiteDatabase, which only a device has.
 */
object FaceSql {
    /**
     * Schema version. [SqliteFaceTables] drops every table on a version change, which also drops names, merges and
     * "Not X" corrections that no scan can rebuild: before raising it, write a real migration (ALTER TABLE).
     */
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

    const val SELECT_META = "SELECT value FROM meta WHERE key = ?"
    const val UPSERT_META = "INSERT OR REPLACE INTO meta (key, value) VALUES (?, ?)"
    const val DELETE_META = "DELETE FROM meta WHERE key = ?"
    const val SELECT_PHOTOS = "SELECT id, version, faces, failed FROM photos"
    const val UPSERT_PHOTO = "INSERT OR REPLACE INTO photos (id, version, faces, failed) VALUES (?, ?, ?, ?)"
    const val SELECT_FACES = "SELECT id, photo_id, x, y, w, h, score, yaw, person_id, user_assigned, confidence, template FROM faces"
    const val UPSERT_FACE = "INSERT OR REPLACE INTO faces (id, photo_id, x, y, w, h, score, yaw, person_id, user_assigned, confidence, template) " +
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    const val UPDATE_ASSIGNMENT = "UPDATE faces SET person_id = ?, user_assigned = ?, confidence = ? WHERE id = ?"
    const val SELECT_PERSONS = "SELECT id, name, hidden, user_created, cover_face_id, exemplars FROM persons"
    const val UPSERT_PERSON = "INSERT OR REPLACE INTO persons (id, name, hidden, user_created, cover_face_id, exemplars) VALUES (?, ?, ?, ?, ?, ?)"
    const val SELECT_LINKS = "SELECT photo_id, x, y, w, h, person_id FROM cannot_link"
    const val INSERT_LINK = "INSERT INTO cannot_link (photo_id, x, y, w, h, person_id) VALUES (?, ?, ?, ?, ?, ?)"
    const val SELECT_NOT_SAME = "SELECT a, b FROM not_same"
    const val INSERT_NOT_SAME = "INSERT OR REPLACE INTO not_same (a, b) VALUES (?, ?)"

    /** Every fixed statement, for the schema check. */
    val STATEMENTS = listOf(
        SELECT_META, UPSERT_META, DELETE_META, SELECT_PHOTOS, UPSERT_PHOTO, SELECT_FACES, UPSERT_FACE, UPDATE_ASSIGNMENT,
        SELECT_PERSONS, UPSERT_PERSON, SELECT_LINKS, INSERT_LINK, SELECT_NOT_SAME, INSERT_NOT_SAME,
    )

    /** Ids per DELETE, well under SQLite's limits on statement length. */
    const val DELETE_CHUNK = 500

    /** DELETEs for [ids] of [table], [DELETE_CHUNK] at a time. Ids are numbers, so they are written in, not bound. */
    fun deleteIn(table: String, ids: Collection<Long>): List<String> =
        ids.chunked(DELETE_CHUNK).map { "DELETE FROM $table WHERE id IN (${it.joinToString(",")})" }

    /** A person's exemplar face ids in their TEXT column. */
    fun exemplarsText(ids: List<Long>): String = ids.joinToString(",")

    fun exemplars(text: String?): List<Long> = text.orEmpty().split(',').mapNotNull(String::toLongOrNull)
}
