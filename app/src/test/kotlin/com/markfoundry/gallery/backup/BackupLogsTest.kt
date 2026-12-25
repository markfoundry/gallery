package com.markfoundry.gallery.backup

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A log line with the exception in it prints its message and stack, and a drive's exceptions name the document or the Uri
 * (a folder of someone's photos). The backup and drive code logs the exception's class name and nothing else.
 */
class BackupLogsTest {
    private val roots = listOf("backup", "data/drive", "ui/drives", "ui/backup")
    private val base = File("src/main/kotlin/com/markfoundry/gallery")

    private val withThrowable = Regex("""Log\.[a-z]\([^\n]*,\s*(e|t|ex|error|throwable)\)""")
    private val naming = Regex("""Log\.[a-z]\([^\n]*\$\{?\w*(uri|tree|docId|documentId|name|path)\b""", RegexOption.IGNORE_CASE)

    private fun logLines(): List<Triple<String, Int, String>> {
        assertTrue("run from the app module: ${base.absolutePath}", base.isDirectory)
        return roots.flatMap { r ->
            File(base, r).walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
                f.readLines().withIndex().filter { "Log." in it.value }.map { Triple(f.name, it.index + 1, it.value.trim()) }
            }.toList()
        }
    }

    @Test
    fun noLogLineCarriesTheExceptionItself() {
        val bad = logLines().filter { withThrowable.containsMatchIn(it.third) }
        assertTrue("log the class name instead: $bad", bad.isEmpty())
    }

    @Test
    fun noLogLineNamesADocumentOrAUri() {
        val bad = logLines().filter { naming.containsMatchIn(it.third) }
        assertTrue("these name a document, a tree or a Uri: $bad", bad.isEmpty())
    }
}
