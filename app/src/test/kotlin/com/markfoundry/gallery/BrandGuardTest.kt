package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DESIGN-DOT risk 4: the Dot look is our own. No part of the phone maker whose design language inspired it ships: not
 * its name, its typeface names, or its red. This scans every source and resource file under `app/src` (main and
 * test) and under the cloud package's `src`, which ships inside the app, for those words, case-insensitive, and the main
 * sources for the red. The words are built from pieces here so this file does not match itself; plain uses of the English
 * word on its own are fine.
 */
class BrandGuardTest {
    private val src = File("src")

    /** The app's sources and the package's. Each must exist, or the scan would pass on nothing. */
    private fun roots(): List<File> = listOf(src, File(SourceScan.packageModule, "src")).onEach { assertTrue("run from the app module: ${it.absolutePath}", it.isDirectory) }
    private val maker = "noth" + "ing"
    private val phrases = listOf(
        Regex("""\b$maker[\s_-]*os\b""", RegexOption.IGNORE_CASE),
        Regex("""\b$maker[\s_-]*phone\b""", RegexOption.IGNORE_CASE),
        Regex("""\b$maker[\s_-]*(ear|glyph|font)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bn${"dot"}\b""", RegexOption.IGNORE_CASE),
        Regex("""\bn${"type"}[\s_-]*82\b""", RegexOption.IGNORE_CASE),
    )
    private val theirRed = Regex("""D7${"1921"}""", RegexOption.IGNORE_CASE)

    private fun files(root: File) = root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "kts", "xml", "json", "txt", "md", "pro") }

    @Test
    fun noForbiddenNamesAnywhereInTheSources() {
        val hits = roots().asSequence().flatMap { files(it) }.flatMap { f ->
            f.readLines().withIndex().filter { (_, line) -> phrases.any { it.containsMatchIn(line) } }.map { (i, line) -> "${f.path}:${i + 1}: ${line.trim()}" }
        }.toList()
        assertTrue("Forbidden names (DESIGN-DOT guardrails):\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun theirRedIsNotInTheApp() {
        val hits = roots().asSequence().flatMap { files(File(it, "main")) }.filter { theirRed.containsMatchIn(it.readText()) }.map { it.path }.toList()
        assertTrue("A colour that is not ours: $hits", hits.isEmpty())
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val bad = listOf("Inspired by ${maker.uppercase()} OS", "an ${"N"}dot face", "${maker}_phone")
        assertTrue(bad.all { line -> phrases.any { it.containsMatchIn(line) } })
        val fine = listOf("Nothing here yet", "secondOther", "handOther", "There is nothing to show")
        assertTrue(fine.none { line -> phrases.any { it.containsMatchIn(line) } })
    }
}
