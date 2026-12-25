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

    /** [script] run like [run] but with the tool's own output kept: the exit code and everything it printed (errors too). */
    fun runText(script: String, db: String = ":memory:"): Pair<Int, String> {
        val p = ProcessBuilder(require().path, "-bail", "-json", db).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write("PRAGMA foreign_keys = ON;\n$script") }
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor(30, TimeUnit.SECONDS)) { "sqlite3 did not finish" }
        return p.exitValue() to out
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
 * A damaged file is what the tool itself reports ("file is not a database", "malformed"), and then it is handled the way
 * Android's helper does it: the call fails, its error handler moves the file aside with [TagFiles.keepAside] (the app's own
 * code, on the real file, which also leaves the marker for the notice), and the NEXT call opens a new file. Not covered:
 * Android's `SQLiteDatabaseCorruptException` and the helper's own call of the handler.
 */
class Sqlite3FilePersistence(val file: File) : TagPersistence {
    var failLoads = false
    var applied = 0
    var rewritten = 0

    init {
        if (!file.exists()) create()
    }

    private fun create() {
        check(Sqlite3Cli.run(Sqlite3Cli.schema(), file.path).first == 0) { "could not create ${file.path}" }
    }

    /** The tool's verdict on a failed run: damage, as opposed to a busy file or a bad statement. */
    private fun damaged(text: String) = listOf("not a database", "malformed", "disk image").any { text.contains(it, ignoreCase = true) }

    /** Runs [script] on the file (made first when it is not there, as the helper's onCreate would); damage is kept aside and reported as null. */
    private fun guarded(script: String): Pair<Int, String>? {
        if (!file.exists()) create()
        val r = Sqlite3Cli.runText(script, file.path)
        if (r.first != 0 && damaged(r.second)) {
            TagFiles.keepAside(file)
            return null
        }
        return r
    }

    override fun load(): TagLibrary? {
        if (failLoads) return null
        val read = TagsSql.LOAD.joinToString("\n") { "$it;\n.print @@" }
        val (code, text) = guarded(".mode json\n$read\n") ?: return null
        if (code != 0) return null
        return TagsSql.assemble(Sqlite3Cli.rowsOf(text.split("@@\n").dropLast(1).map { org.json.JSONArray(it.trim().ifEmpty { "[]" }) }))
    }

    override fun keptCopy(): Boolean = TagFiles.hasMarker(file)

    override fun clearKeptCopy() = TagFiles.clearMarker(file)

    override fun apply(ops: List<TagOp>) {
        applied++
        transaction(Sqlite3Cli.render(ops))
    }

    override fun rewrite(library: TagLibrary) {
        rewritten++
        transaction(TagsSql.rewrite(library).joinToString("\n") { Sqlite3Cli.bind(it) })
    }

    private fun transaction(body: String) {
        val r = guarded("BEGIN;\n$body\nCOMMIT;\n") ?: throw IllegalStateException("the file was damaged and has been kept aside")
        if (r.first != 0) throw IllegalStateException("the write failed")
    }
}

/**
 * An [UpgradeDb] on a real file through the desktop `sqlite3` tool, behaving like the helper's transaction: foreign keys are
 * on, every statement runs inside ONE transaction that only [commit] makes permanent, a statement the database refuses for a
 * constraint is undone alone and thrown as [ConstraintViolation], and any other failure is thrown as it is (the caller
 * then [rollback]s, as the helper does when onUpgrade throws). Each call replays the transaction so far in a fresh process,
 * which is slow but exact. [inject] may make a statement fail on purpose (a full disk, say).
 *
 * What it cannot cover: Android's `SQLiteOpenHelper` itself (it opens the transaction, calls onUpgrade, stamps
 * the version), the exception classes of `SQLiteDatabase` (the adapter's translation to [ConstraintViolation]), the SQLite
 * version of a phone, and real I/O errors.
 */
class Sqlite3UpgradeDb(private val file: String, private val inject: (Stmt) -> Throwable? = { null }) : UpgradeDb {
    private val done = ArrayList<String>()

    private fun replay() = "BEGIN;\n" + done.joinToString("\n") + "\n"

    private fun query(sql: String): org.json.JSONArray {
        val (code, text) = Sqlite3Cli.runText("${replay()}.mode json\n$sql;\n.print @@\n", file)
        check(code == 0) { text }
        return org.json.JSONArray(text.substringBefore("@@").trim().ifEmpty { "[]" })
    }

    override fun columns(table: String): Set<String> = query("PRAGMA table_info($table)").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("name") }.toSet() }

    override fun tagNames(): List<TagsSql.TagNameRow> = query(TagsSql.LOAD[0]).let { a ->
        (0 until a.length()).map { a.getJSONObject(it).let { r -> TagsSql.TagNameRow(r.getLong("id"), r.getString("name"), r.getInt("colour")) } }
    }

    override fun check(sql: String) {
        query(sql)
    }

    override fun exec(stmt: Stmt) {
        inject(stmt)?.let { throw it }
        val bound = Sqlite3Cli.bind(stmt)
        val (code, text) = Sqlite3Cli.runText("${replay()}$bound\nROLLBACK;\n", file)
        if (code == 0) {
            done += bound
            return
        }
        if (text.contains("constraint failed", ignoreCase = true)) throw ConstraintViolation(text)
        throw IllegalStateException(text)
    }

    /** Makes everything run so far permanent and stamps [version], as the helper does when onUpgrade returns. */
    fun commit(version: Int) {
        val (code, text) = Sqlite3Cli.runText("${replay()}COMMIT;\nPRAGMA user_version = $version;\n", file)
        check(code == 0) { text }
    }

    /** Throws everything away, as the helper does when onUpgrade throws: nothing was ever written to the file. */
    fun rollback() = done.clear()

    /** [TagsUpgrade] run the way the helper runs onUpgrade; true when it committed, false when it rolled back (the error is in [failure]). */
    fun upgrade(old: Int, new: Int): Boolean = try {
        TagsUpgrade.run(this, old, new)
        commit(new)
        true
    } catch (e: Exception) {
        failure = e
        rollback()
        false
    }

    var failure: Exception? = null
}
