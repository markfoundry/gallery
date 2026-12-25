package com.markfoundry.gallery.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design 8: TalkBack names every button. An icon-only Material button (`IconButton` and its filled, tonal, outlined
 * and toggle forms, and the floating action buttons) whose content only has `Icon(..., contentDescription = null)`
 * and no `contentDescription` of its own is read as "Button, unlabelled". `ToolbarIconButton` always labels itself.
 * Declarations (`fun FilledTonalIconButton(` in the Dot kit, which passes its caller's content through) are not calls.
 */
class IconButtonLabelLintTest {
    private val ui = File("src/main/kotlin/com/markfoundry/gallery/ui")
    private val button = Regex("""(?<!fun )\b(IconButton|FilledIconButton|FilledTonalIconButton|OutlinedIconButton|IconToggleButton|FilledIconToggleButton|FloatingActionButton|SmallFloatingActionButton)\(""")
    private val description = Regex("""contentDescription\s*=\s*([^,\n)]+)""")

    /** The text from [open] (an opening bracket) to its matching close. */
    private fun block(s: String, open: Int, o: Char, c: Char): String {
        var depth = 0
        for (i in open until s.length) {
            if (s[i] == o) depth++ else if (s[i] == c && --depth == 0) return s.substring(open, i + 1)
        }
        return s.substring(open)
    }

    /** Line numbers of unlabelled icon buttons in [s]. */
    private fun unlabelled(s: String): List<Int> = button.findAll(s).mapNotNull { m ->
        val args = block(s, m.range.last, '(', ')')
        if ("contentDescription" in args) return@mapNotNull null
        var j = m.range.last + args.length
        while (j < s.length && s[j].isWhitespace()) j++
        val content = if (j < s.length && s[j] == '{') block(s, j, '{', '}') else args.substringAfter("content", "")
        val labels = description.findAll(content).map { it.groupValues[1].trim() }.toList()
        if (labels.isNotEmpty() && labels.any { it != "null" }) null else s.substring(0, m.range.first).count { it == '\n' } + 1
    }.toList()

    @Test
    fun everyIconButtonHasALabel() {
        assertTrue("run from the app module: ${ui.absolutePath}", ui.isDirectory)
        val found = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> unlabelled(f.readText()).map { "ui/${f.relativeTo(ui).invariantSeparatorsPath}:$it" } }
            .toList()
        assertTrue("Icon-only buttons TalkBack cannot name (design 8):\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun theScannerSeesAnUnlabelledButton() {
        assertEquals(listOf(1), unlabelled("IconButton(onClick = {}) { Icon(Icons.Outlined.Close, contentDescription = null) }"))
        assertTrue(unlabelled("IconButton(onClick = {}) { Icon(Icons.Outlined.Close, contentDescription = \"Close\") }").isEmpty())
        assertTrue(unlabelled("fun FilledTonalIconButton(onClick: () -> Unit, content: @Composable () -> Unit) {}").isEmpty())
        assertTrue(unlabelled("IconButton(onClick = {}, modifier = Modifier.semantics { contentDescription = \"Play\" }) { Icon(x, contentDescription = null) }").isEmpty())
    }
}
