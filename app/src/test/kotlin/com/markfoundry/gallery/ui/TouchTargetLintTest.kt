package com.markfoundry.gallery.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design 8: every interactive element is at least 48 x 48 dp. This reads each modifier chain in `ui/` that makes
 * something clickable (`clickable`, `combinedClickable`, `selectable`, `toggleable`) and fails when the same chain
 * gives it an explicit `size` or `height` under 48 dp, unless the chain also calls `minimumInteractiveComponentSize()`.
 * Sizes are worked out from `N.dp` literals and the `val x = ...` tokens of the ui code (`Spacing.l`,
 * `EditorMetrics.colourDot + EditorMetrics.colourRing * 4`); a size it cannot work out is not judged. A clickable
 * text has no explicit size and is not seen here: those were checked on the emulator (docs/ACCESSIBILITY.md).
 */
class TouchTargetLintTest {
    private val ui = File("src/main/kotlin/com/markfoundry/gallery/ui")
    private val click = Regex("""\.(clickable|combinedClickable|selectable|toggleable|triStateToggleable)\s*[({]""")
    private val sized = Regex("""\.(size|height|requiredSize|requiredHeight)\(((?:[^()]|\([^()]*\))*)\)""")
    private val token = Regex("""\d+(?:\.\d+)?\.dp|\d+(?:\.\d+)?f?|[A-Za-z_][\w.]*|[-+*/()]""")
    private val declaration = Regex("""^\s*(?:(?:internal|private|const)\s+)*val (\w+)(?:\s*:\s*Dp)?\s*=\s*(.+?)\s*$""")
    private val objectStart = Regex("""^\s*(?:(?:internal|private|data)\s+)*object (\w+)""")

    private class Token(val owner: String?, val expr: String, val file: File)

    /** Every `val name = expression` in [files], by name, with the object it sits in. */
    private fun tokens(files: List<File>): Map<String, List<Token>> {
        val all = HashMap<String, MutableList<Token>>()
        for (f in files) {
            var owner: String? = null
            for (raw in f.readLines()) {
                val line = raw.substringBefore("//")
                objectStart.find(line)?.let { owner = it.groupValues[1] }
                declaration.find(line)?.let { all.getOrPut(it.groupValues[1]) { mutableListOf() } += Token(owner, it.groupValues[2], f) }
            }
        }
        return all
    }

    /** The dp value of [expr] in [file], or null when it cannot be worked out from literals and tokens. */
    private fun dp(expr: String, file: File, tokens: Map<String, List<Token>>, depth: Int = 0): Double? {
        if (depth > MAX_DEPTH) return null
        val parts = token.findAll(expr).map { it.value }.toList()
        if (parts.joinToString("") != expr.filterNot(Char::isWhitespace)) return null
        val values = ArrayList<String>()
        for (p in parts) {
            values += when {
                p.endsWith(".dp") -> p.removeSuffix(".dp")
                p[0].isDigit() -> p.removeSuffix("f")
                p in OPERATORS -> p
                else -> {
                    val name = p.substringAfterLast('.')
                    val owner = p.substringBeforeLast('.', "").substringAfterLast('.').ifEmpty { null }
                    val candidates = tokens[name].orEmpty().let { c -> if (owner != null) c.filter { it.owner == owner } else c.filter { it.file == file }.ifEmpty { c } }
                    val one = candidates.singleOrNull() ?: return null
                    (dp(one.expr, one.file, tokens, depth + 1) ?: return null).toString()
                }
            }
        }
        return Arithmetic(values).value()
    }

    /** Clickable chains of [text] with an explicit size under 48 dp: "line: .size(...)". */
    private fun smallTargets(text: String, file: File, tokens: Map<String, List<Token>>): List<String> {
        val lines = text.lines()
        val found = ArrayList<String>()
        var i = 0
        while (i < lines.size) {
            val head = lines[i].trim()
            if (!head.contains("odifier") || head.startsWith("*") || head.startsWith("//")) {
                i++
                continue
            }
            var j = i + 1
            while (j < lines.size && lines[j].trim().startsWith(".")) j++
            val chain = lines.subList(i, j).joinToString(" ") { it.substringBefore("//").trim() }
            if (click.containsMatchIn(chain) && "minimumInteractiveComponentSize" !in chain) {
                for (m in sized.findAll(chain)) {
                    val values = m.groupValues[2].split(',').map { dp(it.substringAfter('=').trim(), file, tokens) }
                    if (values.any { it != null && it < TARGET_DP }) found += "${i + 1}: ${m.value}"
                }
            }
            i = j
        }
        return found
    }

    @Test
    fun clickableThingsAreAtLeast48Dp() {
        assertTrue("run from the app module: ${ui.absolutePath}", ui.isDirectory)
        val files = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val tokens = tokens(files)
        val small = files.flatMap { f -> smallTargets(f.readText(), f, tokens).map { "ui/${f.relativeTo(ui).invariantSeparatorsPath}:$it" } }
        assertTrue("Touch targets under 48 dp (design 8); add minimumInteractiveComponentSize() or size the target, not the art:\n" + small.joinToString("\n"), small.isEmpty())
    }

    @Test
    fun theScannerSeesASmallTarget() {
        val files = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val tokens = tokens(files)
        val file = File(ui, "editor/MarkupTool.kt")
        // The markup colour dots before the fix: a 40 dp selectable box.
        val before = """
            Box(
                Modifier
                    .size(EditorMetrics.colourDot + EditorMetrics.colourRing * 4)
                    .selectable(selected = on, onClick = {})
            )
        """.trimIndent()
        assertEquals(1, smallTargets(before, file, tokens).size)
        assertTrue(smallTargets(before.replace(".selectable", ".minimumInteractiveComponentSize().selectable"), file, tokens).isEmpty())
        assertTrue(smallTargets("Modifier.size(Spacing.touchTarget).clickable {}", file, tokens).isEmpty())
        assertEquals(1, smallTargets("Modifier.clip(CircleShape).clickable {}.size(24.dp)", file, tokens).size)
        // A size it cannot work out is not judged.
        assertTrue(smallTargets("Modifier.size(unknown).clickable {}", file, tokens).isEmpty())
    }

    /** `a + b * c` over plain numbers, with brackets. */
    private class Arithmetic(private val t: List<String>) {
        private var i = 0

        fun value(): Double? = runCatching { sum().takeIf { i == t.size } }.getOrNull()

        private fun sum(): Double {
            var v = product()
            while (i < t.size && (t[i] == "+" || t[i] == "-")) v = if (t[i++] == "+") v + product() else v - product()
            return v
        }

        private fun product(): Double {
            var v = atom()
            while (i < t.size && (t[i] == "*" || t[i] == "/")) v = if (t[i++] == "*") v * atom() else v / atom()
            return v
        }

        private fun atom(): Double {
            if (t[i] == "(") {
                i++
                val v = sum()
                i++
                return v
            }
            return t[i++].toDouble()
        }
    }

    private companion object {
        const val TARGET_DP = 48.0
        const val MAX_DEPTH = 8
        val OPERATORS = setOf("+", "-", "*", "/", "(", ")")
    }
}
