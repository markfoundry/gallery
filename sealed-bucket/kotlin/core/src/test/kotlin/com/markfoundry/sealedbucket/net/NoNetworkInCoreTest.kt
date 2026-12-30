package com.markfoundry.sealedbucket.net

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The package's half of the network promise: the core builds and signs requests and the host sends them, so no code of this module opens
 * a connection (only `:transport-jdk` may). This scans every Kotlin, Java and script file of the module outside its own tests (the test
 * fixtures included: they ship in debug builds of a host app), with comments removed and strings kept, for the names the app's
 * `NetworkOnlyInNetTest` forbids outside the app's `net/`. [allowed] names the exceptions with a reason; an entry that no longer matches
 * anything fails too, so the list cannot go stale.
 */
class NoNetworkInCoreTest {
    /** What is scanned. Each root must exist, and no source file of the module may sit outside them (its tests excepted). */
    private val roots = listOf(File("src/main/kotlin/com/markfoundry/sealedbucket"), File("src/testFixtures/kotlin/com/markfoundry/sealedbucket"))

    /** The names of `NetworkOnlyInNetTest`, in its order, so both guards forbid the same things. */
    private val forbidden = listOf(
        "java.net.", "javax.net", "URLConnection", "okhttp", "Socket", "WebView", "android.webkit", "InetAddress", "android.net.http",
        "HttpClient", "HttpDataSource", "UdpDataSource", "DefaultDataSource", "CronetEngine", "DownloadManager", "openConnection",
        "openStream", "toURL", "URL(", "URI(", "MediaPlayer", "NetworkRequest", "ConnectivityManager",
    )

    /** file (relative to its root) to the names it may use, with the reason. */
    private val allowed: Map<String, Map<String, String>> = mapOf(
        "net/ShareAddress.kt" to mapOf(
            "java.net." to "java.net.URI and URISyntaxException only parse a link or an object address as text; toURL, openStream and openConnection stay forbidden",
            "URI(" to "the same parse: a URI is never turned into a connection here",
        ),
    )

    private val kinds = setOf("kt", "java", "kts")

    private fun sources(): List<Pair<String, File>> = roots.flatMap { root ->
        assertTrue("a scanned root is missing: ${root.absolutePath}", root.isDirectory)
        root.walkTopDown().filter { it.isFile && it.extension in kinds }.map { it.relativeTo(root).invariantSeparatorsPath to it }.toList()
    }.sortedBy { it.first }

    internal fun violations(source: String): Set<String> = withoutComments(source).let { code -> forbidden.filter { it in code }.toSet() }

    @Test
    fun noCodeOfTheCoreOpensAConnection() {
        val used = sources().associate { (rel, f) -> rel to violations(f.readText()) }.filterValues { it.isNotEmpty() }
        val bad = used.flatMap { (file, names) -> names.filter { allowed[file]?.containsKey(it) != true }.map { "$file: $it" } }
        assertTrue("The core opens no connection: only :transport-jdk may (or allow-list a name here with a reason):\n" + bad.sorted().joinToString("\n"), bad.isEmpty())
        val stale = allowed.flatMap { (file, names) -> names.keys.filter { used[file]?.contains(it) != true }.map { "$file: $it" } }
        assertTrue("Allow-list entries that match nothing any more:\n" + stale.sorted().joinToString("\n"), stale.isEmpty())
    }

    @Test
    fun theScanSeesEverySourceOfTheModule() {
        // An empty scan would pass for the wrong reason, and a source set the roots leave out would not be scanned at all.
        val seen = sources().map { it.first }
        assertTrue(seen.toString(), "net/SigV4.kt" in seen && "net/ShareAddress.kt" in seen && "backup/cloud/CoreKit.kt" in seen)
        assertEquals("one path in main and in the fixtures would hide one of them", seen.size, seen.toSet().size)
        val tests = File("src/test").canonicalFile
        val outside = File("src").walkTopDown().filter { it.isFile && it.extension in kinds }
            .filterNot { f -> f.canonicalPath.startsWith(tests.path + File.separator) || roots.any { f.canonicalPath.startsWith(it.canonicalPath + File.separator) } }
            .map { it.path }.toList()
        assertEquals("sources the scan does not read: add their folder to the roots", emptyList<String>(), outside)
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val bypasses = mapOf(
            "import java.net.*" to "java.net.",
            "val s = URL(x).openStream()" to "openStream",
            "val s = URI(x).toURL().openStream()" to "toURL",
            "val c = u.openConnection()" to "openConnection",
            "val s = java.net.Socket()" to "java.net.",
            "val c = okhttp3.OkHttpClient()" to "okhttp",
            "val h = java.net.http.HttpClient.newHttpClient()" to "HttpClient",
            // A "//" inside a string does not start a comment: what follows it is code.
            "val s = \"a // b\"; java.net.URL(s).openStream()" to "java.net.",
            "val s = \"https://x.example/a\"; URL(s)" to "URL(",
            "val c = '\"'; Socket()" to "Socket",
            "val r = \"\"\"x // y\"\"\"; URL(r)" to "URL(",
        )
        for ((source, name) in bypasses) assertTrue("$source -> $name, saw ${violations(source)}", name in violations(source))
        // Comments hide nothing real, and hide nothing that is code.
        assertEquals(emptySet<String>(), violations("// java.net.URL\n/* Socket */\n/**\n * Socket in a KDoc line\n */\nval x = 1 // okhttp"))
        assertEquals(emptySet<String>(), violations("/* outer /* nested Socket */ still comment URL( */\nval ok = \"content://x\""))
        assertTrue("URL(" in violations("/* c */ val u = URL(x)"))
    }

    /** [source] without `//` and block comments (nested ones too, as Kotlin has them); string contents and line breaks are kept. */
    private fun withoutComments(source: String): String {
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
}
