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

    @Test
    fun aRowFromBeforeStillReadsAfterTheUpgradeWithNoHashAndNoTag() {
        val db = File(tmp.root, "ledger.db")
        run(db, "$before\nINSERT INTO copied VALUES ('t', 'k1', 10, 20, 'o/aa', 30);")
        run(db, LedgerSql.ADD_UPLOAD_COLUMNS.joinToString(";\n", postfix = ";"))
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
