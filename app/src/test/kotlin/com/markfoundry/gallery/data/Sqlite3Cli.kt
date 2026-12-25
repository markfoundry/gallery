package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagOp
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assume.assumeTrue

/**
 * The desktop `sqlite3` tool, which runs the app's real SQL on the JVM (Android's SQLiteDatabase needs a device). A test
 * that needs it calls [require]: where the tool is missing the test FAILS, so a machine without it cannot report a green
 * run that checked nothing. To skip on purpose (a CI image with no sqlite3), set `TAGS_SKIP_SQLITE=1`: the tests then
 * show as skipped, with that reason.
 */
object Sqlite3Cli {
    private val candidates = listOf("/usr/bin/sqlite3", "/usr/local/bin/sqlite3", "/opt/homebrew/bin/sqlite3")

    private val found: File? by lazy {
        candidates.map(::File).firstOrNull { it.canExecute() }
            ?: System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).map { File(it, "sqlite3") }.firstOrNull { it.canExecute() }
    }

    fun require(): File {
        found?.let { return it }
        assumeTrue("TAGS_SKIP_SQLITE is set: sqlite3 is missing and the SQL tests are skipped on purpose", System.getenv("TAGS_SKIP_SQLITE") != "1")
        throw AssertionError("sqlite3 was not found in ${candidates.joinToString()} or on the PATH: the SQL tests cannot run (set TAGS_SKIP_SQLITE=1 to skip them on purpose)")
    }

    /**
     * Runs [script] against [db] (a path, or `:memory:`) with foreign keys on. A `.print @@` after a SELECT ends its
     * output: the JSON arrays come back one per marker, in order (an empty result is an empty array). The exit code is
     * not zero when a statement failed (the script stops there, and an open transaction is rolled back).
     */
    fun run(script: String, db: String = ":memory:"): Pair<Int, List<JSONArray>> {
        val p = ProcessBuilder(require().path, "-bail", "-json", db).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write("PRAGMA foreign_keys = ON;\n$script") }
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor(30, TimeUnit.SECONDS)) { "sqlite3 did not finish" }
        if (p.exitValue() != 0) return p.exitValue() to emptyList<JSONArray>().also { println(out) }
        val pieces = out.split("@@\n").dropLast(1)
        return 0 to pieces.map { JSONArray(it.trim().ifEmpty { "[]" }) }
    }

    fun lit(v: Any): String = when (v) {
        is Long, is Int -> v.toString()
        else -> "'" + v.toString().replace("'", "''") + "'"
    }

    /** [st] with its arguments written into the question marks, left to right, ending in a semicolon. */
    fun bind(st: Stmt): String {
        var i = 0
        return st.sql.map { c -> if (c == '?') lit(st.args[i++]) else c.toString() }.joinToString("") + ";"
    }

    fun render(ops: List<TagOp>): String = ops.flatMap { TagsSql.render(it) }.joinToString("\n") { bind(it) }

    fun schema(): String = TagsSql.statementsFor(0, TagsSql.VERSION).joinToString(";\n", postfix = ";\n")

    /** The `.mode json` arrays of [TagsSql.LOAD], one per query, as the rows [TagsSql.assemble] takes. */
    fun rowsOf(arrays: List<JSONArray>): TagRows {
        fun JSONArray.each() = (0 until length()).map { getJSONObject(it) }
        return TagRows(
            arrays[0].each().map { Tag(it.getLong("id"), it.getString("name"), it.getInt("colour")) },
            arrays[1].each().map { PrintRow(it.getLong("file_id"), it.getLong("media_id"), it.getString("path"), it.getString("name"), it.getLong("size"), it.getLong("missing_ms")) },
            arrays[2].each().map { LinkRow(it.getLong("file_id"), it.getLong("tag_id")) },
            arrays[3].each().map { RatingRow(it.getLong("file_id"), it.getInt("stars"), it.getInt("colour_label")) },
            arrays[4].each().map { MetaRow(it.getString("key"), it.getString("value")) },
        )
    }

    /** [script] run against [db] followed by every query of [TagsSql.LOAD]: what a start would read back. */
    fun read(script: String, db: String = ":memory:"): TagLibrary {
        val load = TagsSql.LOAD.joinToString("\n") { "$it;\n.print @@" }
        val (code, arrays) = run("$script\n.mode json\n$load\n", db)
        check(code == 0) { "the script failed" }
        return TagsSql.assemble(rowsOf(arrays))
    }
}

/**
 * A [TagPersistence] on a real database file made by the `sqlite3` tool, with the app's own statements. [failLoads] makes
 * [load] fail as a busy database would; [applied] and [rewritten] count what the store asked it to write.
 *
 * A file that is not a database at all is handled the way Android's helper does it: the open fails, its error handler moves
 * the file aside with [TagFiles.keepAside] (the app's own code, on the real file), and the NEXT open starts a new file.
 */
class Sqlite3FilePersistence(val file: File) : TagPersistence {
    var failLoads = false
    var applied = 0
    var rewritten = 0
    private var movedAside = false

    init {
        if (!file.exists()) create()
    }

    private fun create() {
        check(Sqlite3Cli.run(Sqlite3Cli.schema(), file.path).first == 0) { "could not create ${file.path}" }
    }

    /** The 16 bytes every SQLite file starts with. */
    private fun isDatabase(): Boolean = file.length() == 0L || file.inputStream().use { it.readNBytes(16) }.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1))

    override fun load(): TagLibrary? {
        if (failLoads) return null
        if (file.exists() && !isDatabase()) {
            if (TagFiles.keepAside(file) != null) movedAside = true
            return null
        }
        if (!file.exists()) create()
        val read = TagsSql.LOAD.joinToString("\n") { "$it;\n.print @@" }
        val (code, arrays) = Sqlite3Cli.run(".mode json\n$read\n", file.path)
        if (code != 0) return null
        return TagsSql.assemble(Sqlite3Cli.rowsOf(arrays))
    }

    override fun takeKeptCopy(): Boolean = movedAside.also { movedAside = false }

    override fun apply(ops: List<TagOp>) {
        applied++
        transaction(Sqlite3Cli.render(ops))
    }

    override fun rewrite(library: TagLibrary) {
        rewritten++
        transaction(TagsSql.rewrite(library).joinToString("\n") { Sqlite3Cli.bind(it) })
    }

    private fun transaction(body: String) {
        val (code, _) = Sqlite3Cli.run("BEGIN;\n$body\nCOMMIT;\n", file.path)
        if (code != 0) throw IllegalStateException("the write failed")
    }
}
