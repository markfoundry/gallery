package com.markfoundry.gallery.ml

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The SQL of [SqliteFaceTables] ([FaceSql]). Every statement is compiled against the schema by the desktop `sqlite3`
 * tool (skipped where it is missing), so a typo in a column or a wrong number of values fails here, not on a phone.
 * Not covered on the JVM: Android's SQLiteDatabase itself (binding, transactions, the file); see docs/models.md, section 9.
 */
class FaceSqlTest {
    private val sqlite = File("/usr/bin/sqlite3")

    private fun runSqlite(script: String): Pair<Int, String> {
        val p = ProcessBuilder(sqlite.path, "-bail", ":memory:").redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(script) }
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor(30, TimeUnit.SECONDS)) { "sqlite3 did not finish" }
        return p.exitValue() to out
    }

    @Test
    fun everyStatementCompilesAgainstTheSchema() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val statements = FaceSql.STATEMENTS + FaceSql.deleteIn("faces", listOf(1L, 2L)) +
            FaceSql.TABLES.map { "DELETE FROM $it" }
        val script = (FaceSql.SCHEMA + statements.map { "EXPLAIN $it" }).joinToString(";\n", postfix = ";\n")
        val (code, out) = runSqlite(script)
        assertEquals(out, 0, code)
    }

    @Test
    fun theCheckItselfCatchesABrokenStatement() {
        assumeTrue("no sqlite3 on this machine", sqlite.canExecute())
        val script = (FaceSql.SCHEMA + "EXPLAIN SELECT id, colour FROM faces").joinToString(";\n", postfix = ";\n")
        val (code, out) = runSqlite(script)
        assertTrue(out, code != 0 && out.contains("no such column"))
    }

    @Test
    fun theSchemaCreatesExactlyTheTablesThatAreClearedAndDropped() {
        val created = FaceSql.SCHEMA.mapNotNull { Regex("""^CREATE TABLE (\w+) """).find(it)?.groupValues?.get(1) }
        assertEquals(FaceSql.TABLES, created)
    }

    @Test
    fun deletesAreChunkedAndNameEveryIdOnce() {
        assertTrue(FaceSql.deleteIn("photos", emptyList()).isEmpty())
        val ids = (1L..1201L).toList()
        val sql = FaceSql.deleteIn("photos", ids)
        assertEquals(3, sql.size)
        val named = sql.flatMap { s ->
            assertTrue(s, s.startsWith("DELETE FROM photos WHERE id IN ("))
            s.substringAfter('(').substringBefore(')').split(',').map(String::toLong).also { assertTrue(it.size <= FaceSql.DELETE_CHUNK) }
        }
        assertEquals(ids, named)
    }

    @Test
    fun exemplarsSurviveTheirTextColumn() {
        assertEquals("", FaceSql.exemplarsText(emptyList()))
        assertEquals(emptyList<Long>(), FaceSql.exemplars(""))
        assertEquals(emptyList<Long>(), FaceSql.exemplars(null))
        assertEquals(listOf(3L, 10L, 7L), FaceSql.exemplars(FaceSql.exemplarsText(listOf(3L, 10L, 7L))))
        assertEquals(listOf(4L), FaceSql.exemplars("x,4,"))
    }
}
