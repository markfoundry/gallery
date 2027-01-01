package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Rust engine's wiring in the app, pinned (docs/RUST_WIRING.md, sections 4 and 5). Only the files in [callers] name the engine's
 * facade (`EngineHost`, `EngineRepository`, `EngineSetup`). The package's `Repository` makes it once, over the host it was given: so the one
 * `Repository(...)` the app builds is over `CloudSession.transports`, a plain `JdkTransport` (the engine signs and checks every request
 * itself, so never a gateway or another transport), and over a `Host(...)` whose consent is the saved choices' `config().consents`. (A setup's consent is `EngineHost.setup`'s own argument, the form's: a file that makes one is in
 * [callers] too, and its review checks that.)
 */
class EngineWiringGuardTest {
    /** file (under the package root) to why it names the engine. */
    private val callers: Map<String, String> = mapOf(
        "backup/cloud/Repository.kt" to "the facade: its bodies are the engine's, over the host's own folders, network, consent and destination",
        "backup/cloud/CloudBackup.kt" to "one backup run over the repository's own engine; it makes none",
    )

    private val facade = Regex("""\b(EngineHost|EngineRepository|EngineSetup)\b""")
    private val savedConsent = "BucketConsent { host, bucket -> config().consents(host, bucket) }"

    @Test
    fun onlyTheReviewedFilesNameTheEngineAndEachBuildsItOverTheJdkTransportAndTheSavedConsent() {
        val naming = SourceScan.files().filter { (path, file) -> !path.startsWith("backup/cloud/engine/") && facade.containsMatchIn(SourceScan.code(file)) }
        assertEquals("files that name the Rust engine's facade", callers.keys, naming.map { it.first }.toSet())
        val made = naming.flatMap { (path, file) -> SourceScan.calls(SourceScan.code(file), "EngineHost.repository").map { path to it.second } }
        assertEquals("made in one place, over the host it was given", listOf("backup/cloud/Repository.kt" to listOf("host", "it", "destination")), made)
        // The app's one repository: its host's network and consent are the phone's.
        val session = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second)
        val host = SourceScan.calls(session, "Repository").flatMap { it.second }.single { it.startsWith("Host(") }
        val args = SourceScan.args(host, host.indexOf('('))
        assertEquals("transports", args[TRANSPORTS])
        assertEquals("consent", args[CONSENT])
        assertTrue("the saved choices' consent", "val consent = $savedConsent" in session)
        assertTrue("the phone's network is the default", "transports: () -> BucketTransport = ::transports" in session)
        assertTrue(
            "a plain JdkTransport",
            "fun transports(): BucketTransport = harnessTransports?.invoke() ?: if (harnessDoors != null) error(\"a harness with no network of its own\") else JdkTransport()" in session,
        )
    }

    @Test
    fun theGuardSeesWhatItShould() {
        // An empty scan, or one that no longer reaches the package's engine folder (a move of the modules), would pass for the wrong reason.
        val files = SourceScan.files()
        assertTrue(files.size > 500)
        assertTrue("the engine's own folder is scanned and names its facade", files.any { (path, file) -> path.startsWith("backup/cloud/engine/") && facade.containsMatchIn(SourceScan.code(file)) })
    }

    private companion object {
        /** `Host(keep, cache, wrap, doors, consent, log, elapsedMs, transports)`. */
        const val CONSENT = 4
        const val TRANSPORTS = 7
    }
}
