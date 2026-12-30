package com.markfoundry.sealedbucket.net

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The package's half of the network promise, kept by this module itself (no app file is read): only `net/JdkTransport.kt` opens a
 * connection; network classes are named only in `net/`, in the main code and in the test fixtures; the test-only hooks (plain http to a
 * local server) are found by their [TestOnlyNetworkHook] marker, stay `internal`, are used by no other main file, and among the fixtures
 * only `LoopbackNet` reaches them, which is what a host's tests and debug harness call; the main code names no fixture; and no source
 * of the module sits where these scans do not look. The core's own rule is `NoNetworkInCoreTest` in `:cloudcore`; the app keeps its
 * copy of all of this (`NetworkOnlyInNetTest`) until the package has a repository of its own.
 */
class JdkNetworkGuardTest {
    private val main = File("src/main/kotlin/com/markfoundry/sealedbucket")
    private val fixtures = File("src/testFixtures/kotlin/com/markfoundry/sealedbucket")

    /** The names `NoNetworkInCoreTest` and the app's `NetworkOnlyInNetTest` forbid outside `net/`, in their order. */
    private val forbidden = listOf(
        "java.net.", "javax.net", "URLConnection", "okhttp", "Socket", "WebView", "android.webkit", "InetAddress", "android.net.http",
        "HttpClient", "HttpDataSource", "UdpDataSource", "DefaultDataSource", "CronetEngine", "DownloadManager", "openConnection",
        "openStream", "toURL", "URL(", "URI(", "MediaPlayer", "NetworkRequest", "ConnectivityManager",
    )

    private val openers = listOf("openConnection", "openStream", "HttpURLConnection", "HttpsURLConnection", "HttpClient", "Socket(")

    private val kinds = setOf("kt", "java", "kts")

    /** Every source under [root] by its path there; the root must exist. */
    private fun sources(root: File): List<Pair<String, File>> {
        assertTrue("a scanned root is missing: ${root.absolutePath}", root.isDirectory)
        return root.walkTopDown().filter { it.isFile && it.extension in kinds }.map { it.relativeTo(root).invariantSeparatorsPath to it }.sortedBy { it.first }.toList()
    }

    private fun code(f: File): String = withoutComments(f.readText())

    internal fun names(text: String, list: List<String>): Set<String> = list.filter { it in text }.toSet()

    @Test
    fun onlyTheTransportOpensAConnection() {
        val opening = sources(main).filter { (_, f) -> names(code(f), openers).isNotEmpty() }.map { it.first }
        assertEquals("only the JDK transport opens a connection", listOf("net/JdkTransport.kt"), opening)
    }

    @Test
    fun networkClassesAreNamedOnlyInNet() {
        // Main and fixtures alike: the rig, the kits and the fake bucket's helpers reach the fake servers through net/ (LoopbackNet, FakeS3Server, ...).
        val bad = listOf(main, fixtures).flatMap { root ->
            sources(root).filterNot { it.first.startsWith("net/") }.flatMap { (rel, f) -> names(code(f), forbidden).map { "${root.path}/$rel: $it" } }
        }
        assertEquals("network classes belong in net/ only:", emptyList<String>(), bad)
        // The rule reads files outside net/ (the fixtures' rig and kits), so it is not vacuous.
        assertTrue(sources(fixtures).any { it.first == "backup/cloud/CloudRig.kt" })
    }

    /** A declaration marked [TestOnlyNetworkHook]: its file, whether it is `internal`, and the names a use of it shows. */
    private data class Hook(val file: String, val internal: Boolean, val names: Set<String>)

    private fun hooks(): List<Hook> = sources(main).flatMap { (rel, f) ->
        val text = code(f)
        Regex("""@TestOnlyNetworkHook\s+((?:internal\s+|public\s+|private\s+)*)(fun|constructor)\s*([A-Za-z0-9_]*)\s*\(([^)]*)\)""").findAll(text).map { m ->
            val params = m.groupValues[4].split(',').mapNotNull { Regex("""(?:val|var)?\s*(\w+)\s*:""").find(it)?.groupValues?.get(1) }
            val names = if (m.groupValues[2] == "fun") {
                setOf(m.groupValues[3] + "(")
            } else {
                params.toSet() + setOfNotNull(Regex("""class\s+(\w+)\s*@TestOnlyNetworkHook""").find(text)?.groupValues?.get(1)?.let { "$it(" })
            }
            Hook(rel, "internal" in m.groupValues[1], names)
        }.toList()
    }

    /** A call of [name] with an argument (`forLocalTests(x`, `JdkTransport(true`), or a named argument (`allowCleartext =`). */
    internal fun usesHook(text: String, name: String): Boolean =
        if (name.endsWith("(")) Regex("""\b${Regex.escape(name)}\s*[^)\s]""").containsMatchIn(text) else Regex("""\b${Regex.escape(name)}\s*=""").containsMatchIn(text)

    private fun using(root: File, found: List<Hook>): List<String> = sources(root).filter { (rel, f) ->
        found.any { h -> h.file != rel && h.names.any { usesHook(code(f), it) } }
    }.map { it.first }

    @Test
    fun theTestOnlyHooksStayInternalAndOnlyLoopbackNetReachesThem() {
        val found = hooks()
        assertEquals("the transport's three hooks are found by their marker", setOf("net/BucketPolicy.kt", "net/JdkTransport.kt", "net/SharePolicy.kt"), found.map { it.file }.toSet())
        assertEquals("cleartext stays out of the package's public API", emptyList<String>(), found.filterNot { it.internal }.map { it.file })
        assertEquals("no main file uses a test-only hook", emptyList<String>(), using(main, found))
        assertEquals("among the fixtures only LoopbackNet reaches the hooks", listOf("net/LoopbackNet.kt"), using(fixtures, found))
    }

    @Test
    fun theMainCodeNamesNoFixture() {
        // The fixtures' own top-level names (a new fixture is covered too): a host's release build has the main code and never the fixtures.
        val names = sources(fixtures).flatMap { (_, f) ->
            Regex("""^(?:(?:data|sealed|abstract|open|internal)\s+)*(?:object|class|interface|fun|val)\s+(\w+)""", RegexOption.MULTILINE).findAll(code(f)).map { it.groupValues[1] }.toList()
        }.toSet()
        assertTrue(names.toString(), names.containsAll(setOf("LoopbackNet", "FakeS3Server", "FakeShareService", "PlainGet", "CloudRig")))
        val bad = sources(main).flatMap { (rel, f) -> names.filter { Regex("""\b$it\b""").containsMatchIn(code(f)) }.map { "$rel: $it" } }
        assertEquals("main code names a test fixture:", emptyList<String>(), bad)
    }

    @Test
    fun theModuleHasNoSourceTheScansDoNotRead() {
        // A source anywhere else in the module, or a new source set, would be read by none of these rules.
        val read = listOf(main, File("src/test"), fixtures).map { it.canonicalPath + File.separator }
        val outside = File("src").walkTopDown().filter { it.isFile && it.extension in kinds }.filterNot { f -> read.any { f.canonicalPath.startsWith(it) } }.map { it.path }.toList()
        assertEquals("sources of :cloudcore-jdk that no guard reads", emptyList<String>(), outside)
        assertTrue(sources(main).map { it.first }.containsAll(listOf("net/JdkTransport.kt", "net/BucketGateway.kt", "net/ShareGateway.kt", "net/TestOnlyNetworkHook.kt")))
    }

    @Test
    fun theScannerSeesWhatItShould() {
        assertEquals(setOf("java.net.", "openConnection"), names(withoutComments("val c = java.net.URL(x).openConnection() // Socket"), listOf("java.net.", "openConnection", "Socket")))
        assertEquals(emptySet<String>(), names(withoutComments("/* outer /* nested Socket */ URL( */ val ok = \"content://x\" // okhttp"), forbidden))
        assertTrue("URL(" in names(withoutComments("val s = \"a // b\"; URL(s)"), forbidden))
        assertTrue(usesHook("val p = BucketPolicy.forLocalTests(h, b, 1)", "forLocalTests(") && usesHook("JdkTransport(allowCleartext = true)", "allowCleartext"))
        assertTrue(!usesHook("val t = JdkTransport()", "JdkTransport(") && usesHook("val t = JdkTransport(true)", "JdkTransport("))
    }

    /** [source] without `//` and block comments (nested ones too, as Kotlin has them); string contents and line breaks are kept. */
    private fun withoutComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            when {
                source.startsWith("\"\"\"", i) -> {
                    val end = source.indexOf("\"\"\"", i + 3).let { if (it < 0) n else it + 3 }
                    out.append(source, i, end)
                    i = end
                }
                source[i] == '"' -> {
                    var j = i + 1
                    while (j < n && source[j] != '"' && source[j] != '\n') j += if (source[j] == '\\') 2 else 1
                    val end = minOf(n, j + 1)
                    out.append(source, i, end)
                    i = end
                }
                source[i] == '\'' && charEnd(source, i) > i -> {
                    val end = charEnd(source, i)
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

    /** Just past the char literal at [start] (`'x'`, `'\n'`, `'\''`), or [start] when there is none. */
    private fun charEnd(text: String, start: Int): Int = when {
        start + 2 < text.length && text[start + 1] != '\\' && text[start + 2] == '\'' -> start + 3
        start + 3 < text.length && text[start + 1] == '\\' -> text.indexOf('\'', start + 3).let { if (it in start + 3..start + 8) it + 1 else start }
        else -> start
    }
}
