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

    /** From schema 2: the two columns added, every row from before left as it is. */
    val ADD_UPLOAD_COLUMNS = listOf("ALTER TABLE copied ADD COLUMN $SHA TEXT", "ALTER TABLE copied ADD COLUMN $TAG TEXT")

    const val SELECT_COPIED = "SELECT key, size, modified, dest, at, $SHA, $TAG FROM copied WHERE target = ?"
}
