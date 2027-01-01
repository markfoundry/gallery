package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Rust engine's wiring in the app, pinned (docs/RUST_WIRING.md, sections 4 and 5): **nothing that ships runs the Kotlin engine** for a backup to a
 * bucket, a restore, the library, share links or a delete; what stays Kotlin is listed ([staysKotlin]). Only the files in [callers] name the engine's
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
        assertEquals("made in one place, over the host it was given", listOf("backup/cloud/Repository.kt" to listOf("host", "transports", "destination")), made)
        assertTrue("over the host's own network", "val transports = host.transports ?: return null" in SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/Repository.kt" }.second))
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

    /**
     * Where each way into the **Kotlin** engine may still be called, in the app and in the package that ships in it: the tests' oracle reaches it
     * through these, and nothing that ships does. Empty: no main source calls it.
     */
    private val kotlinEngine: Map<String, Set<String>> = mapOf(
        // Backup.
        "backupTarget" to emptySet(),
        "BucketBackupTarget" to setOf("backup/cloud/Repository.kt"), // in backupTarget, which nothing calls
        "BackupEngine" to setOf("backup/BackupWorker.kt"), // a drive's run: the engine has no drive yet (pinned below)
        // Restore.
        "RestoreEngine" to setOf("backup/cloud/restore/RestoreJob.kt"), // a session of Kotlin's only
        "KotlinRestoreSession" to setOf("backup/cloud/restore/RestoreJob.kt"),
        "RestoreSession" to setOf("backup/cloud/Repository.kt", "backup/cloud/restore/RestoreJob.kt"), // behind "no transports" (pinned below); the classes that extend it
        // The library, and Free up space's check of the copies.
        "libraryOfKotlin" to emptySet(),
        "KotlinLibraryVisit" to setOf("backup/cloud/library/LibraryVisit.kt"),
        "LibraryVisit" to setOf("backup/cloud/Repository.kt"), // libraryOfKotlin, and a host with no network, whose visit cannot open
        "ofKotlin" to emptySet(),
        "refusalOfKotlin" to emptySet(),
        "KotlinCopyCheck" to setOf("backup/cloud/library/CopyCheck.kt"),
        // Share links.
        "ShareCreator" to setOf("backup/cloud/library/LibraryVisit.kt"), // in the Kotlin visit
        "KotlinShareLinks" to setOf("backup/cloud/ShareLinks.kt"), // the service's ping, cancel and forget; the rest is the engine's (EngineShareLinksOf)
        // Delete from backup.
        "KotlinRemovals" to setOf("backup/cloud/KotlinRemovalsOracle.kt"),
        "BucketPurge" to setOf("backup/cloud/Removals.kt"), // in the Kotlin writer
    )

    /**
     * What the app still asks of Kotlin classes of the package that touch the bucket, its keys or its files, and why each may stay. A file that
     * starts to name one is a change to review here.
     */
    private val staysKotlin: Map<String, Set<String>> = mapOf(
        // Setting a bucket up: its own consent, its own door, and the one writer of the key file.
        "BucketSetup" to setOf("backup/cloud/CloudSetupFlow.kt", "backup/cloud/CloudStores.kt"),
        // The key file, read for the recovery code's check and "is there a key"; forgetKeys deletes it.
        "CloudSecrets" to setOf("backup/cloud/RecoveryProof.kt", "backup/cloud/CloudStores.kt"),
        "forgetKeys" to setOf("backup/cloud/CloudStores.kt"),
        // The run's state, read only (lost files, the list's format): the engine replaces the file whole, so a read sees one state.
        "CloudState" to setOf("backup/cloud/CloudStores.kt", "data/LibraryViewModel.kt"),
        // The share service: ping, cancel and "cancel all" are requests to it alone; a registration is the engine's.
        "ServiceRegistrar" to setOf("ui/backup/ShareLinksModel.kt", "ui/backup/ShareSiteModel.kt", "ui/cloudlib/ShareSheetModel.kt"),
        "ShareGateway" to setOf("backup/cloud/ShareStores.kt"),
        // A backup to a drive, file by file.
        "BackupEngine" to setOf("backup/BackupWorker.kt"),
    )

    @Test
    fun nothingThatShipsRunsTheKotlinEngineForBackupRestoreTheLibraryLinksOrDelete() {
        val code = SourceScan.files().associate { (path, file) -> path to SourceScan.code(file) }
        for ((name, allowed) in kotlinEngine) {
            val call = Regex("""(?<![A-Za-z])(?<!fun )(?<!class )(?<!new )$name\(""")
            assertEquals("who calls $name", allowed, code.filterValues { call.containsMatchIn(it) }.keys)
        }
        assertEquals("the Kotlin writer's oracle", setOf("backup/cloud/KotlinRemovalsOracle.kt"), code.filterValues { "KotlinRemovalsOracle" in it }.keys)
        // The one engine run the app makes itself is a drive's; a bucket's goes to the package.
        assertTrue("if (drive != null) BackupEngine(drive, ledger, reader, config.arrangement).run(taken, control) else keyed!!.run(" in code.getValue("backup/BackupWorker.kt"))
    }

    @Test
    fun theFacadeOfAHostWithANetworkIsTheEnginesAndHasNoWayBackToKotlinsRuns() {
        val repository = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/Repository.kt" }.second)
        fun body(name: String): String {
            val at = Regex("""fun $name\(""").find(repository)!!.range.last
            val from = repository.indexOf('{', SourceScan.close(repository, at))
            return repository.substring(from, SourceScan.close(repository, from) + 1)
        }
        assertTrue("backup", "CloudBackup(engine," in body("backup") && "backupTarget" !in body("backup"))
        assertTrue("library", "EngineLibraryVisit(" in body("library") && "host.transports ?: return noEngine(parts)" in body("library"))
        assertTrue("a visit with no engine never opens", "LibraryOpen = LibraryOpen.Cannot(" in body("noEngine"))
        assertTrue("links", "EngineShareLinksOf(" in body("links"))
        assertTrue("delete", "RemovalsOnEngine.open(" in body("removals") && "RemovalsOnEngine::waiting" in body("waiting"))
        val restore = body("restore")
        assertTrue("restore", "if (onEngine()) return engineRestoreJob(" in restore)
        // While the library cannot be loaded the card's own taps are Kotlin's, with no engine beside them: its run is refused before a session is made.
        val refused = restore.indexOf("if (host.transports != null) return@RestoreJob RestoreOpen.Cannot(CloudWhy.FORMAT_UNAVAILABLE)")
        assertTrue("no Kotlin restore for a host with a network", refused in 0 until restore.indexOf("RestoreSession("))
        // And every host the app makes has one, but the setup's, which makes no repository.
        val hosts = SourceScan.appFiles().flatMap { (path, file) ->
            val text = SourceScan.code(file)
            listOf("Repository", "BucketSetup").flatMap { of -> SourceScan.calls(text, of).flatMap { it.second }.filter { it.startsWith("Host(") }.map { Triple(path, of, SourceScan.args(it, 4).size) } }
        }
        assertEquals(listOf(Triple("backup/cloud/CloudStores.kt", "Repository", TRANSPORTS + 1), Triple("backup/cloud/CloudStores.kt", "BucketSetup", TRANSPORTS)), hosts)
        assertEquals("no other Host", 2, SourceScan.appFiles().sumOf { (_, file) -> Regex("""(?<![A-Za-z])Host\(""").findAll(SourceScan.code(file)).count() })
    }

    @Test
    fun whatTheAppStillAsksOfKotlinIsListed() {
        val app = SourceScan.appFiles().associate { (path, file) -> path to SourceScan.code(file) }
        for ((name, allowed) in staysKotlin) {
            assertEquals("who names $name", allowed, app.filterValues { Regex("""\b$name\b""").containsMatchIn(it) }.keys)
        }
        // The state is only read, whoever holds one.
        val state = Regex("""CloudStores\.state\([^)]*\)\s*\.?(\w+)""")
        assertEquals(setOf("lostIds", "format"), app.values.flatMap { text -> state.findAll(text).map { it.groupValues[1] } }.toSet())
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
