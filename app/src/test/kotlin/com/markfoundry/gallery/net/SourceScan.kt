package com.markfoundry.gallery.net

import java.io.File

/**
 * Reads Kotlin and Java source the way a reviewer would for the network guards: comments gone, string contents kept (a
 * `//` inside a string is not a comment, and what follows it is code). Line breaks are kept so line numbers stay right.
 */
internal object SourceScan {
    /** [source] without `//` and block comments (nested block comments too, as Kotlin has them). */
    fun withoutComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                source.startsWith("\"\"\"", i) -> {
                    val end = source.indexOf("\"\"\"", i + 3).let { if (it < 0) n else it + 3 }
                    out.append(source, i, end)
                    i = end
                }
                c == '"' -> {
                    var j = i + 1
                    while (j < n && source[j] != '"' && source[j] != '\n') j += if (source[j] == '\\') 2 else 1
                    val end = minOf(n, j + 1)
                    out.append(source, i, end)
                    i = end
                }
                c == '\'' && i + 2 < n && (source[i + 2] == '\'' || (source[i + 1] == '\\' && source.indexOf('\'', i + 3) in i + 3..i + 8)) -> {
                    val end = source.indexOf('\'', i + 2) + 1
                    out.append(source, i, end)
                    i = end
                }
                c == '/' && next == '/' -> {
                    while (i < n && source[i] != '\n') i++
                }
                c == '/' && next == '*' -> {
                    var depth = 1
                    i += 2
                    while (i < n && depth > 0) {
                        when {
                            source.startsWith("/*", i) -> {
                                depth++
                                i += 2
                            }
                            source.startsWith("*/", i) -> {
                                depth--
                                i += 2
                            }
                            else -> {
                                if (source[i] == '\n') out.append('\n')
                                i++
                            }
                        }
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    /** The code lines of [source]: (line number, text), comments gone, blank lines dropped. */
    fun codeLines(source: String): List<Pair<Int, String>> =
        withoutComments(source).lines().withIndex().filter { it.value.isNotBlank() }.map { (i, l) -> i + 1 to l }

    /** Every `.kt`, `.java` and `.kts` file under [root], by path relative to [root]. */
    fun sources(root: File): List<Pair<String, File>> = root.walkTopDown()
        .filter { it.isFile && it.extension in setOf("kt", "java", "kts") }
        .map { it.relativeTo(root).invariantSeparatorsPath to it }.sortedBy { it.first }.toList()
}
