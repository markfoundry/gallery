package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.FilePrint
import com.markfoundry.gallery.domain.Holds
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagChange
import com.markfoundry.gallery.domain.TagIdChange
import com.markfoundry.gallery.domain.TagKey
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagOp
import com.markfoundry.gallery.domain.TaggedFile
import java.io.File
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SQL behind [SqliteTagPersistence] ([TagsSql]) run for real by the desktop `sqlite3` tool ([Sqlite3Cli]; where the
 * tool is missing these tests FAIL, they are not skipped): the schema, every statement, the rules the schema enforces,
 * each [TagOp] replayed against the file and read back into a [TagLibrary], and the upgrade path. Not covered on the JVM:
 * Android's SQLiteDatabase itself (binding, the helper's callbacks), which only a device has.
 */
class TagsSqlTest {
    private fun run(script: String) = Sqlite3Cli.run(script)

    private fun render(vararg ops: TagOp): String = Sqlite3Cli.render(ops.toList())

    private val schema get() = Sqlite3Cli.schema()

    private fun load(script: String): TagLibrary = Sqlite3Cli.read("$schema$script")

    private fun counts(table: String) = ".mode json\nSELECT COUNT(*) AS n FROM $table;\n.print @@\n"

    private fun n(arrays: List<JSONArray>, i: Int) = arrays[i].getJSONObject(0).getInt("n")

    @Test
    fun everyStatementCompilesAgainstTheSchema() {
        val statements = TagsSql.LOAD + TagsSql.ALL_STATEMENTS
        val script = schema + statements.joinToString(";\n", postfix = ";\n") { "EXPLAIN $it" }
        val (code, _) = run(script)
        assertEquals(0, code)
    }

    @Test
    fun theCheckItselfCatchesABrokenStatement() {
        val (code, _) = run(schema + "EXPLAIN SELECT id, shade FROM tags;\n")
        assertTrue(code != 0)
    }

    @Test
    fun aTagNameIsUniqueWithoutRegardToAsciiCase() {
        val (code, _) = run(schema + "INSERT INTO tags (id, name, colour) VALUES (1, 'Beach', 0);\nINSERT INTO tags (id, name, colour) VALUES (2, 'beach', 0);\n")
        assertTrue("the second insert must fail", code != 0)
    }

    @Test
    fun deletingATagTakesItsLinksAndAForgottenPhotoTakesItsPrint() {
        val a = item(1, name = "a.jpg", size = 11)
        val made = TagLibrary.EMPTY.create("beach")!!
        val put = made.library.addTags(listOf(a), listOf(made.tag!!.id))
        val del = put.library.delete(made.tag!!.id)
        val tables = counts("media_tags") + counts("tags") + counts("media_prints")
        // The tag alone: the cascade takes its links, the photo's print stays.
        val (c1, tagOnly) = run(schema + render(*(made.ops + put.ops).toTypedArray()) + "\n" + render(TagOp.DeleteTag(made.tag!!.id)) + "\n" + tables)
        assertEquals(0, c1)
        assertEquals(listOf(0, 0, 1), listOf(n(tagOnly, 0), n(tagOnly, 1), n(tagOnly, 2)))
        // The library's whole change: the photo is forgotten too.
        assertTrue(del.ops.any { it is TagOp.DeleteFiles })
        val (c2, all) = run(schema + render(*(made.ops + put.ops + del.ops).toTypedArray()) + "\n" + tables)
        assertEquals(0, c2)
        assertEquals(listOf(0, 0, 0), listOf(n(all, 0), n(all, 1), n(all, 2)))
    }

    @Test
    fun changesReplayedAgainstTheFileReadBackAsTheSameLibrary() {
        val photos = (1L..6L).map { item(it, name = "p$it.jpg", size = 100 + it) }
        val ops = ArrayList<TagOp>()
        var lib = TagLibrary.EMPTY
        fun step(change: TagChange?) {
            val c = change!!
            ops += c.ops
            lib = c.library
        }
        step(lib.create("Beach"))
        val beach = lib.named("beach")!!
        step(lib.create("Family", colour = 4))
        val family = lib.named("family")!!
        step(lib.create("Café"))
        val cafe = lib.named("café")!!
        step(lib.addTags(photos.take(4), listOf(beach.id)))
        step(lib.addTags(photos.take(2), listOf(family.id)))
        step(lib.setStars(photos.take(3), 4))
        step(lib.setLabel(listOf(photos[2], photos[5]), 2))
        step(lib.rename(cafe.id, "Cafés"))
        step(lib.recolour(family.id, 6))
        step(lib.removeTags(listOf(photos[3]), listOf(beach.id)))
        // A photo that moved to a new id (renumbered) is one entry updated in place.
        step(lib.addTags(listOf(photos[0].copy(id = 70)), listOf(cafe.id)))
        step(lib.merge(family.id, beach.id))
        val read = load(render(*ops.toTypedArray()))
        assertEquals(lib.tags, read.tags)
        assertEquals(lib.entries.toSet(), read.entries.toSet())
        assertEquals(lib.nextTagId, read.nextTagId)
        assertEquals(lib.nextFileId, read.nextFileId)
        // And through the library's own reading.
        val now = photos.map { if (it.id == 1L) it.copy(id = 70) else it }
        assertEquals(lib.states(now), read.states(now))
        assertEquals(Holds.SOME, read.states(now)[beach.id])
    }

    @Test
    fun undoReplayedAgainstTheFileReadsBackAsTheUndoneLibrary() {
        val photos = (1L..4L).map { item(it, name = "p$it.jpg", size = 100 + it) }
        val ops = ArrayList<TagOp>()
        var lib = TagLibrary.EMPTY
        fun step(change: TagChange?): TagChange {
            val c = change!!
            ops += c.ops
            lib = c.library
            return c
        }
        step(lib.create("beach"))
        step(lib.create("sea"))
        val beach = lib.named("beach")!!
        step(lib.addTags(photos, listOf(beach.id)))
        step(lib.setStars(photos.take(2), 3))
        val del = step(lib.delete(beach.id))
        step(lib.undo(del.undo!!))
        val read = load(render(*ops.toTypedArray()))
        assertEquals(lib.tags, read.tags)
        assertEquals(lib.entries.toSet(), read.entries.toSet())
        assertEquals(4, read.entries.size)
    }

    @Test
    fun aFileNameWithAQuoteAndUnicodeSurvives() {
        val odd = item(9, name = "it's \"a\" ファイル.jpg", size = 5, path = "Pictures/O'Neil/")
        var lib = TagLibrary.EMPTY
        val t = lib.create("it's mine")!!.also { lib = it.library }
        val put = lib.addTags(listOf(odd), listOf(t.tag!!.id)).also { lib = it.library }
        val read = load(render(*(t.ops + put.ops).toTypedArray()))
        assertEquals(lib.tags, read.tags)
        assertEquals(lib.entries.toSet(), read.entries.toSet())
    }

    @Test
    fun theSchemaIsWhatTheMigrationStepsBuild() {
        // Every step run from nothing leaves exactly the tables of TABLES (the helper tables of the version 2 step are gone again).
        val (code, out) = run(schema + ".mode json\nSELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name;\n.print @@\n")
        assertEquals(0, code)
        val names = (0 until out[0].length()).map { out[0].getJSONObject(it).getString("name") }
        assertEquals(TagsSql.TABLES.sorted(), names)
        assertTrue(TagsSql.statementsFor(TagsSql.VERSION, TagsSql.VERSION).isEmpty())
    }

    @Test
    fun anUpgradeKeepsWhatIsAlreadyStored() {
        // The first version's file with a photo in it, then a later additive step (a column), as a real upgrade would run.
        val a = item(1, name = "a.jpg", size = 11)
        var lib = TagLibrary.EMPTY
        val t = lib.create("beach")!!.also { lib = it.library }
        val put = lib.addTags(listOf(a), listOf(t.tag!!.id)).also { lib = it.library }
        val future = TagsSql.STEPS + listOf(listOf("ALTER TABLE tags ADD COLUMN note TEXT"))
        val upgrade = TagsSql.statementsFor(TagsSql.VERSION, TagsSql.VERSION + 1, future).joinToString(";\n", postfix = ";\n")
        val read = load(render(*(t.ops + put.ops).toTypedArray()) + "\n" + upgrade)
        assertEquals(lib.tags, read.tags)
        assertEquals(lib.entries.toSet(), read.entries.toSet())
    }

    /** The tables of the first builds of this feature (`84d960e` to `1bf9d1d`), copied as they were: a photo is its MediaStore id. */
    private val layout1 = listOf(
        "CREATE TABLE tags (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, colour INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE media_prints (media_id INTEGER PRIMARY KEY, path TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, missing_ms INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE media_tags (media_id INTEGER NOT NULL REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
            "tag_id INTEGER NOT NULL REFERENCES tags (id) ON DELETE CASCADE, PRIMARY KEY (media_id, tag_id))",
        "CREATE INDEX media_tags_tag ON media_tags (tag_id)",
        "CREATE TABLE ratings (media_id INTEGER PRIMARY KEY REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
            "stars INTEGER NOT NULL DEFAULT 0, colour_label INTEGER NOT NULL DEFAULT 0)",
    ).joinToString(";\n", postfix = ";\nPRAGMA user_version = 1;\n")

    private fun tagNames(file: String): List<TagsSql.TagNameRow> {
        val (code, out) = Sqlite3Cli.run(".mode json\nSELECT id, name, colour FROM tags ORDER BY id;\n.print @@\n", file)
        assertEquals(0, code)
        return (0 until out[0].length()).map { out[0].getJSONObject(it).let { r -> TagsSql.TagNameRow(r.getLong("id"), r.getString("name"), r.getInt("colour")) } }
    }

    @Test
    fun aFileWrittenByTheFirstBuildsIsUpgradedWithNothingLost() {
        val dir = kotlin.io.path.createTempDirectory("tags-upgrade").toFile()
        try {
            val file = File(dir, "tags.db").path
            // Tags 2 and 3 are "Cafe" with an accent typed two ways; 5 and 6 are one name in two cases that the NOCASE rule
            // (ASCII only) does not fold, so the file holds both.
            val decomposed = "'Cafe' || char(769)"
            val composed = "'Caf' || char(233)"
            val old = layout1 + """
                INSERT INTO tags (id, name, colour) VALUES (1, 'Beach', 2), (2, $decomposed, 3), (3, $composed, 0), (4, 'Family', 0),
                    (5, char(201) || 'clair', 0), (6, char(233) || 'clair', 4), (7, 'Zoo', 5);
                INSERT INTO media_prints (media_id, path, name, size, missing_ms) VALUES
                    (10, 'DCIM/Camera/', 'a.jpg', 1001, 0), (11, 'DCIM/Camera/', 'b.jpg', 1002, 0), (12, 'Pictures/', 'c.jpg', 1003, 5000),
                    (13, 'Pictures/', 'd.jpg', 1004, 0), (14, 'Pictures/', 'e.jpg', 1005, 0);
                INSERT INTO media_tags (media_id, tag_id) VALUES (10, 1), (10, 2), (11, 3), (12, 2), (12, 3), (13, 4), (13, 6), (14, 6);
                INSERT INTO ratings (media_id, stars, colour_label) VALUES (10, 5, 2), (12, 3, 0), (13, 0, 4), (14, 1, 0);
            """.trimIndent() + "\n"
            assertEquals(0, Sqlite3Cli.run(old, file).first)

            // What the helper does: the steps and then the name merge, in one transaction, foreign keys on.
            val names = tagNames(file)
            val merge = TagsSql.collapseNames(names).joinToString("\n") { Sqlite3Cli.bind(it) }
            val steps = TagsSql.statementsFor(1, TagsSql.VERSION).joinToString(";\n", postfix = ";\n")
            assertEquals(0, Sqlite3Cli.run("BEGIN;\n$steps\n$merge\nCOMMIT;\n", file).first)

            val load = TagsSql.LOAD.joinToString("\n") { "$it;\n.print @@" }
            val (code, arrays) = Sqlite3Cli.run(".mode json\n$load\nPRAGMA foreign_key_check;\n.print @@\nSELECT name FROM sqlite_master WHERE name LIKE 'up_%';\n.print @@\n", file)
            assertEquals(0, code)
            val rows = Sqlite3Cli.rowsOf(arrays)
            val lib = TagsSql.assemble(rows)

            // Tags: the accent names are one (the first id, written as NFC, its colour kept), so are the two cases of Eclair
            // (the first id and spelling, the colour of the one that had one), and nothing else changed.
            val byId = lib.tags.associateBy { it.id }
            assertEquals(setOf(1L, 2L, 4L, 5L, 7L), byId.keys)
            assertEquals(Tag(1, "Beach", 2), byId[1L])
            assertEquals(Tag(2, java.text.Normalizer.normalize("Cafe\u0301", java.text.Normalizer.Form.NFC), 3), byId[2L])
            assertEquals(Tag(4, "Family", 0), byId[4L])
            assertEquals(Tag(5, "\u00c9clair", 4), byId[5L])
            assertEquals(Tag(7, "Zoo", 5), byId[7L])

            // Entries: the same photos under the same numbers, the links of the merged tags moved to the one that stayed, every
            // rating kept, and the photo that had both accent tags has the one.
            val files = lib.entries.associateBy { it.fileId }
            assertEquals(setOf(10L, 11L, 12L, 13L, 14L), files.keys)
            assertEquals(TaggedFile(10, TagKey(10, "DCIM/Camera/", "a.jpg", 1001), setOf(1L, 2L), stars = 5, label = 2), files[10L])
            assertEquals(TaggedFile(11, TagKey(11, "DCIM/Camera/", "b.jpg", 1002), setOf(2L)), files[11L])
            assertEquals(TaggedFile(12, TagKey(12, "Pictures/", "c.jpg", 1003), setOf(2L), stars = 3, missingSinceMs = 5000), files[12L])
            assertEquals(TaggedFile(13, TagKey(13, "Pictures/", "d.jpg", 1004), setOf(4L, 5L), label = 4), files[13L])
            assertEquals(TaggedFile(14, TagKey(14, "Pictures/", "e.jpg", 1005), setOf(5L), stars = 1), files[14L])

            // The counters leave every id that was ever used behind (the dropped tags' ids are never given out again), the file
            // is consistent, and no helper table is left.
            val meta = rows.meta.associate { it.key to it.value }
            assertEquals("8", meta["next_tag_id"])
            assertEquals("15", meta["next_file_id"])
            assertEquals(0, arrays[5].length())
            assertEquals(0, arrays[6].length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun anUpgradeOfAFileWithNothingInItIsEmptyAndTheSameAsANewFile() {
        val dir = kotlin.io.path.createTempDirectory("tags-upgrade-empty").toFile()
        try {
            val file = File(dir, "tags.db").path
            assertEquals(0, Sqlite3Cli.run(layout1, file).first)
            val steps = TagsSql.statementsFor(1, TagsSql.VERSION).joinToString(";\n", postfix = ";\n")
            assertEquals(0, Sqlite3Cli.run("BEGIN;\n$steps\nCOMMIT;\n", file).first)
            val lib = Sqlite3Cli.read("", file)
            assertTrue(lib.tags.isEmpty() && lib.entries.isEmpty())
            assertEquals(1L, lib.nextTagId)
            assertEquals(1L, lib.nextFileId)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun namesThatAreTheSameUnderNfcAreMergedBeforeTheDatabaseRuleCanAbortAnything() {
        // Written as the database would hold them: rows only, in the order the merge works through them.
        val rows = listOf(
            TagsSql.TagNameRow(3, "Cafe\u0301", 0),
            TagsSql.TagNameRow(5, "Caf\u00e9", 2),
            TagsSql.TagNameRow(9, "Other", 0),
        )
        val plan = TagsSql.collapseNames(rows).map { it.sql.substringBefore(" (").substringBefore(" SELECT").substringBefore(" WHERE") }
        // The duplicate is deleted before the survivor is renamed, whatever the colours or the order of the ids.
        val del = TagsSql.collapseNames(rows).indexOfFirst { it.sql == TagsSql.DELETE_TAG }
        val rename = TagsSql.collapseNames(rows).indexOfFirst { it.sql.startsWith("UPDATE tags SET name") }
        assertTrue(plan.toString(), del in 0 until rename)
        // Two names that differ for real are left alone.
        assertTrue(TagsSql.collapseNames(listOf(TagsSql.TagNameRow(1, "Beach", 0), TagsSql.TagNameRow(2, "Family", 1))).isEmpty())
    }

    @Test
    fun aFileFromANewerAppIsNeverOpenedForWriting() {
        assertEquals(TagsSql.OpenVerdict.CREATE, TagsSql.openVerdict(0, 1))
        assertEquals(TagsSql.OpenVerdict.AS_IS, TagsSql.openVerdict(1, 1))
        assertEquals(TagsSql.OpenVerdict.UPGRADE, TagsSql.openVerdict(1, 3))
        // Version 3 read by an app that knows 1: lowering the stored version would run steps 2 and 3 again later.
        assertEquals(TagsSql.OpenVerdict.TOO_NEW, TagsSql.openVerdict(3, 1))
        // Running steps again really does fail, which is why the file is refused instead of lowered.
        val twice = Sqlite3Cli.run(schema + TagsSql.statementsFor(0, 1).joinToString(";\n", postfix = ";\n"))
        assertTrue(twice.first != 0)
    }

    @Test
    fun aDamagedFileIsKeptUnderTheFirstFreeBackupNameAndNeverOverwritten() {
        assertEquals(".bak", TagsSql.backupSuffix { false })
        assertEquals(".bak2", TagsSql.backupSuffix { it == ".bak" })
        assertEquals(".bak3", TagsSql.backupSuffix { it == ".bak" || it == ".bak2" })
        // Every name taken: no name, so the damaged file stays where it is (and nothing is deleted).
        assertNull(TagsSql.backupSuffix { true })
    }

    @Test
    fun everyFileTheDatabaseCanLeaveBehindIsCountedInItsSize() {
        val all = TagsSql.companionSuffixes
        // Its own journal files, every backup name, and the journal files that go with each backup.
        for (own in listOf("-journal", "-wal", "-shm")) assertTrue(own, own in all)
        for (backup in TagsSql.BACKUP_SUFFIXES) {
            assertTrue(backup, backup in all)
            for (extra in TagsSql.SIDECARS) assertTrue(backup + extra, backup + extra in all)
        }
        assertEquals(all.size, all.toSet().size)
    }

    @Test
    fun replacingEverythingWritesTheWholeLibraryAgain() {
        val photos = (1L..3L).map { item(it, name = "p$it.jpg", size = 100 + it) }
        var lib = TagLibrary.EMPTY
        val t = lib.create("x")!!.also { lib = it.library }
        lib = lib.addTags(photos, listOf(t.tag!!.id)).library.setStars(photos.take(1), 2).library
        // Stale content first, then the rewrite: only the library is left.
        val stale = render(TagOp.PutTag(Tag(9, "stale")))
        val rewrite = TagsSql.rewrite(lib).joinToString("\n") { Sqlite3Cli.bind(it) }
        val read = load("$stale\n$rewrite")
        assertEquals(lib.tags, read.tags)
        assertEquals(lib.entries.toSet(), read.entries.toSet())
        assertEquals(lib.nextFileId, read.nextFileId)
        assertFalse(read.tags.any { it.name == "stale" })
    }

    // --- Writes that never take another photo's rows ---

    private fun seeded(): Triple<TagLibrary, Tag, Tag> {
        var lib = TagLibrary.EMPTY
        val beach = lib.create("beach")!!.also { lib = it.library }.tag!!
        val sea = lib.create("sea")!!.also { lib = it.library }.tag!!
        val a = item(1, name = "a.jpg", size = 11)
        val b = item(2, name = "b.jpg", size = 12)
        lib = lib.addTags(listOf(a, b), listOf(beach.id, sea.id)).library.setStars(listOf(a, b), 4).library.setLabel(listOf(b), 2).library
        return Triple(lib, beach, sea)
    }

    @Test
    fun writingOnePhotoNeverDeletesAnotherPhotosTagsOrRating() {
        val (lib, beach, sea) = seeded()
        val a = item(1, name = "a.jpg", size = 11)
        // The state of the file as saved, then one star tap on a.
        val change = lib.setStars(listOf(a), 1)
        val saved = Sqlite3Cli.render(writeAll(lib))
        val read = load(saved + "\n" + render(*change.ops.toTypedArray()))
        assertEquals(1, read.starsOf(a))
        assertEquals(listOf("beach", "sea"), read.tagsOf(a).map { it.name })
        val b = item(2, name = "b.jpg", size = 12)
        assertEquals(listOf("beach", "sea"), read.tagsOf(b).map { it.name })
        assertEquals(4, read.starsOf(b))
        assertEquals(2, read.labelOf(b))
        assertTrue(beach.id != sea.id)
    }

    /** The ops that write [lib] whole, one entry per PutFile (what a file made by many edits holds). */
    private fun writeAll(lib: TagLibrary): List<TagOp> =
        lib.tags.map { TagOp.PutTag(it) } + lib.entries.map { TagOp.PutFile(it) } + TagOp.SetCounters(lib.nextTagId, lib.nextFileId)

    @Test
    fun anEntryWrittenAgainIsUpdatedInPlaceWithoutLosingItsOtherRows() {
        val (lib, _, sea) = seeded()
        val e = lib.entries.first { it.key.name == "b.jpg" }
        // Same entry, one tag fewer and a new MediaStore id: the print row is updated, its rating row stays, the other entry is untouched.
        val moved = e.copy(key = TagKey(77, e.key.path, e.key.name, e.key.size), tagIds = e.tagIds - sea.id)
        val read = load(Sqlite3Cli.render(writeAll(lib)) + "\n" + render(TagOp.PutFile(moved)))
        val got = read.entries.first { it.fileId == e.fileId }
        assertEquals(moved, got)
        assertEquals(2, read.entries.size)
        assertEquals(setOf(77L, 1L), read.entries.map { it.key.id }.toSet())
    }

    @Test
    fun twoEntriesThatSwapMediaStoreIdsAreWrittenOneAfterTheOther() {
        // The media id is not unique: a swap is two plain updates. (It was the primary key once, and a swap could not be written.)
        val x = TaggedFile(1, TagKey(5, "DCIM/Camera/", "x.jpg", 500), setOf(1))
        val y = TaggedFile(2, TagKey(6, "DCIM/Camera/", "y.jpg", 500), setOf(1))
        val tag = Tag(1, "t")
        val swapped = listOf(x.copy(key = x.key.copy(id = 6)), y.copy(key = y.key.copy(id = 5)))
        val read = load(render(TagOp.PutTag(tag), TagOp.PutFile(x), TagOp.PutFile(y)) + "\n" + render(*swapped.map { TagOp.PutFile(it) }.toTypedArray()))
        assertEquals(swapped.toSet(), read.entries.toSet())
    }

    @Test
    fun aCounterOnlyEverGoesUpEvenWhenAskedToGoDown() {
        val read = load(render(TagOp.SetCounters(10, 20)) + "\n" + render(TagOp.SetCounters(3, 4)))
        assertEquals(10L, read.nextTagId)
        assertEquals(20L, read.nextFileId)
    }

    @Test
    fun theVolumesRoundTrip() {
        val read = load(render(TagOp.SetVolumes(setOf("external_primary", "1234-5678"))))
        assertEquals(setOf("external_primary", "1234-5678"), read.volumes)
        assertEquals(emptySet<String>(), load(render(TagOp.SetVolumes(setOf("a"))) + "\n" + render(TagOp.SetVolumes(emptySet()))).volumes)
    }

    @Test
    fun theKeptCopyNoticeRoundTripsAndGoesWhenDismissed() {
        assertTrue(load(render(TagOp.SetKeptCopy(true))).keptCopy)
        assertFalse(load(render(TagOp.SetKeptCopy(true)) + "\n" + render(TagOp.SetKeptCopy(false))).keptCopy)
        assertFalse(load("").keptCopy)
        // A full rewrite keeps it as it is.
        val on = TagLibrary.EMPTY.setKeptCopy(true)!!.library
        assertTrue(load(Sqlite3Cli.render(emptyList()) + TagsSql.rewrite(on).joinToString("\n") { Sqlite3Cli.bind(it) }).keptCopy)
    }

    @Test
    fun aRemapIsOneEntryUpdatedInPlace() {
        val (lib, _, _) = seeded()
        val a = item(1, name = "a.jpg", size = 11)
        val heic = item(40, name = "a.heic", size = 5)
        val ch = lib.remap(listOf(TagIdChange(a.id, heic.id, FilePrint(a.name, a.relativePath, a.sizeBytes), FilePrint(heic.name, heic.relativePath, heic.sizeBytes))))
        val read = load(Sqlite3Cli.render(writeAll(lib)) + "\n" + render(*ch.ops.toTypedArray()))
        assertEquals(ch.library.entries.toSet(), read.entries.toSet())
        assertEquals(listOf("beach", "sea"), read.tagsOf(heic).map { it.name })
    }
}
