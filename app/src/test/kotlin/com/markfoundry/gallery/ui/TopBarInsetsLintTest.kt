package com.markfoundry.gallery.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design 4.5: beside the rail, a top bar's title lines up with the content. Material's default top bar insets add the
 * start cutout the rail already covers, so every top bar on a screen that can sit beside the rail passes its
 * `windowInsets` (`topBarInsets()`). The Vault, the viewer and the editor are full screen with no rail and keep the
 * default.
 */
class TopBarInsetsLintTest {
    private val ui = File("src/main/kotlin/com/markfoundry/gallery/ui")
    private val fullScreen = setOf("vault", "viewer", "editor")
    private val bar = Regex("""(?<![\w.])(TopAppBar|LargeTopAppBar|MediumTopAppBar|CenterAlignedTopAppBar)\(""")

    /** The text from [open] (an opening bracket) to its matching close. */
    private fun block(s: String, open: Int): String {
        var depth = 0
        for (i in open until s.length) {
            if (s[i] == '(') depth++ else if (s[i] == ')' && --depth == 0) return s.substring(open, i + 1)
        }
        return s.substring(open)
    }

    /** Line numbers of top bars in [s] that take Material's default insets. */
    private fun defaultInsets(s: String): List<Int> = bar.findAll(s)
        .filter { m -> !s.substring(0, m.range.first).trimEnd().endsWith("fun") && "windowInsets" !in block(s, m.range.last) }
        .map { m -> s.substring(0, m.range.first).count { it == '\n' } + 1 }
        .toList()

    @Test
    fun topBarsBesideTheRailSkipTheStartInset() {
        assertTrue("run from the app module: ${ui.absolutePath}", ui.isDirectory)
        val found = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.relativeTo(ui).invariantSeparatorsPath.substringBefore('/') !in fullScreen }
            .flatMap { f -> defaultInsets(f.readText()).map { "ui/${f.relativeTo(ui).invariantSeparatorsPath}:$it" } }
            .toList()
        assertTrue("Top bars that pad the start cutout again beside the rail (use topBarInsets()):\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun theScannerSeesADefaultInsetBar() {
        assertEquals(listOf(1), defaultInsets("TopAppBar(title = { Text(\"A\") })"))
        assertEquals(listOf(2), defaultInsets("val x = 1\nLargeTopAppBar(\n  title = { Text(\"A\") },\n)"))
        assertTrue(defaultInsets("TopAppBar(windowInsets = topBarInsets(), title = { Text(\"A\") })").isEmpty())
        assertTrue(defaultInsets("val c = TopAppBarDefaults.topAppBarColors()").isEmpty())
    }
}
