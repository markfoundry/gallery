package com.markfoundry.gallery.backup

/**
 * The SQL of the ledger's rows of copied files ([SqliteBackupLedger]), kept apart so a JVM test runs the very statements.
 * [SHA] and [TAG] (schema 3) are what an upload of this phone stored: the SHA-256 of the bytes it sealed and sent and the
 * destination's tag of the object. They are NULL for a row from before, for a drive's row and for a file found already there, and
 * no row is ever filled in afterwards: Free up space's Quick check takes only a row that has both.
 */
internal object LedgerSql {
    const val SHA = "sha"
    const val TAG = "tag"

    const val CREATE_COPIED = """CREATE TABLE copied (
                    target TEXT NOT NULL, key TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL,
                    dest TEXT NOT NULL, at INTEGER NOT NULL, $SHA TEXT, $TAG TEXT, PRIMARY KEY (target, key)
                )"""

    /** The names of the table's columns as it is now: the second field of each row of this answer. */
    const val COPIED_COLUMNS = "PRAGMA table_info(copied)"

    /**
     * From schema 2: the two columns, each added only when [existing] (the table's column names now, [COPIED_COLUMNS]) does not
     * have it, every row left as it is. A database that an older build opened in between is back at schema 2 with the columns
     * still there: adding one again would fail ("duplicate column name") and the ledger would never open. Safe to run any
     * number of times, also under a later schema.
     */
    fun addUploadColumns(existing: Set<String>): List<String> =
        listOf(SHA, TAG).filter { it !in existing }.map { "ALTER TABLE copied ADD COLUMN $it TEXT" }

    const val SELECT_COPIED = "SELECT key, size, modified, dest, at, $SHA, $TAG FROM copied WHERE target = ?"

    /**
     * Schema 4: the files whose copy was deleted from the backup on purpose (sealed-bucket/spec/CLOUD_DELETE.md section 5.4). A table of its
     * own, never a state of `copied`: everything that reads the copied files (the marks, restore's matching, Free up space) cannot take a
     * deleted row for a backed-up one, and a build from before this table reads a moved row as "not backed up", which moves nothing.
     * Made in a new database and in an upgrade with the same statement; no row of another table is rewritten.
     */
    const val CREATE_REMOVED = """CREATE TABLE IF NOT EXISTS removed (
                    target TEXT NOT NULL, key TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL,
                    dest TEXT NOT NULL, at INTEGER NOT NULL, again INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (target, key)
                )"""

    const val SELECT_REMOVED = "SELECT key, size, modified, dest, at, again FROM removed WHERE target = ?"

    /**
     * Every copied row of one place becomes a removed row with the tombstone's time, then leaves `copied`: run inside one transaction,
     * with (time, target, place) and (target, place). A removed row the key already has is replaced: the later deletion is the one kept.
     */
    const val MOVE_TO_REMOVED = "INSERT OR REPLACE INTO removed (target, key, size, modified, dest, at, again) SELECT target, key, size, modified, dest, ?, 0 FROM copied WHERE target = ? AND dest = ?"
    const val DELETE_COPIED_AT = "DELETE FROM copied WHERE target = ? AND dest = ?"

    /**
     * The removed rows of one place are copied rows again (put back on another device), in one transaction, each with (target, place). A
     * key that has a copied row by now keeps it (the file was changed and backed up as a new one). The row comes back with no hash and
     * no tag: nothing of this phone vouches for the bytes put back.
     */
    const val MOVE_TO_COPIED = "INSERT OR IGNORE INTO copied (target, key, size, modified, dest, at) SELECT target, key, size, modified, dest, at FROM removed WHERE target = ? AND dest = ?"
    const val DELETE_REMOVED_AT = "DELETE FROM removed WHERE target = ? AND dest = ?"

    const val UPSERT_REMOVED = "INSERT OR REPLACE INTO removed (target, key, size, modified, dest, at, again) VALUES (?, ?, ?, ?, ?, ?, ?)"

    /** A new copy of a file was recorded: what was said of its deleted one goes. */
    const val DELETE_REMOVED_KEY = "DELETE FROM removed WHERE target = ? AND key = ?"
}
