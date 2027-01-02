package com.markfoundry.gallery

import java.io.File

/**
 * Reads the app's own Kotlin sources for guard tests (a rule no type can enforce, such as "no screen asks for a picture
 * without the private-folder rule"), and the cloud package's where a rule holds for it too. Run from the app module, as Gradle does.
 */
object SourceScan {
    val main = File("src/main/kotlin/com/markfoundry/gallery")

    /**
     * The cloud package's modules (its own Gradle build in `sealed-bucket/kotlin`, which this build includes): the core, the JDK transport and
     * the bridge to the Rust format layer. Their folders mirror the app's under the package's own namespace ([PACKAGE_ROOT]), so a path under [main] is the same
     * path under their root. They ship inside the app.
     * The bridge's generated bindings (`src/generated`) are the generator's text and no scan of the sources reads them but the bridge's own guard.
     */
    val packageModules = listOf(File("../sealed-bucket/kotlin/core"), File("../sealed-bucket/kotlin/transport-jdk"), File("../sealed-bucket/kotlin/rust-bridge"))

    /** The package's namespace folder (`com.markfoundry.sealedbucket`) under a module's `kotlin` folder; the app's is `com/markfoundry/gallery`. */
    const val PACKAGE_ROOT = "kotlin/com/markfoundry/sealedbucket"

    /** The modules that have test fixtures (the bridge has none). */
    val withFixtures: List<File> = packageModules.filter { it.name != "rust-bridge" }

    /** [roots] after checking each one is there: a module that moves fails the scans that read it, instead of dropping out of them. */
    fun present(roots: List<File>): List<File> = roots.onEach { check(it.isDirectory) { "a scanned root is missing: ${it.absolutePath}" } }

    /** The `src` folders of the app and of the package's modules. */
    fun modules(): List<File> = present(listOf(File("src")) + packageModules.map { File(it, "src") })

    /** One source set's folder ([set]: `main`, `test`) in the app and in each package module. */
    fun sourceSets(set: String): List<File> = present(listOf(File("src/$set")) + packageModules.map { File(it, "src/$set") })

    /** [main] and the package root ([PACKAGE_ROOT]) of each package module's main source set. */
    fun mainRoots(): List<File> = present(listOf(main) + packageModules.map { File(it, "src/main/$PACKAGE_ROOT") })

    /**
     * Every main source file, the app's and the package's, with its path under the package, `/` separated: a guard over the app's code
     * keeps reading a file that moved to the package. A lookup by path takes the first match, so a path in two modules fails here.
     */
    fun files(): List<Pair<String, File>> = mainRoots().flatMap { root ->
        kotlinUnder(root).also { check(it.isNotEmpty()) { "no source under ${root.absolutePath}" } }
    }.sortedBy { it.first }.also { all ->
        val twice = all.groupBy { it.first }.filterValues { it.size > 1 }.keys
        check(twice.isEmpty()) { "the same path in two modules: $twice" }
    }

    /**
     * The Kotlin engine the Rust one is held against (the core's test fixtures, docs/RUST_WIRING.md section 4), by its path under the package: for a guard
     * over the oracle's own text. It is on the classpath of the tests and of a debug build, never of a release.
     */
    fun oracle(path: String): File = File(present(listOf(File("../sealed-bucket/kotlin/core/src/testFixtures/$PACKAGE_ROOT"))).single(), path).also { check(it.isFile) { "no such file of the oracle: $path" } }

    /** The app's own main sources only, for a rule about what the app builds (the package builds its own parts its own way). */
    fun appFiles(): List<Pair<String, File>> {
        check(main.isDirectory) { "run from the app module: ${main.absolutePath}" }
        return kotlinUnder(main)
    }

    private fun kotlinUnder(root: File): List<Pair<String, File>> = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .map { it.relativeTo(root).invariantSeparatorsPath to it }.sortedBy { it.first }.toList()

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
