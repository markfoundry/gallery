package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Rust engine's wiring in the app, pinned (docs/RUST_WIRING.md, sections 4 and 5). Only the files in [callers] name the engine's
 * facade (`EngineHost`, `EngineRepository`, `EngineSetup`). Each `EngineHost.repository` there is built over `{ JdkTransport() }` (the
 * engine signs and checks every request itself, so never a gateway or another transport) and over a `Host(...)` whose consent is the
 * saved choices' `config().consents`. (A setup's consent is `EngineHost.setup`'s own argument, the form's: a file that makes one is in
 * [callers] too, and its review checks that.) No file names the engine yet: W2 adds `CloudStores.kt` here, with its reason.
 */
class EngineWiringGuardTest {
    /** file (under the package root) to why it names the engine. */
    private val callers: Map<String, String> = emptyMap()

    private val facade = Regex("""\b(EngineHost|EngineRepository|EngineSetup)\b""")
    private val savedConsent = "BucketConsent { host, bucket -> config().consents(host, bucket) }"

    @Test
    fun onlyTheReviewedFilesNameTheEngineAndEachBuildsItOverTheJdkTransportAndTheSavedConsent() {
        val naming = SourceScan.files().filter { (path, file) -> !path.startsWith("backup/cloud/engine/") && facade.containsMatchIn(SourceScan.code(file)) }
        assertEquals("files that name the Rust engine's facade", callers.keys, naming.map { it.first }.toSet())
        for ((path, file) in naming) {
            val code = SourceScan.code(file)
            for ((line, args) in SourceScan.calls(code, "EngineHost.repository")) {
                val where = "$path:$line"
                assertEquals("$where: the engine's network is a plain JdkTransport", "{ JdkTransport() }", args.getOrNull(1)?.removePrefix("transports = "))
                val host = args.firstOrNull().orEmpty().removePrefix("host = ")
                assertTrue("$where: the engine's Host is built at the call: $host", host.startsWith("Host("))
                val consent = SourceScan.args(host, host.indexOf('(')).getOrNull(CONSENT).orEmpty().removePrefix("consent = ")
                val bound = Regex("""val $consent = (BucketConsent \{[^}]*\})""").find(code)?.groupValues?.get(1)
                assertTrue("$where: the Host's consent is the saved choices' ($consent = $bound)", consent == savedConsent || bound == savedConsent)
            }
        }
    }

    @Test
    fun theGuardSeesWhatItShould() {
        // An empty scan, or one that no longer reaches the package's engine folder (a move of the modules), would pass for the wrong reason.
        val files = SourceScan.files()
        assertTrue(files.size > 500)
        assertTrue("the engine's own folder is scanned and names its facade", files.any { (path, file) -> path.startsWith("backup/cloud/engine/") && facade.containsMatchIn(SourceScan.code(file)) })
    }

    private companion object {
        /** `Host(keep, cache, wrap, doors, consent, log)`. */
        const val CONSENT = 4
    }
}
