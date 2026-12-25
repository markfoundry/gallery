package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagKey
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagNames
import com.markfoundry.gallery.domain.TaggedFile
import java.io.File
import java.text.Normalizer
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The upgrade of tags.db files that real phones can hold, run through [TagsUpgrade] (what `onUpgrade` calls) on real files
 * with the desktop `sqlite3` tool ([Sqlite3UpgradeDb], which also behaves like the helper's transaction). Two layouts were
 * both stamped version 1; each is built here from the schema it was written with. Not covered on the JVM: Android's
 * `SQLiteOpenHelper` (the transaction around onUpgrade, the version stamp) and the exception classes of `SQLiteDatabase`.
 */
class TagsUpgradeTest {
    /** The first builds (`84d960e` to `efd1d1a`): a photo is its MediaStore id. Exactly the DDL they ran. */
    private val mediaIdLayout = listOf(
        "CREATE TABLE tags (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, colour INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE media_prints (media_id INTEGER PRIMARY KEY, path TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, missing_ms INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE media_tags (media_id INTEGER NOT NULL REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
            "tag_id INTEGER NOT NULL REFERENCES tags (id) ON DELETE CASCADE, PRIMARY KEY (media_id, tag_id))",
        "CREATE INDEX media_tags_tag ON media_tags (tag_id)",
        "CREATE TABLE ratings (media_id INTEGER PRIMARY KEY REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
            "stars INTEGER NOT NULL DEFAULT 0, colour_label INTEGER NOT NULL DEFAULT 0)",
    ).joinToString(";\n", postfix = ";\nPRAGMA user_version = 1;\n")

    /** The builds from `bb96b37` to `d16dfb2`: its own `file_id` and a `meta` table, still stamped version 1. Exactly the DDL they ran. */
    private val fileIdLayout = listOf(
        "CREATE TABLE tags (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, colour INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE media_prints (file_id INTEGER PRIMARY KEY, media_id INTEGER NOT NULL, path TEXT NOT NULL, name TEXT NOT NULL, " +
            "size INTEGER NOT NULL, missing_ms INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX media_prints_media ON media_prints (media_id)",
        "CREATE TABLE media_tags (file_id INTEGER NOT NULL REFERENCES media_prints (file_id) ON DELETE CASCADE, " +
            "tag_id INTEGER NOT NULL REFERENCES tags (id) ON DELETE CASCADE, PRIMARY KEY (file_id, tag_id))",
        "CREATE INDEX media_tags_tag ON media_tags (tag_id)",
        "CREATE TABLE ratings (file_id INTEGER PRIMARY KEY REFERENCES media_prints (file_id) ON DELETE CASCADE, " +
            "stars INTEGER NOT NULL DEFAULT 0, colour_label INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
    ).joinToString(";\n", postfix = ";\nPRAGMA user_version = 1;\n")

    private fun <T> inFile(block: (String) -> T): T {
        val dir = kotlin.io.path.createTempDirectory("tags-upgrade").toFile()
        try {
            return block(File(dir, "tags.db").path)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun make(file: String, script: String) = assertEquals(0, Sqlite3Cli.run(script, file).first)

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)

    /** Everything the file holds, as a text, to compare "unchanged" byte for byte in meaning. */
    private fun dump(file: String): String {
        val tables = listOf("tags", "media_prints", "media_tags", "ratings")
        val script = ".mode json\n" + tables.joinToString("") { "SELECT * FROM $it ORDER BY 1, 2;\n.print @@\n" } + "PRAGMA user_version;\n.print @@\n"
        val (code, arrays) = Sqlite3Cli.run(script, file)
        assertEquals(0, code)
        return arrays.joinToString("|")
    }

    private fun rowsOf(file: String): TagRows {
        val load = TagsSql.LOAD.joinToString("\n") { "$it;\n.print @@" }
        val (code, arrays) = Sqlite3Cli.run(".mode json\n$load\n", file)
        assertEquals(0, code)
        return Sqlite3Cli.rowsOf(arrays)
    }

    private fun meta(file: String) = rowsOf(file).meta.associate { it.key to it.value }

    private fun version(file: String): Int =
        Sqlite3Cli.run(".mode json\nPRAGMA user_version;\n.print @@\n", file).second[0].getJSONObject(0).getInt("user_version")

    private val photos = """
        INSERT INTO tags (id, name, colour) VALUES (1, 'Beach', 2), (2, 'Family', 0), (4, 'Zoo', 5);
    """.trimIndent()

    @Test
    fun aFileOfTheFirstLayoutIsUpgradedWithNothingLost() = inFile { file ->
        // Tags 2 and 3 are "Cafe" with an accent typed two ways; 5 and 6 are one name in two cases that the NOCASE rule
        // (ASCII only) does not fold, so the file holds both.
        make(file, mediaIdLayout + """
            INSERT INTO tags (id, name, colour) VALUES (1, 'Beach', 2), (2, 'Cafe' || char(769), 3), (3, 'Caf' || char(233), 0), (4, 'Family', 0),
                (5, char(201) || 'clair', 0), (6, char(233) || 'clair', 4), (7, 'Zoo', 5);
            INSERT INTO media_prints (media_id, path, name, size, missing_ms) VALUES
                (10, 'DCIM/Camera/', 'a.jpg', 1001, 0), (11, 'DCIM/Camera/', 'b.jpg', 1002, 0), (12, 'Pictures/', 'c.jpg', 1003, 5000),
                (13, 'Pictures/', 'd.jpg', 1004, 0), (14, 'Pictures/', 'e.jpg', 1005, 0);
            INSERT INTO media_tags (media_id, tag_id) VALUES (10, 1), (10, 2), (11, 3), (12, 2), (12, 3), (13, 4), (13, 6), (14, 6);
            INSERT INTO ratings (media_id, stars, colour_label) VALUES (10, 5, 2), (12, 3, 0), (13, 0, 4), (14, 1, 0);
        """.trimIndent() + "\n")
        val db = Sqlite3UpgradeDb(file)
        assertTrue(db.failure.toString(), db.upgrade(1, TagsSql.VERSION))
        val lib = TagsSql.assemble(rowsOf(file))

        val byId = lib.tags.associateBy { it.id }
        assertEquals(setOf(1L, 2L, 4L, 5L, 7L), byId.keys)
        assertEquals(Tag(1, "Beach", 2), byId[1L])
        assertEquals(Tag(2, nfc("Café"), 3), byId[2L])
        assertEquals(Tag(4, "Family", 0), byId[4L])
        assertEquals(Tag(5, "Éclair", 4), byId[5L])
        assertEquals(Tag(7, "Zoo", 5), byId[7L])
        val files = lib.entries.associateBy { it.fileId }
        assertEquals(setOf(10L, 11L, 12L, 13L, 14L), files.keys)
        assertEquals(TaggedFile(10, TagKey(10, "DCIM/Camera/", "a.jpg", 1001), setOf(1L, 2L), stars = 5, label = 2), files[10L])
        assertEquals(TaggedFile(11, TagKey(11, "DCIM/Camera/", "b.jpg", 1002), setOf(2L)), files[11L])
        assertEquals(TaggedFile(12, TagKey(12, "Pictures/", "c.jpg", 1003), setOf(2L), stars = 3, missingSinceMs = 5000), files[12L])
        assertEquals(TaggedFile(13, TagKey(13, "Pictures/", "d.jpg", 1004), setOf(4L, 5L), label = 4), files[13L])
        assertEquals(TaggedFile(14, TagKey(14, "Pictures/", "e.jpg", 1005), setOf(5L), stars = 1), files[14L])
        // Ids that were ever used are never given out again, nothing dangles, no helper table is left, the version is stamped.
        assertEquals("8", meta(file)["next_tag_id"])
        assertEquals("15", meta(file)["next_file_id"])
        assertEquals(JSONArray("[]").toString(), Sqlite3Cli.run(".mode json\nPRAGMA foreign_key_check;\n.print @@\n", file).second[0].toString())
        assertEquals(JSONArray("[]").toString(), Sqlite3Cli.run(".mode json\nSELECT name FROM sqlite_master WHERE name LIKE 'up_%';\n.print @@\n", file).second[0].toString())
        assertEquals(TagsSql.VERSION, version(file))
    }

    @Test
    fun aFileOfTheSecondLayoutKeepsEveryRowAndItsOwnFileIdsAndCounters() = inFile { file ->
        // File ids are NOT the MediaStore ids here (they never are in this layout), and the counters are ahead of the ids in use.
        make(file, fileIdLayout + """
            $photos
            INSERT INTO media_prints (file_id, media_id, path, name, size, missing_ms) VALUES
                (1, 500, 'DCIM/Camera/', 'a.jpg', 11, 0), (2, 77, 'Pictures/', 'b.jpg', 12, 9000), (5, 3, 'Pictures/', 'c.jpg', 13, 0);
            INSERT INTO media_tags (file_id, tag_id) VALUES (1, 1), (1, 2), (2, 4), (5, 1);
            INSERT INTO ratings (file_id, stars, colour_label) VALUES (1, 4, 3), (5, 0, 6);
            INSERT INTO meta (key, value) VALUES ('next_tag_id', '30'), ('next_file_id', '40'), ('volumes', 'external_primary' || char(10) || '1234-5678');
        """.trimIndent() + "\n")
        val before = TagsSql.assemble(rowsOf(file))
        val db = Sqlite3UpgradeDb(file)
        assertTrue(db.failure.toString(), db.upgrade(1, TagsSql.VERSION))
        val after = TagsSql.assemble(rowsOf(file))
        assertEquals(before.tags, after.tags)
        assertEquals(before.entries.toSet(), after.entries.toSet())
        assertEquals(setOf(1L, 2L, 5L), after.entries.map { it.fileId }.toSet())
        assertEquals(500L, after.entries.first { it.fileId == 1L }.key.id)
        assertEquals(setOf("external_primary", "1234-5678"), after.volumes)
        // Counters that were ahead stay ahead.
        assertEquals("30", meta(file)["next_tag_id"])
        assertEquals("40", meta(file)["next_file_id"])
        assertEquals(TagsSql.VERSION, version(file))
    }

    @Test
    fun aFileOfTheSecondLayoutWithMissingOrLowCountersGetsThemPastEveryId() = inFile { file ->
        make(file, fileIdLayout + """
            $photos
            INSERT INTO media_prints (file_id, media_id, path, name, size) VALUES (7, 1, 'DCIM/', 'a.jpg', 1), (9, 2, 'DCIM/', 'b.jpg', 2);
            INSERT INTO media_tags (file_id, tag_id) VALUES (7, 1), (9, 4);
            INSERT INTO meta (key, value) VALUES ('next_tag_id', '2');
        """.trimIndent() + "\n")
        val db = Sqlite3UpgradeDb(file)
        assertTrue(db.failure.toString(), db.upgrade(1, TagsSql.VERSION))
        // next_tag_id was 2 with a tag 4 in use: raised to 5; next_file_id was never written: seeded past file 9.
        assertEquals("5", meta(file)["next_tag_id"])
        assertEquals("10", meta(file)["next_file_id"])
        assertEquals(2, TagsSql.assemble(rowsOf(file)).entries.size)
    }

    @Test
    fun aFileOfTheSecondLayoutWithoutAMetaTableGetsOne() = inFile { file ->
        make(file, fileIdLayout + "DROP TABLE meta;\n$photos\nINSERT INTO media_prints (file_id, media_id, path, name, size) VALUES (3, 1, 'DCIM/', 'a.jpg', 1);\nINSERT INTO media_tags (file_id, tag_id) VALUES (3, 2);\n")
        val db = Sqlite3UpgradeDb(file)
        assertTrue(db.failure.toString(), db.upgrade(1, TagsSql.VERSION))
        assertEquals("5", meta(file)["next_tag_id"])
        assertEquals("4", meta(file)["next_file_id"])
        assertEquals(setOf(2L), TagsSql.assemble(rowsOf(file)).entries.single().tagIds)
    }

    @Test
    fun theWayIsChosenFromTheColumnsNotFromTheVersionNumber() {
        val second = TagsSql.upgradeStatements(1, 2, setOf("file_id", "tag_id"))
        val first = TagsSql.upgradeStatements(1, 2, setOf("media_id", "tag_id"))
        assertTrue(second.none { it.contains("up_prints") })
        assertTrue(first.any { it.contains("up_prints") })
        // A file that is already past the step, and one being created, run as before.
        assertTrue(TagsSql.upgradeStatements(2, 2, setOf("file_id")).isEmpty())
        assertEquals(TagsSql.statementsFor(0, 2), TagsSql.upgradeStatements(0, 2, emptySet()))
    }

    @Test
    fun anEmptyFileOfEitherLayoutUpgradesToTheSameAsANewFile() {
        for (layout in listOf(mediaIdLayout, fileIdLayout)) inFile { file ->
            make(file, layout)
            val db = Sqlite3UpgradeDb(file)
            assertTrue(db.failure.toString(), db.upgrade(1, TagsSql.VERSION))
            val lib = Sqlite3Cli.read("", file)
            assertTrue(lib.tags.isEmpty() && lib.entries.isEmpty())
            assertEquals(1L, lib.nextTagId)
            assertEquals(1L, lib.nextFileId)
        }
    }

    // --- A failure rolls the whole upgrade back; only a refused rename is skipped ---

    private fun withDuplicateNames(file: String, layout: String) {
        val second = layout == fileIdLayout
        val prints = if (second) {
            "INSERT INTO media_prints (file_id, media_id, path, name, size) VALUES (10, 900, 'DCIM/', 'a.jpg', 1), (11, 901, 'DCIM/', 'b.jpg', 2);"
        } else {
            "INSERT INTO media_prints (media_id, path, name, size) VALUES (10, 'DCIM/', 'a.jpg', 1), (11, 'DCIM/', 'b.jpg', 2);"
        }
        val key = if (second) "file_id" else "media_id"
        make(file, layout + """
            INSERT INTO tags (id, name, colour) VALUES (1, 'Cafe' || char(769), 0), (2, 'Caf' || char(233), 3), (3, 'Beach', 0);
            $prints
            INSERT INTO media_tags ($key, tag_id) VALUES (10, 1), (11, 2), (11, 3);
        """.trimIndent() + "\n")
    }

    @Test
    fun aFailureThatIsNotARefusedRenameRollsTheWholeUpgradeBackAndLosesNothing() = inFile { file ->
        withDuplicateNames(file, mediaIdLayout)
        val before = dump(file)
        // The disk fills up just as the duplicate tag is deleted: the helper's transaction must roll back, not go on.
        val db = Sqlite3UpgradeDb(file, inject = { s -> if (s.sql == TagsSql.DELETE_TAG) IllegalStateException("SQLITE_FULL") else null })
        assertFalse(db.upgrade(1, TagsSql.VERSION))
        assertEquals("SQLITE_FULL", db.failure!!.message)
        assertEquals("the file is as it was, links and all, still version 1", before, dump(file))
        // The next start tries again and now it works.
        val again = Sqlite3UpgradeDb(file)
        assertTrue(again.failure.toString(), again.upgrade(1, TagsSql.VERSION))
        assertEquals(setOf(10L, 11L), TagsSql.assemble(rowsOf(file)).entries.map { it.fileId }.toSet())
    }

    @Test
    fun aFileThatWouldNotBeReadableAfterwardsIsNeverStampedAsUpgraded() = inFile { file ->
        // A second-layout file whose prints table lacks a column the loader reads: every step runs, but the app could not start on it.
        make(file, fileIdLayout.replace(", missing_ms INTEGER NOT NULL DEFAULT 0)", ")") + "INSERT INTO tags (id, name, colour) VALUES (1, 'Beach', 2);\n")
        val before = dump(file)
        val db = Sqlite3UpgradeDb(file)
        assertFalse("the check must say no", db.upgrade(1, TagsSql.VERSION))
        assertTrue(db.failure.toString(), db.failure!!.message!!.contains("missing_ms"))
        assertEquals("still the file it was, still version 1", before, dump(file))
        assertEquals(1, version(file))
    }

    @Test
    fun aFailedLinkCopyNeverGoesOnToDeleteTheDuplicate() = inFile { file ->
        withDuplicateNames(file, mediaIdLayout)
        val before = dump(file)
        val ran = ArrayList<String>()
        val db = Sqlite3UpgradeDb(file, inject = { s ->
            ran += s.sql
            if (s.sql.startsWith("INSERT OR IGNORE INTO media_tags")) IllegalStateException("SQLITE_IOERR") else null
        })
        assertFalse(db.upgrade(1, TagsSql.VERSION))
        assertTrue("the delete was never reached", ran.none { it == TagsSql.DELETE_TAG })
        assertEquals(before, dump(file))
    }

    @Test
    fun aConstraintFailureOfAnyStatementButTheRenameRollsBackToo() = inFile { file ->
        withDuplicateNames(file, fileIdLayout)
        val before = dump(file)
        val db = Sqlite3UpgradeDb(file, inject = { s -> if (s.sql.startsWith("INSERT OR IGNORE INTO media_tags")) ConstraintViolation("link refused") else null })
        assertFalse(db.upgrade(1, TagsSql.VERSION))
        assertEquals(before, dump(file))
    }

    @Test
    fun aRefusedRenameIsSkippedAndTheRestOfTheMergeStands() = inFile { file ->
        withDuplicateNames(file, mediaIdLayout)
        val db = Sqlite3UpgradeDb(file, inject = { s -> if (s.sql.startsWith("UPDATE tags SET name")) ConstraintViolation("name taken") else null })
        assertTrue(db.failure.toString(), db.upgrade(1, TagsSql.VERSION))
        val lib = TagsSql.assemble(rowsOf(file))
        // One "Cafe" tag (the first id, with the colour of the other), carrying both photos; its spelling was left as it was.
        val cafe = lib.tags.single { TagNames.key(it.name) == TagNames.key("Café") }
        assertEquals(1L, cafe.id)
        assertEquals(3, cafe.colour)
        assertEquals("Café", cafe.name)
        assertEquals(setOf(10L, 11L), lib.entries.filter { cafe.id in it.tagIds }.map { it.fileId }.toSet())
        assertEquals(2, lib.tags.size)
    }

    @Test
    fun theMergeLeavesOneTagPerNameWithItsPhotosAndUnrelatedTagsAlone() = inFile { file ->
        withDuplicateNames(file, mediaIdLayout)
        val db = Sqlite3UpgradeDb(file)
        assertTrue(db.failure.toString(), db.upgrade(1, TagsSql.VERSION))
        val lib = TagsSql.assemble(rowsOf(file))
        assertEquals(listOf("Beach", nfc("Café")), lib.tags.map { it.name })
        assertEquals(3, lib.tags.first { it.name == "Beach" }.id)
        val cafe = lib.named("CAFÉ")
        assertNotNull(cafe)
        assertEquals(1L, cafe!!.id)
        assertEquals(3, cafe.colour)
        assertEquals(setOf(cafe.id), lib.entries.first { it.fileId == 10L }.tagIds)
        assertEquals(setOf(cafe.id, 3L), lib.entries.first { it.fileId == 11L }.tagIds)
    }
}
