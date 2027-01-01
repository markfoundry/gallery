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

    // ------------------------------------------------------------------------------------------------ schema 4: removed

    private fun copied(db: File): Map<String, String> = rows(db).associate { it.getString("key") to it.getString("dest") }

    private fun removed(db: File): List<JSONObject> {
        val (code, arrays) = Sqlite3Cli.run(".mode json\n${LedgerSql.SELECT_REMOVED.replace("?", "'t'")};\n.print @@\n", db.path)
        assertEquals(0, code)
        return (0 until arrays[0].length()).map { arrays[0].getJSONObject(it) }
    }

    private fun bind(sql: String, vararg args: Any): String {
        var out = sql
        for (a in args) out = out.replaceFirst("?", if (a is String) "'$a'" else a.toString())
        return "$out;"
    }

    /** A schema 3 database with three files of one destination (two held by one object) and one of another. */
    private fun schema3(): File {
        val db = File(tmp.root, "ledger.db")
        run(db, "${LedgerSql.CREATE_COPIED};")
        run(
            db,
            """INSERT INTO copied VALUES ('t', 'k1', 10, 20, 'o/aa', 30, 'h1', 'e1');
               INSERT INTO copied VALUES ('t', 'twin', 10, 21, 'o/aa', 31, NULL, NULL);
               INSERT INTO copied VALUES ('t', 'k2', 11, 22, 'o/bb', 32, 'h2', 'e2');
               INSERT INTO copied VALUES ('other', 'k1', 10, 20, 'o/aa', 30, NULL, NULL);""",
        )
        return db
    }

    @Test
    fun theUpgradeToSchema4KeepsEveryCopiedRowAndIsSafeToRunTwice() {
        val db = schema3()
        val before = rows(db).map { it.toString() }
        run(db, "${LedgerSql.CREATE_REMOVED};")
        run(db, "${LedgerSql.CREATE_REMOVED};")
        assertEquals(before, rows(db).map { it.toString() })
        assertEquals(0, removed(db).size)
    }

    @Test
    fun markingAPlaceRemovedMovesEveryRowOfItAndNoOtherInOneTransaction() {
        val db = schema3()
        run(db, "${LedgerSql.CREATE_REMOVED};")
        run(db, "BEGIN;\n" + bind(LedgerSql.MOVE_TO_REMOVED, 99, "t", "o/aa") + "\n" + bind(LedgerSql.DELETE_COPIED_AT, "t", "o/aa") + "\nCOMMIT;")
        assertEquals("the file and the one recorded as held by its object are no copied rows", mapOf("k2" to "o/bb"), copied(db))
        val gone = removed(db).associateBy { it.getString("key") }
        assertEquals(setOf("k1", "twin"), gone.keys)
        assertEquals(listOf(10L, 20L, 99L, 0L), gone.getValue("k1").let { listOf(it.getLong("size"), it.getLong("modified"), it.getLong("at"), it.getLong("again")) })
        assertEquals("o/aa", gone.getValue("twin").getString("dest"))
        val (_, other) = Sqlite3Cli.run(".mode json\nSELECT key FROM copied WHERE target = 'other';\n.print @@\n", db.path)
        assertEquals("another destination's row with the same place stays", 1, other[0].length())
    }

    @Test
    fun aMoveCutBeforeItsCommitLeavesEveryRowWhereItWas() {
        val db = schema3()
        run(db, "${LedgerSql.CREATE_REMOVED};")
        // The insert ran and the delete did not: a kill there. Nothing of the transaction is kept.
        run(db, "BEGIN;\n" + bind(LedgerSql.MOVE_TO_REMOVED, 99, "t", "o/aa") + "\nROLLBACK;")
        assertEquals(3, copied(db).size)
        assertEquals("never in both tables", 0, removed(db).size)
    }

    @Test
    fun aBuildFromBeforeReadsARemovedFileAsNotBackedUpAndItsOwnStatementsStillWork() {
        val db = schema3()
        run(db, "${LedgerSql.CREATE_REMOVED};")
        run(db, "BEGIN;\n" + bind(LedgerSql.MOVE_TO_REMOVED, 99, "t", "o/aa") + "\n" + bind(LedgerSql.DELETE_COPIED_AT, "t", "o/aa") + "\nCOMMIT;")
        // Schema 3's whole view of the copied files: its select and its insert, as that build has them.
        val (code, arrays) = Sqlite3Cli.run(".mode json\nSELECT key, size, modified, dest, at, sha, tag FROM copied WHERE target = 't';\n.print @@\n", db.path)
        assertEquals(0, code)
        assertEquals("only the file still backed up is one: nothing vouches for the deleted ones", 1, arrays[0].length())
        run(db, "INSERT OR REPLACE INTO copied (target, key, size, modified, dest, at, sha, tag) VALUES ('t', 'k3', 1, 2, 'o/cc', 3, NULL, NULL);")
        assertEquals("and the removed rows are still there for the build that knows them", 2, removed(db).size)
    }

    @Test
    fun aPlacePutBackIsCopiedAgainWithNoHashAndAKeyBackedUpAnewKeepsItsNewRow() {
        val db = schema3()
        run(db, "${LedgerSql.CREATE_REMOVED};")
        run(db, "BEGIN;\n" + bind(LedgerSql.MOVE_TO_REMOVED, 99, "t", "o/aa") + "\n" + bind(LedgerSql.DELETE_COPIED_AT, "t", "o/aa") + "\nCOMMIT;")
        // The twin was edited and backed up as a new item meanwhile.
        run(db, "INSERT INTO copied VALUES ('t', 'twin', 500, 600, 'o/dd', 700, 'h9', 'e9');")
        run(db, "BEGIN;\n" + bind(LedgerSql.MOVE_TO_COPIED, "t", "o/aa") + "\n" + bind(LedgerSql.DELETE_REMOVED_AT, "t", "o/aa") + "\nCOMMIT;")
        assertEquals(mapOf("k1" to "o/aa", "twin" to "o/dd", "k2" to "o/bb"), copied(db))
        assertTrue("the row put back says nothing of the bytes", rows(db).single { it.getString("key") == "k1" }.isNull(LedgerSql.SHA))
        assertEquals(0, removed(db).size)
    }

    @Test
    fun aRemovedRowIsWrittenForAFileWithNoRowAndGoesWhenTheFileIsCopiedAnew() {
        val db = schema3()
        run(db, "${LedgerSql.CREATE_REMOVED};")
        run(db, bind(LedgerSql.UPSERT_REMOVED, "t", "new", 7, 8, "o/ee", 9, 0))
        assertEquals(listOf("new"), removed(db).map { it.getString("key") })
        run(db, bind(LedgerSql.DELETE_REMOVED_KEY, "t", "new"))
        assertEquals(0, removed(db).size)
    }

    @Test
    fun nothingInTheAppReadsTheRemovedRowsAsBackedUpFiles() {
        // The marks, the "Not backed up" chip, restore's matching and Free up space read the copied rows; the removed ones are asked for
        // by the ledger's own classes alone (and by the package's backup run, which leaves those files out).
        val asking = com.markfoundry.gallery.SourceScan.files().filter { Regex("""\b[lL]edger\.removed\(|SELECT_REMOVED""").containsMatchIn(com.markfoundry.gallery.SourceScan.code(it.second)) }.map { it.first }
        // The engine settles them, and LedgerFacts (BackupTarget.kt) hands them to the planner, which leaves such a file out: neither counts one as backed up.
        // The writer of deletions (cloud/Removals.kt) reads one to mark it for "Back up again": it counts nothing as backed up either.
        // The screens' entry point (cloud/removal/PhoneCloudDeletes.kt) reads them for the list of deleted items only: which phone file a deleted
        // item was, and whether "Back up again" was asked for it. It shows them as deleted and counts nothing as backed up.
        // The Rust engine's ledger port (cloud/engine/LedgerPortOf.kt) hands them to that engine's planner, which leaves such a file out as the
        // Kotlin one does: it counts nothing as backed up, and no production path calls it yet (docs/RUST_WIRING.md section 11, row 8).
        assertEquals(
            listOf(
                "backup/BackupEngine.kt", "backup/BackupTarget.kt", "backup/LedgerOnUse.kt", "backup/LedgerSql.kt", "backup/SqliteBackupLedger.kt", "backup/cloud/Removals.kt",
                "backup/cloud/engine/LedgerPortOf.kt", "backup/cloud/removal/PhoneCloudDeletes.kt",
            ),
            asking.sorted(),
        )
    }
}
