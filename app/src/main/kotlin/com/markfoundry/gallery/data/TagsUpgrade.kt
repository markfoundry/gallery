package com.markfoundry.gallery.data

/** The database refused a statement for a constraint (a duplicate name, a missing parent); only that statement is undone. */
class ConstraintViolation(message: String? = null, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * What the upgrade needs from the open database, so the real upgrade logic ([TagsUpgrade]) runs on the JVM against a fake
 * (TagsUpgradeTest) and on Android against `SQLiteDatabase`. Everything runs in the one transaction the helper opened.
 */
interface UpgradeDb {
    /** The columns of [table] as they really are (`PRAGMA table_info`). */
    fun columns(table: String): Set<String>

    /** The `tags` table: id, name, colour, by id. */
    fun tagNames(): List<TagsSql.TagNameRow>

    /** Runs [stmt]; a constraint failure is thrown as [ConstraintViolation], anything else as it is. */
    fun exec(stmt: Stmt)

    /** Prepares the read query [sql] and runs it without reading a row; throws when the database cannot answer it (a missing table or column). */
    fun check(sql: String)
}

/**
 * `SQLiteOpenHelper.onUpgrade` for tags.db. The way is chosen from the columns the file really has (TagsSql.upgradeStatements),
 * not from its version number: two layouts were stamped version 1. Then tag names that are the same under NFC are merged.
 * Anything that fails other than the one refused rename propagates, so the helper rolls the whole transaction back and the
 * file stays exactly as it was (a failed upgrade is retried at the next start; it never leaves half of one). The last thing it
 * does is ask every read the app makes at start ([TagsSql.LOAD]) to answer an empty question: a file that would not be readable
 * afterwards (a layout none of the steps knew) is never stamped as the current version.
 */
object TagsUpgrade {
    fun run(db: UpgradeDb, oldVersion: Int, newVersion: Int) {
        val columns = db.columns("media_tags")
        for (sql in TagsSql.upgradeStatements(oldVersion, newVersion, columns)) db.exec(Stmt(sql))
        if (oldVersion < TagsSql.NAMES_COLLAPSE_VERSION && newVersion >= TagsSql.NAMES_COLLAPSE_VERSION) collapse(db)
        if (newVersion >= TagsSql.VERSION) for (sql in TagsSql.LOAD) db.check("$sql LIMIT 0")
    }

    private fun collapse(db: UpgradeDb) {
        for (s in TagsSql.collapseNames(db.tagNames())) {
            try {
                db.exec(s)
            } catch (e: ConstraintViolation) {
                if (!s.skippableOnConstraint) throw e
            }
        }
    }
}
