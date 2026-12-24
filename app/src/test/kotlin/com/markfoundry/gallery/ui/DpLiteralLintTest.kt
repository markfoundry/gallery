package com.markfoundry.gallery.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design 10.1: screens and shared components take sizes from `LocalLookTokens`, `Spacing`, the part sizes of
 * `ui/theme/PartSizes.kt` and `MaterialTheme`, not raw numbers. This greps every folder of `ui/` but `ui/theme` (the
 * token layer itself) for `<number>.dp` (0.dp and 1.dp are allowed) and fails when a file has more than its count in
 * `src/test/resources/dp-literal-baseline.txt`, the literals that predate the rule. Lower counts pass: after removing
 * literals, lower the file's number (or delete its line at 0). The current counts are written to
 * `build/reports/dp-literals.txt` for copying.
 */
class DpLiteralLintTest {
    private val ui = File("src/main/kotlin/com/markfoundry/gallery/ui")
    private val excluded = setOf("theme")
    private val literal = Regex("""(?<![\w.])(\d+(?:\.\d+)?)\.dp\b""")
    private val allowed = setOf("0", "1")

    /** Raw dp literals per file (path relative to `ui/`), comments ignored. */
    private fun scan(): Map<String, Int> = ui.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .filter { it.relativeTo(ui).invariantSeparatorsPath.substringBefore('/') !in excluded }
        .associate { file ->
            val count = file.readLines().sumOf { raw ->
                val line = raw.substringBefore("//").trim()
                if (line.startsWith("*") || line.startsWith("/*")) 0 else literal.findAll(line).count { it.groupValues[1] !in allowed }
            }
            file.relativeTo(ui).invariantSeparatorsPath to count
        }
        .filterValues { it > 0 }
        .toSortedMap()

    private fun baseline(): Map<String, Int> {
        val text = javaClass.classLoader!!.getResource("dp-literal-baseline.txt")?.readText() ?: return emptyMap()
        return text.lines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .associate { line -> line.substringBeforeLast(' ').trim() to line.substringAfterLast(' ').toInt() }
    }

    @Test
    fun noNewRawDpLiteralsInScreens() {
        assertTrue("run from the app module: ${ui.absolutePath}", ui.isDirectory)
        val now = scan()
        File("build/reports").mkdirs()
        File("build/reports/dp-literals.txt").writeText(now.entries.joinToString("\n", postfix = "\n") { "${it.key} ${it.value}" })
        val allowance = baseline()
        val over = now.filter { (file, count) -> count > (allowance[file] ?: 0) }
            .map { (file, count) -> "ui/$file has $count raw dp literals, baseline ${allowance[file] ?: 0}" }
        assertTrue(
            "Use LocalLookTokens, Spacing or MaterialTheme instead of raw dp in screens (design 10.1):\n" + over.joinToString("\n"),
            over.isEmpty(),
        )
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val line = "Modifier.padding(16.dp).size(0.dp).offset(1.dp).height(2.5.dp).width(foo.dp) // 99.dp"
        val hits = literal.findAll(line.substringBefore("//")).map { it.groupValues[1] }.filter { it !in allowed }.toList()
        assertEquals(listOf("16", "2.5"), hits)
    }
}
