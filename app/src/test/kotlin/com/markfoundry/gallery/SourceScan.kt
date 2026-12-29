package com.markfoundry.gallery

import java.io.File

/**
 * Reads the app's own Kotlin sources for guard tests (a rule no type can enforce, such as "no screen asks for a picture
 * without the private-folder rule"). Run from the app module, as Gradle does.
 */
object SourceScan {
    val main = File("src/main/kotlin/com/markfoundry/gallery")

    /** The cloud package's core module, built in place until the package has a repository of its own. It ships inside the app. */
    val packageModule = File("../cloudcore")

    /** Its main sources. They keep the app's packages, so a path under this root reads as one under [main]. */
    val packageMain = File(packageModule, "src/main/kotlin/com/markfoundry/gallery")

    /** [main] and [packageMain]. Each must exist: a guard whose root went missing would pass on nothing. */
    fun mainRoots(): List<File> = listOf(main, packageMain).onEach { check(it.isDirectory) { "run from the app module: ${it.absolutePath}" } }

    /** Every main source file, the app's and the package's, with its path under the package, `/` separated. */
    fun files(): List<Pair<String, File>> {
        val all = mainRoots().flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.map { it.relativeTo(root).invariantSeparatorsPath to it }.toList()
        }
        // A lookup by path takes the first match, so one path in both roots would hide a file.
        check(all.map { it.first }.toSet().size == all.size) { "a path is in the app and in the package: ${all.groupBy { it.first }.filterValues { it.size > 1 }.keys}" }
        return all.sortedBy { it.first }
    }

    /** The text with `//` comments and the contents of string literals' quotes left alone: only the comment tails go. */
    fun code(file: File): String = file.readLines().joinToString("\n") { line ->
        if (line.trimStart().startsWith("*") || line.trimStart().startsWith("/*")) "" else line.substringBefore("//")
    }

    /** Index of the bracket that closes the one at [open] (a `(`, `{` or `[`), or -1. */
    fun close(text: String, open: Int): Int {
        val pair = mapOf('(' to ')', '{' to '}', '[' to ']')
        val start = text[open]
        val end = pair.getValue(start)
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == start) depth++
            if (text[i] == end && --depth == 0) return i
        }
        return -1
    }

    /** The top-level arguments of the call whose `(` is at [open]. */
    fun args(text: String, open: Int): List<String> {
        val end = close(text, open)
        if (end < 0) return emptyList()
        val out = ArrayList<String>()
        var depth = 0
        var from = open + 1
        for (i in open + 1 until end) {
            when (text[i]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> depth--
                ',' -> if (depth == 0) {
                    out += text.substring(from, i).trim()
                    from = i + 1
                }
            }
        }
        val last = text.substring(from, end).trim()
        if (last.isNotEmpty()) out += last
        return out
    }

    /** Every call of [name] (text just before its `(`) with its top-level arguments and line number. */
    fun calls(text: String, name: String): List<Pair<Int, List<String>>> {
        val out = ArrayList<Pair<Int, List<String>>>()
        var at = text.indexOf("$name(")
        while (at >= 0) {
            out += (text.substring(0, at).count { it == '\n' } + 1) to args(text, at + name.length)
            at = text.indexOf("$name(", at + 1)
        }
        return out
    }

    /** The key list and the body of every `remember(keys) { body }` and `remember { body }` in [text]. */
    fun remembers(text: String): List<Triple<Int, List<String>, String>> {
        val out = ArrayList<Triple<Int, List<String>, String>>()
        val re = Regex("""(?<![\w.])remember\w*(?=\s*[({])""")
        for (m in re.findAll(text)) {
            var i = m.range.last + 1
            while (text[i].isWhitespace()) i++
            var keys = emptyList<String>()
            if (text[i] == '(') {
                keys = args(text, i)
                i = close(text, i) + 1
                while (i < text.length && text[i].isWhitespace()) i++
            }
            if (i >= text.length || text[i] != '{') continue
            val end = close(text, i)
            if (end < 0) continue
            out += Triple(text.substring(0, m.range.first).count { it == '\n' } + 1, keys, text.substring(i + 1, end))
        }
        return out
    }
}
