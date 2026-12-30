package com.markfoundry.sealedbucket

import java.io.File

/**
 * Reads the package's own files for its guards (no app file, no app helper: the package keeps these rules when it is a repository of
 * its own). Run from `kotlin/core/`, as Gradle does; the second module is its sibling folder. Every root must exist, so a module that
 * moves fails the scans instead of dropping out of them.
 */
internal object PackageSource {
    /** The package's modules: this one, the JDK transport and the bridge to the Rust format layer. */
    val modules = listOf(File("."), File("../transport-jdk"), File("../rust-bridge"))

    /** The bridge has no test fixtures (nothing of its tests is meant for a host's debug build): the one source set a module may lack. */
    private val withoutFixtures = setOf("rust-bridge")

    /** What the bridge's generator wrote: its own text (dashes, US spellings), never edited by hand, so no rule of ours is held over it. */
    private fun isGenerated(dir: File) = dir.name == "generated" && dir.parentFile?.name == "src"

    /** The vectors both modules' tests read: the format's examples and their README, part of the package. */
    val vectors = File("../../vectors")

    /**
     * The package's pages: what a host may call (`PACKAGE_API.md`, made from these sources by `tools/package-api`) and the specs in `spec/`
     * (the format, share links, skipping copies, deleting).
     */
    val apiPage = File("../../PACKAGE_API.md")
    val pages = listOf(apiPage) +
        listOf("FORMAT.md", "WEB_SHARING.md", "DEDUP.md", "CLOUD_DELETE.md").map { File("../../spec/$it") }

    fun present(roots: List<File>): List<File> = roots.onEach { check(it.isDirectory) { "a scanned root is missing: ${it.canonicalPath}" } }

    /** The Kotlin package root of [set] (`main`, `testFixtures`) in each module. */
    fun codeRoots(vararg sets: String): List<File> =
        present(modules.flatMap { m -> sets.filterNot { it == "testFixtures" && m.canonicalFile.name in withoutFixtures }.map { File(m, "src/$it/kotlin/com/markfoundry/sealedbucket") } })

    /** Every `.kt` file under [roots]: (module folder name + path under its root, file). */
    fun kotlin(roots: List<File>): List<Pair<String, File>> = roots.flatMap { root ->
        val module = root.canonicalFile.path.substringBefore("${File.separator}src${File.separator}").substringAfterLast(File.separator)
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.map { "$module/" + it.relativeTo(root).invariantSeparatorsPath to it }.toList()
    }.sortedBy { it.first }

    private val skipDirs = setOf("build", ".gradle", ".build", "tmp")

    /** Every text file of the package's modules (sources of every set, build files, docs), of the vectors, and its pages. */
    fun textFiles(): List<File> = present(modules + vectors).flatMap { root ->
        root.walkTopDown().onEnter { it.name !in skipDirs && !isGenerated(it) }
            .filter { it.isFile && it.extension in setOf("kt", "kts", "java", "md", "txt", "json", "properties", "pro", "xml") }.toList()
    }.plus(pages.onEach { check(it.isFile) { "a scanned page is missing: ${it.canonicalPath}" } }).distinctBy { it.canonicalPath }

    /** [source] without `//` and block comments (nested ones too, as Kotlin has them); string contents and line breaks are kept. */
    fun withoutComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            when {
                source.startsWith("\"\"\"", i) || source[i] == '"' || source[i] == '\'' && charEnd(source, i) > i -> {
                    val end = if (source[i] == '\'') charEnd(source, i) else stringEnd(source, i)
                    out.append(source, i, end)
                    i = end
                }
                source.startsWith("//", i) -> while (i < n && source[i] != '\n') i++
                source.startsWith("/*", i) -> {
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
                else -> out.append(source[i++])
            }
        }
        return out.toString()
    }

    /**
     * The top-level arguments of the call whose `(` is at [open], as Kotlin reads them: a comma or a bracket inside a string, a string
     * template or a char is not one (a message `"read: failed, ${e.message}"` is one argument, all of it). Empty when it is not closed.
     */
    fun args(text: String, open: Int): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var from = open + 1
        var i = open
        while (i < text.length) {
            val c = text[i]
            if (c == '"' || c == '\'' && charEnd(text, i) > i) {
                i = if (c == '"') stringEnd(text, i) else charEnd(text, i)
                continue
            }
            when (c) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (--depth == 0) return (out + text.substring(from, i).trim()).filter { it.isNotEmpty() }
                ',' -> if (depth == 1) {
                    out += text.substring(from, i).trim()
                    from = i + 1
                }
            }
            i++
        }
        return emptyList()
    }

    /** Just past the string that opens at [start] (`"` or `"""`), templates and their own strings included. */
    fun stringEnd(text: String, start: Int): Int {
        val raw = text.startsWith("\"\"\"", start)
        var i = start + if (raw) 3 else 1
        while (i < text.length) {
            when {
                raw && text.startsWith("\"\"\"", i) -> {
                    var j = i + 3
                    while (j < text.length && text[j] == '"') j++
                    return j
                }
                !raw && text[i] == '\\' -> i += 2
                !raw && (text[i] == '"' || text[i] == '\n') -> return i + 1
                text.startsWith("\${", i) -> i = templateEnd(text, i + 2)
                else -> i++
            }
        }
        return text.length
    }

    private fun templateEnd(text: String, start: Int): Int {
        var depth = 1
        var i = start
        while (i < text.length) {
            when (text[i]) {
                '"' -> {
                    i = stringEnd(text, i)
                    continue
                }
                '{' -> depth++
                '}' -> if (--depth == 0) return i + 1
            }
            i++
        }
        return text.length
    }

    /** Just past the char literal at [start] (`'x'`, `'\n'`, `'\u0000'`), or [start] when there is none. */
    private fun charEnd(text: String, start: Int): Int = when {
        start + 2 < text.length && text[start + 1] != '\\' && text[start + 2] == '\'' -> start + 3
        start + 3 < text.length && text[start + 1] == '\\' -> text.indexOf('\'', start + 3).let { if (it in start + 3..start + 8) it + 1 else start }
        else -> start
    }
}
