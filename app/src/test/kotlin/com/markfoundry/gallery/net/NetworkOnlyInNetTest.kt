package com.markfoundry.gallery.net

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The privacy promise in code: Photos has the internet permission only to download model files, and every connection is
 * opened in one place, `net/`, by one class: the JDK transport of the cloud package's `:transport-jdk`. This scans every Kotlin,
 * Java and script file of the app (main and debug, and the main sources of the cloud package's modules, which ship inside it)
 * outside `net/`, with comments removed and strings kept, and fails when one names anything that opens or enables a connection, when a
 * platform reader (`MediaPlayer`, `setDataSource`) is used without a reviewed reason, when a player is built with
 * ExoPlayer's default source (which speaks http, udp and rtmp), when a web address is outside the catalogue, when a
 * test-only hook or the transport's test fixtures are used by the app, and when the release classpath differs from the reviewed list
 * or holds a network library.
 * [allowed] names the few exceptions with a reason, reviewed like the Dot kit guard's list; an entry that no longer
 * matches anything fails too, so the list cannot go stale.
 */
class NetworkOnlyInNetTest {
    private val main = File("src/main/kotlin/com/markfoundry/gallery")
    private val mainJava = File("src/main/java")
    private val debug = File("src/debug/kotlin/com/markfoundry/gallery")
    private val net = "net/"

    /** The cloud package's JDK module: its `net/` is the only place a connection is opened. */
    private val jdk = com.markfoundry.gallery.SourceScan.packageModules.single { it.name == "transport-jdk" }
    private val jdkNet = File(jdk, "src/main/${com.markfoundry.gallery.SourceScan.PACKAGE_ROOT}/net").invariantSeparatorsPath

    /**
     * Names that open or enable a connection, matched as plain text (case-sensitive) in code outside `net/`: the whole
     * `java.net.` package (so `import java.net.*` and `java.net.URL(...)` both count), the stream and connection calls
     * of URL and URI, the platform's own downloaders and players, and the web libraries.
     */
    private val forbidden = listOf(
        "java.net.", "javax.net", "URLConnection", "okhttp", "Socket", "WebView", "android.webkit", "InetAddress", "android.net.http",
        "HttpClient", "HttpDataSource", "UdpDataSource", "DefaultDataSource", "CronetEngine", "DownloadManager", "openConnection",
        "openStream", "toURL", "URL(", "URI(", "MediaPlayer", "NetworkRequest", "ConnectivityManager",
    )

    /** file (relative to the package root) to the names it may use, with the reason. */
    private val allowed: Map<String, Map<String, String>> = mapOf(
        "domain/StatsSlice.kt" to mapOf("java.net." to "URLEncoder and URLDecoder only turn a folder name into a route argument and back; they open no connection"),
        "ui/models/DeviceConditions.kt" to mapOf("ConnectivityManager" to "only reads the capabilities of the active network (has internet, is validated, is not metered, is not roaming) and whether Data Saver restricts the app, to say whether the phone is on Wi-Fi, on mobile data, roaming or offline, for the helper lines of the first-run step, the wait lines of the status row and the backup that may use mobile data; it opens no connection and registers no callback"),
    )

    /** Calls that hand an address or a file to a platform reader which would fetch an http address on its own: only these files, each with its reason. */
    private val readers: Map<String, String> = mapOf(
        "ui/audio/AudioDetails.kt" to "guarded: only after LocalUris.isLocal",
        "data/Exif.kt" to "guarded: only after LocalUris.isLocal",
        "actions/OriginalWrites.kt" to "a file in the app's own cache, and a file descriptor of a local file",
        "actions/ShareOut.kt" to "a copy in the app's own cache",
        "vault/android/VaultImages.kt" to "a decrypting channel over the vault file",
        "ui/drives/DriveThumb.kt" to "guarded: only after LocalUris.isLocal (a drive tile's address is a content address from the file picker)",
    )

    /** Web addresses that are not connections: identifiers inside file formats. */
    private val addressAllowed = listOf(
        "http://ns.adobe.com/" to "XMP namespace identifiers, read out of photo files",
        "http://ns\\.adobe\\.com/" to "the same identifiers inside a regular expression",
        "https://git-lfs" to "the text a Git LFS pointer file starts with, checked in a model file",
    )

    /** Namespace identifiers of XML files (not fetched), and nothing else, in the non-code files. */
    private val xmlNamespaces = listOf("http://schemas.android.com/", "http://www.w3.org/")

    /** Files that may hold a web address of a model host: the catalogue, and nothing else. */
    private val catalogue = "ml/ModelCatalog.kt"

    /**
     * The privacy policy address (Settings > About > Privacy policy). The app hands it to the browser with ACTION_VIEW: the user
     * leaves the app, and the app opens no connection. `PrivacyLinksTest` checks that this file holds one https address and nothing else.
     */
    private val privacyLink = "ui/settings/PrivacyLinks.kt"

    private val address = Regex("""https?://[^\s"')]+""")

    private fun code(source: String): List<Pair<Int, String>> = SourceScan.codeLines(source)

    internal fun violations(source: String): Set<String> =
        code(source).flatMap { (_, line) -> forbidden.filter { it in line } }.toSet()

    /** The app's main sources and the cloud package's (the same folders under each namespace, so their paths read as the app's); a missing root fails. */
    private fun appSources(): List<Pair<String, File>> =
        com.markfoundry.gallery.SourceScan.mainRoots().flatMap { SourceScan.sources(it) } + SourceScan.sources(mainJava)

    @Test
    fun noClassThatOpensAConnectionIsUsedOutsideTheGateway() {
        assertTrue("run from the app module: ${main.absolutePath}", main.isDirectory)
        val used = appSources().filterNot { (rel, _) -> rel.startsWith(net) }
            .associate { (rel, f) -> rel to violations(f.readText()) }
            .filterValues { it.isNotEmpty() }
        val bad = used.flatMap { (file, names) -> names.filter { allowed[file]?.containsKey(it) != true }.map { "$file: $it" } }
        assertTrue("Network classes belong in net/ only (or allow-list them here with a reason):\n" + bad.sorted().joinToString("\n"), bad.isEmpty())
        val stale = allowed.flatMap { (file, names) -> names.keys.filter { used[file]?.contains(it) != true }.map { "$file: $it" } }
        assertTrue("Allow-list entries that match nothing any more:\n" + stale.sorted().joinToString("\n"), stale.isEmpty())
    }

    @Test
    fun theDebugSourcesFollowTheSameRule() {
        val bad = SourceScan.sources(debug).filter { (_, f) -> violations(f.readText()).isNotEmpty() }.map { it.first }
        assertTrue("Debug code opens connections through net/ too: $bad", bad.isEmpty())
    }

    /**
     * The `net/` of the app and of the cloud package's modules (`com.markfoundry.sealedbucket.net`; the core's own guard is `NoNetworkInCoreTest`). The Rust bridge has
     * no `net/`: every network name is forbidden in all of its code, which the scan of every main root above reads (its own guard says the same).
     */
    private fun nets(): List<File> = com.markfoundry.gallery.SourceScan.present(
        com.markfoundry.gallery.SourceScan.mainRoots().filterNot { "/rust-bridge/" in it.canonicalFile.invariantSeparatorsPath + "/" }.map { File(it, "net") },
    )

    @Test
    fun onlyTheTransportOpensAConnectionInsideTheGateway() {
        // By path, not by file name: the app's net/ (the model gateway and downloader) and the core's open nothing by themselves.
        val opening = nets().flatMap { SourceScan.sources(it) }.filter { (_, f) -> code(f.readText()).any { (_, l) -> "openConnection" in l || "openStream" in l || "HttpURLConnection" in l || "HttpsURLConnection" in l } }.map { it.second.invariantSeparatorsPath }
        assertEquals(listOf("$jdkNet/JdkTransport.kt"), opening)
    }

    @Test
    fun theJdkModuleHasNoSourceTheScansDoNotRead() {
        // Its main code is read under the package root (network names only in net/), its tests and fixtures stay out of the app (below);
        // a source anywhere else in the module, or a new source set, would be read by nothing.
        val read = listOf("src/main/${com.markfoundry.gallery.SourceScan.PACKAGE_ROOT}", "src/test", "src/testFixtures").map { File(jdk, it).canonicalPath + File.separator }
        val outside = File(jdk, "src").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "kts") }
            .filterNot { f -> read.any { f.canonicalPath.startsWith(it) } }.map { it.path }.toList()
        assertEquals("sources of :transport-jdk that no guard reads", emptyList<String>(), outside)
    }

    @Test
    fun platformReadersAreOnlyHandedLocalFiles() {
        // MediaMetadataRetriever, MediaExtractor and MediaPlayer fetch an http address by themselves. Every use is listed with why it is local.
        val using = appSources().filterNot { (rel, _) -> rel.startsWith(net) }
            .filter { (_, f) -> code(f.readText()).any { (_, l) -> "setDataSource(" in l } }.map { it.first }.toSet()
        val unlisted = using - readers.keys
        assertTrue("setDataSource( in files that are not reviewed: $unlisted", unlisted.isEmpty())
        val stale = readers.keys - using
        assertTrue("reviewed readers that no longer call setDataSource: $stale", stale.isEmpty())
        for ((file, why) in readers.filterValues { it.startsWith("guarded") }) {
            val text = code(appSources().first { it.first == file }.second.readText()).joinToString("\n") { it.second }
            assertTrue("$file hands an address to a platform reader and must check LocalUris.isLocal first", "LocalUris.isLocal(" in text)
        }
    }

    @Test
    fun everyPlayerIsBuiltWithALocalOnlySource() {
        val players = appSources().filter { (_, f) -> code(f.readText()).any { (_, l) -> "ExoPlayer.Builder(" in l } }
        assertTrue("expected the viewer, the audio player, the vault player and the cloud player", players.map { it.first }.toSet().size >= 4)
        assertTrue("the cloud player is among the players checked: ${players.map { it.first }}", "ui/cloudlib/CloudVideo.kt" in players.map { it.first })
        for ((rel, file) in players) {
            val text = code(file.readText()).joinToString("\n") { it.second }
            var from = text.indexOf("ExoPlayer.Builder(")
            while (from >= 0) {
                val statement = text.substring(from).substringBefore(".build()")
                val ok = ".setMediaSourceFactory(LocalOnlyPlayback.mediaSourceFactory(" in statement ||
                    ".setMediaSourceFactory(ProgressiveMediaSource.Factory(VaultDataSource.Factory" in statement ||
                    ".setMediaSourceFactory(ProgressiveMediaSource.Factory(CloudVideoSource.Factory" in statement
                assertTrue("$rel builds an ExoPlayer with its default source (http, udp, rtmp):\n$statement", ok)
                from = text.indexOf("ExoPlayer.Builder(", from + 1)
            }
        }
        val others = appSources().filterNot { it.first == "ui/components/LocalOnlyPlayback.kt" }
            .filter { (_, f) -> code(f.readText()).any { (_, l) -> "DefaultMediaSourceFactory(" in l || "ProgressiveMediaSource.Factory(" in l && "VaultDataSource" !in l && "CloudVideoSource" !in l } }.map { it.first }
        assertTrue("only LocalOnlyPlayback builds a media source factory: $others", others.isEmpty())
        val factory = code(File(main, "ui/components/LocalOnlyPlayback.kt").readText()).joinToString("\n") { it.second }
        assertTrue("DefaultMediaSourceFactory(DataSource.Factory" in factory)
        assertFalse("DefaultMediaSourceFactory(context" in factory)
        assertTrue("LocalUris.isLocal(" in factory)
        // The cloud player reads only through the engine's ChunkSource: no default, file or http source anywhere in its file.
        val cloud = code(File(main, "ui/cloudlib/CloudVideo.kt").readText()).joinToString("\n") { it.second }
        assertTrue("CloudVideoSource is a BaseDataSource", "CloudVideoSource(" in cloud && "BaseDataSource(" in cloud)
        for (banned in listOf("DefaultDataSource", "DefaultHttpDataSource", "FileDataSource", "HttpDataSource", "DefaultMediaSourceFactory", "java.net", "okhttp")) {
            assertFalse("the cloud player uses $banned", banned in cloud)
        }
    }

    /**
     * The declarations marked [TestOnlyNetworkHook]: the file (under the package, and its path in its module), whether it is `internal`,
     * and the names a use of it would show (the function, or the class and its parameters for a constructor).
     */
    private data class Hook(val file: String, val path: String, val internal: Boolean, val names: Set<String>)

    private fun hooks(): List<Hook> = appSources().flatMap { (rel, f) ->
        val text = code(f.readText()).joinToString("\n") { it.second }
        Regex("""@TestOnlyNetworkHook\s+((?:internal\s+|public\s+|private\s+)*)(fun|constructor)\s*([A-Za-z0-9_]*)\s*\(([^)]*)\)""").findAll(text).map { m ->
            val internal = "internal" in m.groupValues[1]
            val kind = m.groupValues[2]
            val params = m.groupValues[4].split(',').mapNotNull { Regex("""(?:val|var)?\s*(\w+)\s*:""").find(it)?.groupValues?.get(1) }
            if (kind == "fun") {
                Hook(rel, f.invariantSeparatorsPath, internal, setOf(m.groupValues[3] + "("))
            } else {
                val owner = Regex("""class\s+(\w+)\s*@TestOnlyNetworkHook""").find(text)?.groupValues?.get(1)
                Hook(rel, f.invariantSeparatorsPath, internal, params.toSet() + setOfNotNull(owner?.let { "$it(" }))
            }
        }.toList()
    }

    @Test
    fun theTestOnlyHooksAreNotUsedByTheApp() {
        // HostPolicy.forTests, BucketPolicy.forLocalTests, SharePolicy.forLocalService and JdkTransport(allowCleartext) exist for the unit tests and the debug
        // harness. They are found by their marker, not by name, so a rename cannot hide them; the app builds HostPolicy.production() and JdkTransport().
        val found = hooks()
        assertEquals(
            "the four hooks are marked, the model downloads' in the app and the transport's in :transport-jdk: $found",
            setOf("src/main/kotlin/com/markfoundry/gallery/net/HostPolicy.kt", "$jdkNet/BucketPolicy.kt", "$jdkNet/JdkTransport.kt", "$jdkNet/SharePolicy.kt"),
            found.map { it.path }.toSet(),
        )
        // Cleartext stays out of the package's public API: its hooks are internal, and tests and the harness reach them through LoopbackNet.
        val public = found.filter { it.path.startsWith("$jdkNet/") && !it.internal }.map { it.file }
        assertTrue("the transport's test-only hooks must stay internal: $public", public.isEmpty())
        val bad = found.flatMap { hook ->
            appSources().filterNot { it.first == hook.file }.filter { (_, f) ->
                code(f.readText()).any { (_, l) -> hook.names.any { name -> usesHook(l, name) } }
            }.map { "${it.first} uses a test-only hook of ${hook.file}" }
        }
        assertTrue("These use a test-only network hook:\n" + bad.joinToString("\n"), bad.isEmpty())
        // Only the harness may use them in debug builds.
        val harness = SourceScan.sources(debug).filter { (_, f) -> code(f.readText()).any { (_, l) -> found.any { h -> h.names.any { n -> usesHook(l, n) } } } }.map { it.first }
        assertEquals(listOf("ml/ModelDownloadHarnessActivity.kt"), harness)
    }

    /** The top-level names the JDK module's test fixtures declare (the loopback network, the fake servers, ...): a new fixture is covered too. */
    private fun jdkFixtures(): Set<String> = SourceScan.sources(com.markfoundry.gallery.SourceScan.present(listOf(File(jdk, "src/testFixtures"))).single()).flatMap { (_, f) ->
        Regex("""^(?:(?:data|sealed|abstract|open)\s+)*(?:object|class|interface|fun|val)\s+(\w+)""", RegexOption.MULTILINE)
            .findAll(SourceScan.withoutComments(f.readText())).map { it.groupValues[1] }.toList()
    }.toSet()

    /** (file under [root], name) for every code line of [root] that names one of [names]. */
    private fun naming(root: File, names: Set<String>): Set<Pair<String, String>> = SourceScan.sources(root).flatMap { (rel, f) ->
        code(f.readText()).flatMap { (_, l) -> names.filter { Regex("""\b$it\b""").containsMatchIn(l) }.map { rel to it } }
    }.toSet()

    @Test
    fun theLoopbackNetIsOnlyInTheModelDownloadHarnessAndTheRebuildDrill() {
        // The transport's fixtures are on the debug build's classpath (for the harness), so in a debug build every main source could reach a
        // cleartext transport or a fake server and only a release compile would notice. No LoopbackNet in app/src/main; in app/src/debug only
        // ml/ModelDownloadHarnessActivity.kt, and no other fixture of the transport anywhere in the app's code.
        val names = jdkFixtures()
        assertTrue(names.toString(), names.containsAll(setOf("LoopbackNet", "FakeS3Server", "FakeShareService", "PlainGet")))
        assertEquals("app/src/main names a fixture of the transport", emptySet<Pair<String, String>>(), naming(File("src/main"), names))
        // And the rebuild drill's doors to the fake bucket on the computer (docs/REBUILD_DRILL.md), which exist only while its port file is there.
        assertEquals(
            "debug code reaches the transport's fixtures only for the model download harness and the rebuild drill",
            setOf("kotlin/com/markfoundry/gallery/ml/ModelDownloadHarnessActivity.kt" to "LoopbackNet", "kotlin/com/markfoundry/gallery/cloudlib/DrillHarness.kt" to "LoopbackNet"),
            naming(File("src/debug"), names),
        )
    }

    /** A call of [name] (`forTests(`, `JdkTransport(` with an argument) or a named argument (`allowCleartext =`). */
    private fun usesHook(line: String, name: String): Boolean =
        if (name.endsWith("(")) Regex("""\b${Regex.escape(name)}\s*[^)\s]""").containsMatchIn(line) else Regex("""\b${Regex.escape(name)}\s*=""").containsMatchIn(line)

    @Test
    fun theAppBuildsOneGatewayWithTheProductionRules() {
        // The one place a gateway exists in the app: the host list of the catalogue, https only, nothing else.
        val made = appSources().filterNot { it.first.startsWith(net) }
            .flatMap { (rel, f) -> code(f.readText()).filter { (_, l) -> "ModelGateway(" in l && "class ModelGateway" !in l }.map { (_, l) -> rel to l } }
        assertEquals(listOf("ml/ModelRuntime.kt"), made.map { it.first })
        assertTrue(made.single().second, "HostPolicy.production()" in made.single().second && "JdkTransport()" in made.single().second)
    }

    @Test
    fun theAppBuildsOneBucketGatewayWithTheDestinationRules() {
        // The cloud backup's own gateway (docs/CLOUD_BACKUP.md section 10) is made in one place: the policy of the saved host and bucket
        // (https, port 443, exactly that host), the real transport, and the user's consent read again for every request.
        val made = appSources().filterNot { it.first.startsWith(net) }
            .flatMap { (rel, f) -> code(f.readText()).filter { (_, l) -> "BucketGateway(" in l && "class BucketGateway" !in l }.map { (_, l) -> rel to l } }
        assertEquals(listOf("backup/cloud/CloudStores.kt"), made.map { it.first })
        assertTrue(made.single().second, "JdkTransport()" in made.single().second)
        val file = code(appSources().first { it.first == made.single().first }.second.readText()).joinToString("\n") { it.second }
        assertTrue("the policy must be BucketPolicy.forDestination", "BucketPolicy.forDestination(" in file)
        assertFalse("a bucket request may never take the model gateway's policy or a test hook", "HostPolicy" in file || "forLocalTests" in file)
        // A ModelGateway is not given the cloud's gateway, and the cloud gets no model policy.
        val cloud = appSources().filter { it.first.startsWith("backup/cloud/") }.joinToString("\n") { code(it.second.readText()).joinToString("\n") { l -> l.second } }
        assertFalse("ModelGateway" in cloud || "HostPolicy" in cloud)
    }

    @Test
    fun theAppBuildsOneShareGatewayWithTheSiteRules() {
        // The share service's gateway (sealed-bucket/spec/WEB_SHARING.md section 7) is made in one place: the policy of the saved site's host (https, port 443, exactly
        // that host, owner paths only), the real transport, and the consent and the token read again for every request.
        val made = appSources().filterNot { it.first.startsWith(net) }
            .flatMap { (rel, f) -> code(f.readText()).filter { (_, l) -> "ShareGateway(" in l && "class ShareGateway" !in l }.map { (_, l) -> rel to l } }
        assertEquals(listOf("backup/cloud/ShareStores.kt"), made.map { it.first })
        assertTrue(made.single().second, "JdkTransport()" in made.single().second)
        val file = code(appSources().first { it.first == made.single().first }.second.readText()).joinToString("\n") { it.second }
        assertTrue("the policy must be SharePolicy.forSite, on the line that builds it", "SharePolicy.forSite(" in made.single().second)
        assertTrue("and the app's own User-Agent", "USER_AGENT)" in made.single().second)
        // The consent and the token the package hands the door are the ones the gateway is given: a door with its own would pass every behaviour
        // case that stays off the network.
        assertEquals(1, Regex(Regex.escape("ShareGateway(it, JdkTransport(), consent, token, USER_AGENT)")).findAll(file).count())
        assertFalse("a share request may never take another gateway's policy or a test hook", "HostPolicy" in file || "BucketPolicy" in file || "forLocal" in file)
    }

    @Test
    fun theGatewayHasNoAndroidInIt() {
        val files = nets().flatMap { SourceScan.sources(it) }
        assertTrue("the package's net/ is read too", files.any { it.first == "SigV4.kt" })
        val bad = files.filter { (_, f) -> f.readLines().any { it.trim().startsWith("import android.") || it.trim().startsWith("import androidx.") } }.map { it.first }
        assertTrue("net/ is plain Kotlin so its rules are unit tested: $bad", bad.isEmpty())
    }

    @Test
    fun webAddressesAreOnlyInTheCatalogueAndTheGateway() {
        val found = appSources().filterNot { (rel, _) -> rel.startsWith(net) || rel == catalogue || rel == privacyLink }.flatMap { (rel, f) ->
            code(f.readText()).flatMap { (n, line) ->
                address.findAll(line).map { it.value }.filter { a -> addressAllowed.none { (prefix, _) -> a.startsWith(prefix) } }.map { "$rel:$n: $it" }.toList()
            }
        }
        assertTrue("A web address outside the catalogue (docs/models.md says where model files come from):\n" + found.joinToString("\n"), found.isEmpty())
        // Every exception still matches something, so the list stays honest.
        val all = appSources().filterNot { (rel, _) -> rel.startsWith(net) }.joinToString("\n") { it.second.readText() }
        for ((prefix, _) in addressAllowed) assertTrue("$prefix is in no file any more", prefix in all)
    }

    @Test
    fun noFileOfTheAppOtherThanCodeHoldsAWebAddress() {
        // Manifests, resources, assets and the baseline profile: nothing but XML namespace identifiers (which nothing fetches)
        // and the licence texts (which are prose). Network security configs are checked by ManifestPolicy.
        val roots = com.markfoundry.gallery.SourceScan.sourceSets("main") + com.markfoundry.gallery.SourceScan.present(listOf(File("src/debug")))
        val found = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension in setOf("xml", "txt", "json", "pro", "properties", "html", "js") }
                .filterNot { it.relativeTo(root).invariantSeparatorsPath.startsWith("res/raw/licence_") }
                .flatMap { f -> f.readLines().withIndex().flatMap { (i, line) -> address.findAll(line).map { it.value }.filter { a -> xmlNamespaces.none { a.startsWith(it) } }.map { "${f.path}:${i + 1}: $it" } } }
        }
        assertTrue("A web address in a non-code file of the app:\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun theReleaseClasspathIsTheReviewedListAndHoldsNoNetworkLibrary() {
        val generated = File("build/generated/shipped-artifacts.txt")
        assertTrue("${generated.path} is made by :app:shippedArtifacts, which the test task runs first", generated.isFile)
        val now = generated.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val reviewed = javaClass.classLoader!!.getResource("shipped-artifacts.txt")!!.readText().lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        assertTrue("the shipped list looks empty: ${now.size}", now.size > 100)
        assertTrue(
            "The libraries on the release classpath changed. Added: ${now - reviewed}. Removed: ${reviewed - now}. " +
                "Check each added one cannot open a connection and has a licence in OpenSourceLicences, then copy build/generated/shipped-artifacts.txt to src/test/resources/shipped-artifacts.txt.",
            now == reviewed,
        )
        val bad = networkLibraries(now)
        assertTrue("A networking, analytics or crash library is shipped: $bad", bad.isEmpty())
        // The hand-kept list of licence groups follows the real classpath too.
        val groups = javaClass.classLoader!!.getResource("shipped-dependency-groups.txt")!!.readText().lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.toSet()
        assertEquals("shipped-dependency-groups.txt (OpenSourceLicencesTest) must list exactly the groups of the classpath", now.map { it.substringBefore(':') }.toSet(), groups)
    }

    /** Artifacts (`group:name`) that can open a connection, report or send data: any HTTP client, a media data source for http, analytics, crash reporting, Play services. */
    internal fun networkLibraries(artifacts: Set<String>): List<String> {
        val patterns = listOf(
            "okhttp", "retrofit", "io.ktor", "cronet", "volley", "coil-network", "apache.http", "httpclient", "httpcomponents", "netty", "grpc", "conscrypt",
            "datasource-okhttp", "datasource-cronet", "datasource-rtmp", "media3-datasource-http", "google.android.gms", "play-services", "google.firebase", "firebase",
            "io.sentry", "sentry", "crashlytics", "analytics", "mixpanel", "amplitude", "appsflyer", "adjust", "facebook", "bugsnag", "datadog", "newrelic",
            "androidx.webkit", "androidx.browser", "androidx.tracing:tracing-perfetto",
        )
        return artifacts.filter { a -> patterns.any { it in a.lowercase() } }.sorted()
    }

    @Test
    fun noNetworkLibraryIsDeclaredInTheBuildFile() {
        val gradle = File("build.gradle.kts").readText().lines().filter { it.trim().startsWith("implementation") || it.trim().startsWith("api") }.joinToString("\n")
        val bad = networkLibraries(gradle.lines().toSet())
        assertTrue("A networking, analytics or crash library is declared: $bad", bad.isEmpty())
    }

    @Test
    fun theLibraryCheckSeesWhatItShould() {
        val bad = networkLibraries(setOf("com.squareup.okhttp3:okhttp", "io.coil-kt.coil3:coil-network-okhttp", "io.ktor:ktor-client-core", "androidx.media3:media3-datasource-cronet", "androidx.media3:media3-datasource", "com.squareup.okio:okio", "androidx.core:core"))
        assertEquals(listOf("androidx.media3:media3-datasource-cronet", "com.squareup.okhttp3:okhttp", "io.coil-kt.coil3:coil-network-okhttp", "io.ktor:ktor-client-core"), bad)
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val bypasses = mapOf(
            "import java.net.*" to "java.net.",
            "val s = URL(x).openStream()" to "openStream",
            "val s = URI(x).toURL().openStream()" to "toURL",
            "val c = u.openConnection()" to "openConnection",
            "MediaPlayer().setDataSource(url)" to "MediaPlayer",
            "val s = java.net.Socket()" to "java.net.",
            "val c = okhttp3.OkHttpClient()" to "okhttp",
            "val w = android.webkit.WebView(ctx)" to "android.webkit",
            "val d = DefaultDataSource.Factory(context)" to "DefaultDataSource",
            "val d = UdpDataSource()" to "UdpDataSource",
            // A "//" inside a string does not start a comment: what follows it is code.
            "val s = \"a // b\"; java.net.URL(s).openStream()" to "java.net.",
            "val s = \"https://x.example/a\"; URL(s)" to "URL(",
            "val c = '\"'; Socket()" to "Socket",
            "val r = \"\"\"x // y\"\"\"; URL(r)" to "URL(",
        )
        for ((source, name) in bypasses) assertTrue("$source -> $name, saw ${violations(source)}", name in violations(source))
        // Comments hide nothing real, and hide nothing that is code.
        assertEquals(emptySet<String>(), violations("// java.net.URL\n/* Socket */\n/**\n * Socket in a KDoc line\n */\nval x = SizeFormat.bytes(1) // okhttp"))
        assertEquals(emptySet<String>(), violations("/* outer /* nested Socket */ still comment URL( */\nval ok = android.net.Uri.parse(\"content://x\")"))
        assertTrue("URL(" in violations("/* c */ val u = URL(x)"))
    }

    @Test
    fun theHookFinderSeesWhatItShould() {
        // Names come from the marked declarations, never from this file: a function gives "name(", a constructor gives its class and parameters.
        val byFile = hooks().groupBy({ it.file }, { it.names })
        assertTrue(byFile.getValue("net/HostPolicy.kt").flatten().all { it.endsWith("(") })
        val constructor = byFile.getValue("net/JdkTransport.kt").flatten().toSet()
        assertTrue(constructor.toString(), constructor.any { it.endsWith("(") } && constructor.any { !it.endsWith("(") })
        assertTrue(usesHook("val p = HostPolicy.somethingNew(a, b, c)", "somethingNew("))
        assertTrue(usesHook("Thing(flag = true)", "flag"))
        assertTrue(usesHook("val t = Thing(true)", "Thing("))
        assertFalse(usesHook("val t = Thing()", "Thing("))
        assertFalse(usesHook("val t = Thing(a)", "Other("))
    }
}
