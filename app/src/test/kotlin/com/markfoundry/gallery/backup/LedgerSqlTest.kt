package com.markfoundry.gallery.backup

import com.markfoundry.gallery.data.Sqlite3Cli
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The ledger's own statements for the rows of copied files, run by the desktop sqlite3: the upload's hash and tag are additive. */
class LedgerSqlTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The table as schema 2 made it, before the hash and the tag were kept. */
    private val before = """CREATE TABLE copied (
        target TEXT NOT NULL, key TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL,
        dest TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (target, key)
    );"""

    private fun rows(db: File): List<JSONObject> {
        val (code, arrays) = Sqlite3Cli.run(".mode json\n${LedgerSql.SELECT_COPIED.replace("?", "'t'")};\n.print @@\n", db.path)
        assertEquals(0, code)
        return (0 until arrays[0].length()).map { arrays[0].getJSONObject(it) }
    }

    private fun run(db: File, script: String) = assertEquals(0, Sqlite3Cli.run(script, db.path).first)

    private fun columns(db: File): Set<String> {
        val (code, arrays) = Sqlite3Cli.run(".mode json\n${LedgerSql.COPIED_COLUMNS};\n.print @@\n", db.path)
        assertEquals(0, code)
        return (0 until arrays[0].length()).mapTo(HashSet()) { arrays[0].getJSONObject(it).getString("name") }
    }

    /** The step from schema 2 as the ledger runs it: the table's columns read, then only the missing ones added. */
    private fun upgrade(db: File) {
        val steps = LedgerSql.addUploadColumns(columns(db))
        if (steps.isNotEmpty()) run(db, steps.joinToString(";\n", postfix = ";"))
    }

    @Test
    fun theUpgradeRunsAgainOverADatabaseAnOlderBuildOpenedInBetween() {
        val db = File(tmp.root, "ledger.db")
        run(db, "$before\nINSERT INTO copied VALUES ('t', 'k1', 10, 20, 'o/aa', 30);")
        upgrade(db)
        run(db, "INSERT OR REPLACE INTO copied (target, key, size, modified, dest, at, ${LedgerSql.SHA}, ${LedgerSql.TAG}) VALUES ('t', 'k2', 11, 21, 'o/bb', 31, 'abc', 'etag');")
        // An older build set the schema back to 2 and left the columns; the upgrade runs again, and once more for good measure.
        assertEquals(emptyList<String>(), LedgerSql.addUploadColumns(columns(db)))
        upgrade(db)
        upgrade(db)
        assertEquals(setOf("k1", "k2"), rows(db).map { it.getString("key") }.toSet())
        assertEquals("abc", rows(db).first { it.getString("key") == "k2" }.getString(LedgerSql.SHA))
        // Adding a column that is there is what would have failed: the database then never opened.
        assertTrue(Sqlite3Cli.run("ALTER TABLE copied ADD COLUMN ${LedgerSql.SHA} TEXT;", db.path).first != 0)
        // Half done (one column there) is finished, not started over.
        val half = File(tmp.root, "half.db")
        run(half, "$before\nALTER TABLE copied ADD COLUMN ${LedgerSql.SHA} TEXT;")
        assertEquals(listOf("ALTER TABLE copied ADD COLUMN ${LedgerSql.TAG} TEXT"), LedgerSql.addUploadColumns(columns(half)))
        upgrade(half)
        assertTrue(columns(half).containsAll(listOf(LedgerSql.SHA, LedgerSql.TAG)))
    }

    @Test
    fun aRowFromBeforeStillReadsAfterTheUpgradeWithNoHashAndNoTag() {
        val db = File(tmp.root, "ledger.db")
        run(db, "$before\nINSERT INTO copied VALUES ('t', 'k1', 10, 20, 'o/aa', 30);")
        upgrade(db)
        val row = rows(db).single()
        assertEquals("k1", row.getString("key"))
        assertEquals(10, row.getLong("size"))
        assertEquals("o/aa", row.getString("dest"))
        assertTrue(row.isNull(LedgerSql.SHA))
        assertTrue(row.isNull(LedgerSql.TAG))
    }

    @Test
    fun aNewRowKeepsItsHashAndTagAndARowWrittenAgainWithoutThemLosesThem() {
        val db = File(tmp.root, "ledger.db")
        run(db, "${LedgerSql.CREATE_COPIED};")
        run(db, "INSERT OR REPLACE INTO copied (target, key, size, modified, dest, at, ${LedgerSql.SHA}, ${LedgerSql.TAG}) VALUES ('t', 'k1', 10, 20, 'o/aa', 30, 'abc', 'etag');")
        val kept = rows(db).single()
        assertEquals("abc", kept.getString(LedgerSql.SHA))
        assertEquals("etag", kept.getString(LedgerSql.TAG))
        // A build from before writes its five columns over the row (after a downgrade): the hash and the tag go, they are never left behind.
        run(db, "INSERT OR REPLACE INTO copied (target, key, size, modified, dest, at) VALUES ('t', 'k1', 10, 20, 'o/aa', 31);")
        val again = rows(db).single()
        assertTrue(again.isNull(LedgerSql.SHA))
        assertTrue(again.isNull(LedgerSql.TAG))
    }
}
