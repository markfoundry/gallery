package com.markfoundry.gallery.net

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The privacy promise in code: Photos has the internet permission only to download model files, and every connection is
 * opened in one place, `net/`. This scans every main source file outside `net/` and fails when it names a class that opens
 * a connection (`java.net.URL`, `HttpURLConnection`, `HttpsURLConnection`, `okhttp`, any `Socket`, `WebView`...), and when
 * it holds a web address that is not on the one list. [allowed] names the few exceptions with a reason, reviewed like the
 * Dot kit guard's list; an entry that no longer matches anything fails too, so the list cannot go stale.
 */
class NetworkOnlyInNetTest {
    private val main = File("src/main/kotlin/com/markfoundry/gallery")
    private val debug = File("src/debug/kotlin/com/markfoundry/gallery")
    private val net = "net/"

    /** Class and package names that open or enable a connection. Matched as plain text, case-sensitive, comments ignored. */
    private val forbidden = listOf(
        "java.net.URL", "HttpURLConnection", "HttpsURLConnection", "URLConnection", "okhttp", "Socket", "WebView", "android.webkit",
        "InetAddress", "java.net.http", "android.net.http", "HttpClient", "HttpDataSource", "CronetEngine", "DownloadManager",
    )

    /** file (relative to the package root) to the names it may use, with the reason. */
    private val allowed: Map<String, Map<String, String>> = emptyMap()

    /** Web addresses that are not connections: identifiers inside file formats. */
    private val addressAllowed = listOf(
        "http://ns.adobe.com/" to "XMP namespace identifiers, read out of photo files",
        "http://ns\\.adobe\\.com/" to "the same identifiers inside a regular expression",
        "https://git-lfs" to "the text a Git LFS pointer file starts with, checked in a model file",
    )

    /** Files that may hold a web address of a model host: the catalogue, and nothing else. */
    private val catalogue = "ml/ModelCatalog.kt"

    private val address = Regex("""https?://[^\s"')]+""")

    private fun code(source: String): List<Pair<Int, String>> = source.lines().withIndex().mapNotNull { (i, raw) ->
        val line = raw.trim()
        if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) null else (i + 1) to raw.substringBefore(" // ")
    }

    internal fun violations(source: String): Set<String> =
        code(source).flatMap { (_, line) -> forbidden.filter { it in line } }.toSet()

    private fun sources(root: File) = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .map { it.relativeTo(root).invariantSeparatorsPath to it }.toList()

    @Test
    fun noClassThatOpensAConnectionIsUsedOutsideTheGateway() {
        assertTrue("run from the app module: ${main.absolutePath}", main.isDirectory)
        val used = sources(main).filterNot { (rel, _) -> rel.startsWith(net) }
            .associate { (rel, f) -> rel to violations(f.readText()) }
            .filterValues { it.isNotEmpty() }
        val bad = used.flatMap { (file, names) -> names.filter { allowed[file]?.containsKey(it) != true }.map { "$file: $it" } }
        assertTrue("Network classes belong in net/ only (or allow-list them here with a reason):\n" + bad.sorted().joinToString("\n"), bad.isEmpty())
        val stale = allowed.flatMap { (file, names) -> names.keys.filter { used[file]?.contains(it) != true }.map { "$file: $it" } }
        assertTrue("Allow-list entries that match nothing any more:\n" + stale.sorted().joinToString("\n"), stale.isEmpty())
    }

    @Test
    fun theDebugSourcesFollowTheSameRule() {
        val bad = sources(debug).filter { (_, f) -> violations(f.readText()).isNotEmpty() }.map { it.first }
        assertTrue("Debug code opens connections through net/ too: $bad", bad.isEmpty())
    }

    @Test
    fun onlyTheTransportOpensAConnectionInsideTheGateway() {
        val opening = sources(File(main, "net")).filter { (_, f) -> code(f.readText()).any { (_, l) -> "openConnection" in l || "HttpURLConnection" in l || "HttpsURLConnection" in l } }.map { it.first }
        assertEquals(listOf("JdkTransport.kt"), opening)
    }

    @Test
    fun theTestOnlyHooksAreNotUsedByTheApp() {
        // HostPolicy.forTests and JdkTransport(allowCleartext) exist for the unit tests and the debug harness: the app itself
        // builds HostPolicy.production() and JdkTransport(), which cannot reach a plain-http or unlisted address.
        val own = setOf("net/HostPolicy.kt", "net/JdkTransport.kt")
        val bad = sources(main).filterNot { it.first in own }
            .filter { (_, f) -> code(f.readText()).any { (_, l) -> "forTests(" in l || "allowCleartext" in l } }.map { it.first }
        assertTrue("These use a test-only network hook: $bad", bad.isEmpty())
    }

    @Test
    fun theAppBuildsOneGatewayWithTheProductionRules() {
        // The one place a gateway exists in the app: the host list of the catalogue, https only, nothing else.
        val made = sources(main).filterNot { it.first.startsWith(net) }
            .flatMap { (rel, f) -> code(f.readText()).filter { (_, l) -> "ModelGateway(" in l && "class ModelGateway" !in l }.map { (_, l) -> rel to l } }
        assertEquals(listOf("ml/ModelRuntime.kt"), made.map { it.first })
        assertTrue(made.single().second, "HostPolicy.production()" in made.single().second && "JdkTransport()" in made.single().second)
    }

    @Test
    fun theGatewayHasNoAndroidInIt() {
        val bad = sources(File(main, "net")).filter { (_, f) -> f.readLines().any { it.trim().startsWith("import android.") || it.trim().startsWith("import androidx.") } }.map { it.first }
        assertTrue("net/ is plain Kotlin so its rules are unit tested: $bad", bad.isEmpty())
    }

    @Test
    fun webAddressesAreOnlyInTheCatalogueAndTheGateway() {
        val found = sources(main).filterNot { (rel, _) -> rel.startsWith(net) || rel == catalogue }.flatMap { (rel, f) ->
            code(f.readText()).flatMap { (n, line) ->
                address.findAll(line).map { it.value }.filter { a -> addressAllowed.none { (prefix, _) -> a.startsWith(prefix) } }.map { "$rel:$n: $it" }.toList()
            }
        }
        assertTrue("A web address outside the catalogue (docs/models.md says where model files come from):\n" + found.joinToString("\n"), found.isEmpty())
        // Every exception still matches something, so the list stays honest.
        val all = sources(main).filterNot { (rel, _) -> rel.startsWith(net) }.joinToString("\n") { it.second.readText() }
        for ((prefix, _) in addressAllowed) assertTrue("$prefix is in no file any more", prefix in all)
    }

    @Test
    fun noNetworkLibraryIsDeclaredOrShipped() {
        val gradle = File("build.gradle.kts").readText().lines().filter { it.trim().startsWith("implementation") }.joinToString("\n")
        val shipped = javaClass.classLoader!!.getResource("shipped-dependency-groups.txt")!!.readText().lines().filterNot { it.startsWith("#") }
        val networking = listOf("okhttp", "retrofit", "ktor", "cronet", "volley", "coil-network", "apache.http", "gms", "firebase", "sentry", "crashlytics", "analytics")
        val bad = networking.filter { n -> n in gradle.lowercase() || shipped.any { n in it.lowercase() } }
        assertTrue("A networking, analytics or crash library is not allowed: $bad", bad.isEmpty())
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val source = """
            import java.net.URL
            import okhttp3.OkHttpClient
            val c = (u.openConnection() as HttpsURLConnection)
            val s = java.net.Socket()
            // WebView in a comment
            * Socket in a KDoc line
            val ok = android.net.Uri.parse("content://x")
        """.trimIndent()
        assertEquals(setOf("java.net.URL", "okhttp", "HttpClient", "HttpsURLConnection", "URLConnection", "Socket"), violations(source))
        assertEquals(emptySet<String>(), violations("val x = SizeFormat.bytes(1)\n// java.net.URL\n/* Socket */"))
    }
}
