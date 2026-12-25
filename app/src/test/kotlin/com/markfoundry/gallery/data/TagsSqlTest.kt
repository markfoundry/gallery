package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.Holds
import com.markfoundry.gallery.domain.OrganizeFixtures.item
import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagOp
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The SQL behind [SqliteTagPersistence] ([TagsSql]) run for real by the desktop `sqlite3` tool (skipped where it is
 * missing): the schema, every statement, the rules the schema enforces, each [TagOp] replayed against the file and
 * read back into a [TagLibrary], and the upgrade path. Not covered on the JVM: Android's SQLiteDatabase itself (binding,
 * the helper's callbacks), which only a device has.
 */
class TagsSqlTest {
    private val sqlite = File("/usr/bin/sqlite3")

    /**
     * Runs [script] in a fresh in-memory database with foreign keys on. A `.print @@` after a SELECT ends its output:
     * the arrays come back one per marker, in order (an empty result prints nothing, so it is an empty array).
     */
    private fun run(script: String): Pair<Int, List<JSONArray>> {
        val p = ProcessBuilder(sqlite.path, "-bail", "-json", ":memory:").redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write("PRAGMA foreign_keys = ON;\n$script") }
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor(30, TimeUnit.SECONDS)) { "sqlite3 did not finish" }
        if (p.exitValue() != 0) return p.exitValue() to emptyList<JSONArray>().also { println(out) }
        val pieces = out.split("@@\n").dropLast(1)
        return 0 to pieces.map { JSONArray(it.trim().ifEmpty { "[]" }) }
    }

    private fun lit(v: Any): String = when (v) {
        is Long, is Int -> v.toString()
        else -> "'" + v.toString().replace("'", "''") + "'"
    }

    private fun render(vararg ops: TagOp): String = ops.flatMap { TagsSql.render(it) }.joinToString("\n") { st ->
        var i = 0
        // Arguments are placed one by one into the question marks, left to right.
        val sql = st.sql.map { c -> if (c == '?') lit(st.args[i++]) else c.toString() }.joinToString("")
        "$sql;"
    }

    private val schema get() = TagsSql.statementsFor(0, TagsSql.VERSION).joinToString(";\n", postfix = ";\n")

    private fun load(script: String): TagLibrary {
        val read = TagsSql.LOAD.joinToString("\n") { "$it;\n.print @@" }
        val (code, arrays) = run("$schema$script\n.mode json\n$read\n")
        assertEquals(0, code)
        fun JSONArray.each() = (0 until length()).map { getJSONObject(it) }
        return TagsSql.assemble(
            arrays[0].each().map { Tag(it.getLong("id"), it.getString("name"), it.getInt("colour")) },
            arrays[1].each().map { PrintRow(it.getLong("media_id"), it.getString("path"), it.getString("name"), it.getLong("size"), it.getLong("missing_ms")) },
            arrays[2].each().map { LinkRow(it.getLong("media_id"), it.getLong("tag_id")) },
            arrays[3].each().map { RatingRow(it.getLong("media_id"), it.getInt("stars"), it.getInt("colour_label")) },
        )
    }

    @Test
    fun everyStatementCompilesAgainstTheSchema() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val statements = TagsSql.LOAD + TagsSql.ALL_STATEMENTS
        val script = schema + statements.joinToString(";\n", postfix = ";\n") { "EXPLAIN $it" }
        val (code, _) = run(script)
        assertEquals(0, code)
    }

    @Test
    fun theCheckItselfCatchesABrokenStatement() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val (code, _) = run(schema + "EXPLAIN SELECT id, shade FROM tags;\n")
        assertTrue(code != 0)
    }

    @Test
    fun aTagNameIsUniqueWithoutRegardToAsciiCase() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val (code, _) = run(schema + "INSERT INTO tags (id, name, colour) VALUES (1, 'Beach', 0);\nINSERT INTO tags (id, name, colour) VALUES (2, 'beach', 0);\n")
        assertTrue("the second insert must fail", code != 0)
    }

    @Test
    fun deletingATagTakesItsLinksAndAForgottenPhotoTakesItsPrint() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val a = item(1, name = "a.jpg", size = 11)
        val made = TagLibrary.EMPTY.create("beach")!!
        val put = made.library.addTags(listOf(a), listOf(made.tag!!.id))
        val del = put.library.delete(made.tag!!.id)
        val counts = ".mode json\nSELECT COUNT(*) AS n FROM media_tags;\n.print @@\nSELECT COUNT(*) AS n FROM tags;\n.print @@\nSELECT COUNT(*) AS n FROM media_prints;\n.print @@\n"
        fun n(arrays: List<JSONArray>, i: Int) = arrays[i].getJSONObject(0).getInt("n")
        // The tag alone: the cascade takes its links, the photo's print stays.
        val (c1, tagOnly) = run(schema + render(*(made.ops + put.ops).toTypedArray()) + "\n" + render(TagOp.DeleteTag(made.tag!!.id)) + "\n" + counts)
        assertEquals(0, c1)
        assertEquals(listOf(0, 0, 1), listOf(n(tagOnly, 0), n(tagOnly, 1), n(tagOnly, 2)))
        // The library's whole change: the photo is forgotten too.
        assertTrue(del.ops.any { it is TagOp.DeleteFiles })
        val (c2, all) = run(schema + render(*(made.ops + put.ops + del.ops).toTypedArray()) + "\n" + counts)
        assertEquals(0, c2)
        assertEquals(listOf(0, 0, 0), listOf(n(all, 0), n(all, 1), n(all, 2)))
    }

    @Test
    fun changesReplayedAgainstTheFileReadBackAsTheSameLibrary() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val photos = (1L..6L).map { item(it, name = "p$it.jpg", size = 100 + it) }
        val ops = ArrayList<TagOp>()
        var lib = TagLibrary.EMPTY
        fun step(change: com.markfoundry.gallery.domain.TagChange?) {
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
        // A photo that moved to a new id (renumbered) is written as a replacement.
        step(lib.addTags(listOf(photos[0].copy(id = 70)), listOf(cafe.id)))
        step(lib.merge(family.id, beach.id))
        val read = load(render(*ops.toTypedArray()))
        assertEquals(lib.tags, read.tags)
        assertEquals(lib.entries.toSet(), read.entries.toSet())
        // And through the library's own reading.
        val now = photos.map { if (it.id == 1L) it.copy(id = 70) else it }
        assertEquals(lib.states(now), read.states(now))
        assertEquals(Holds.SOME, read.states(now)[beach.id])
    }

    @Test
    fun aFileNameWithAQuoteAndUnicodeSurvives() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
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
        val created = TagsSql.statementsFor(0, TagsSql.VERSION).mapNotNull { Regex("""^CREATE TABLE (\w+) """).find(it)?.groupValues?.get(1) }
        assertEquals(TagsSql.TABLES, created)
        assertTrue(TagsSql.statementsFor(TagsSql.VERSION, TagsSql.VERSION).isEmpty())
    }

    @Test
    fun anUpgradeKeepsWhatIsAlreadyStored() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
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

    @Test
    fun replacingEverythingWritesTheWholeLibraryAgain() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val photos = (1L..3L).map { item(it, name = "p$it.jpg", size = 100 + it) }
        var lib = TagLibrary.EMPTY
        val t = lib.create("x")!!.also { lib = it.library }
        lib = lib.addTags(photos, listOf(t.tag!!.id)).library.setStars(photos.take(1), 2).library
        // Stale content first, then the rewrite: only the library is left.
        val stale = render(TagOp.PutTag(Tag(9, "stale")))
        val rewrite = TagsSql.rewrite(lib).joinToString("\n") { st ->
            var i = 0
            st.sql.map { c -> if (c == '?') lit(st.args[i++]) else c.toString() }.joinToString("") + ";"
        }
        val read = load("$stale\n$rewrite")
        assertEquals(lib.tags, read.tags)
        assertEquals(lib.entries.toSet(), read.entries.toSet())
        assertFalse(read.tags.any { it.name == "stale" })
    }
}
