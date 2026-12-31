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
}
