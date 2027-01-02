package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Rust engine's wiring in the app, pinned (docs/RUST_WIRING.md, sections 4 and 5): **the Kotlin engine is not in a release** ([kotlinEngine]:
 * it is the package's test fixtures, which tests and debug builds have); what stays Kotlin is listed ([staysKotlin]). Only the files in [callers] name the engine's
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
            "fun transports(): BucketTransport = harnessTransports?.invoke() ?: JdkTransport()" in session,
        )
    }

    /**
     * The classes of the **Kotlin** engine, by the fixture file that declares each: what the tests hold the Rust engine against. No main source of the
     * package declares or names one, and none of the app's (CoreFixturesGuardTest). (A release compiles without the fixtures, so a main source that used one would not build there;
     * this says it before a release build does, and a debug build too.)
     */
    private val kotlinEngine: Map<String, String> = mapOf(
        // Keys, seals and the format's own readers.
        "CloudKeys" to "backup/cloud/CloudSeal.kt",
        "CloudSeal" to "backup/cloud/CloudSeal.kt",
        "SealingOutputStream" to "backup/cloud/CloudSeal.kt",
        "CloudRanged" to "backup/cloud/CloudSeal.kt",
        "Gcm" to "backup/cloud/Gcm.kt",
        "ShareSeal" to "backup/cloud/share/ShareSeal.kt",
        "UserDataSeal" to "backup/cloud/userdata/UserDataSeal.kt",
        "CloudRepo" to "backup/cloud/CloudRepo.kt",
        // What the phone keeps.
        "CloudSecrets" to "backup/cloud/CloudSecrets.kt",
        "CloudState" to "backup/cloud/CloudState.kt",
        "CloudIndex" to "backup/cloud/CloudIndex.kt",
        "ShareSiteStore" to "backup/cloud/share/ShareSiteStore.kt",
        "KotlinShareList" to "backup/cloud/share/KotlinShareList.kt",
        // The bucket.
        "S3Client" to "backup/cloud/S3Client.kt",
        "SigV4" to "net/SigV4.kt",
        "BucketDoor" to "net/BucketDoor.kt",
        "ShareDoor" to "net/ShareDoor.kt",
        "KotlinRepository" to "backup/cloud/KotlinRepository.kt",
        "KotlinBucketSetup" to "backup/cloud/KotlinBucketSetup.kt",
        // Backup.
        "BackupEngine" to "backup/BackupEngine.kt",
        "BucketBackupTarget" to "backup/cloud/BucketBackupTarget.kt",
        "KeyedUploads" to "backup/KeyedUploads.kt",
        "BackupPlanner" to "domain/BackupPlanner.kt",
        "ContentHasher" to "backup/ContentHasher.kt",
        "FileBackupTarget" to "backup/BackupFixtures.kt",
        // Restore.
        "RestoreEngine" to "backup/cloud/restore/RestoreEngine.kt",
        "RestoreQueueFile" to "backup/cloud/restore/RestoreQueue.kt",
        "KotlinRestoreSession" to "backup/cloud/restore/KotlinRestoreJob.kt",
        // The library, and Free up space's check of the copies.
        "CloudReader" to "backup/cloud/library/CloudReader.kt",
        "LibraryIndex" to "backup/cloud/library/LibraryIndex.kt",
        "SegmentCache" to "backup/cloud/library/SegmentCache.kt",
        "ThumbStore" to "backup/cloud/library/ThumbStore.kt",
        "SealedStore" to "backup/cloud/library/SealedStore.kt",
        "CloudOriginals" to "backup/cloud/library/CloudOriginals.kt",
        "KotlinLibraryVisit" to "backup/cloud/library/KotlinLibraryVisit.kt",
        "KotlinCopyCheck" to "backup/cloud/library/KotlinCopyCheck.kt",
        // Share links.
        "ShareCreator" to "backup/cloud/share/ShareCreator.kt",
        "KotlinShareLinks" to "backup/cloud/KotlinShareLinks.kt",
        "KotlinServiceRegistrar" to "backup/cloud/share/KotlinServiceRegistrar.kt",
        // Delete from backup.
        "KotlinRemovals" to "backup/cloud/KotlinRemovals.kt",
        "KotlinRemovalsOracle" to "backup/cloud/KotlinRemovalsOracle.kt",
        "RemovalQueue" to "backup/cloud/RemovalFiles.kt",
        "BucketPurge" to "backup/cloud/Purge.kt",
    )

    /** The names of [names] that [code] says anywhere, comments gone. */
    private fun named(names: Collection<String>, code: String): Set<String> = names.filter { Regex("""\b$it\b""").containsMatchIn(code) }.toSet()

    /**
     * What the app still asks of Kotlin classes of the package that touch the bucket, its keys or its files, and why each may stay. A file that
     * starts to name one is a change to review here.
     */
    private val staysKotlin: Map<String, Set<String>> = mapOf(
        // Setting a bucket up, with a consent of its own (the form's).
        "BucketSetup" to setOf("backup/cloud/CloudSetupFlow.kt", "backup/cloud/CloudStores.kt"),
        "forgetKeys" to setOf("backup/cloud/CloudStores.kt"),
        // The share service's calls, each the engine's behind this interface.
        "ServiceRegistrar" to setOf("ui/backup/ShareLinksModel.kt", "ui/backup/ShareSiteModel.kt", "ui/cloudlib/ShareSheetModel.kt"),
    )

    @Test
    fun theKotlinEngineIsNotInARelease() {
        for ((name, file) in kotlinEngine) {
            val declares = Regex("""(?m)^(?:\w+ )*(?:class|object|interface) $name\b""")
            assertTrue("$file declares $name", declares.containsMatchIn(SourceScan.oracle(file).readText()))
        }
        // The package's own; the app's, which may have a class of the same name (`data/LibraryIndex`), are CoreFixturesGuardTest's, by the full name.
        val own = SourceScan.files() - SourceScan.appFiles().toSet()
        assertTrue(own.size > 50)
        val named = own.associate { (path, file) -> path to named(kotlinEngine.keys, SourceScan.code(file)) }.filterValues { it.isNotEmpty() }
        assertEquals("main sources that name the Kotlin engine", emptyMap<String, Set<String>>(), named)
        // The fixtures reach tests and debug builds, and nothing else: no line of the app's or the package's build gives them to a release.
        val gives = (listOf(java.io.File("build.gradle.kts")) + SourceScan.packageModules.map { java.io.File(it, "build.gradle.kts") })
            .flatMap { file -> SourceScan.code(file).lines().filter { "testFixtures(" in it }.map { it.trim().substringBefore("(") } }
        assertTrue(gives.toString(), gives.size >= 4)
        assertEquals(setOf("testImplementation", "debugImplementation", "testFixturesApi"), gives.toSet())
        // Both runs are the package's, over its engine.
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        assertTrue("if (onDrive != null) onDrive.run(taken, control, ledger, reader, config.arrangement) else keyed!!.run(" in worker)
    }

    @Test
    fun aMainSourceThatNamesTheKotlinEngineIsSeen() {
        assertEquals(setOf("S3Client"), named(kotlinEngine.keys, "val s3 = S3Client(door, prefix)"))
        assertEquals(setOf("KotlinRepository", "CloudSecrets"), named(kotlinEngine.keys, "class X : KotlinRepository(host) { fun f(s: CloudSecrets) = s }"))
        assertEquals("another name that holds one", emptySet<String>(), named(kotlinEngine.keys, "EngineRestoreEngineOf(MyCloudKeysHolder())"))
    }

    @Test
    fun theFacadeIsTheEnginesAndAHostWithNoNetworkIsRefused() {
        val repository = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/Repository.kt" }.second)
        for (made in listOf("CloudBackup(checkNotNull(engine),", "EngineLibraryVisit(", "EngineShareLinksOf(", "RemovalsOnEngine.open(", "engine?.let(RemovalsOnEngine::waiting)", "engineRestoreJob(host, parts, ::usable)")) {
            assertEquals(made, 1, Regex(Regex.escape(made)).findAll(repository).count())
        }
        assertTrue("no network: nothing starts", "if (host.transports == null) CloudWhy.WRONG_ENDPOINT else null" in repository)
        // And every host the app makes has one, the setup's too.
        val hosts = SourceScan.appFiles().flatMap { (path, file) ->
            val text = SourceScan.code(file)
            listOf("Repository", "BucketSetup").flatMap { of -> SourceScan.calls(text, of).flatMap { it.second }.filter { it.startsWith("Host(") }.map { Triple(path, of, SourceScan.args(it, 4).size) } }
        }
        assertEquals(listOf(Triple("backup/cloud/CloudStores.kt", "Repository", TRANSPORTS + 1), Triple("backup/cloud/CloudStores.kt", "BucketSetup", TRANSPORTS + 1)), hosts)
        assertEquals("no other Host", 2, SourceScan.appFiles().sumOf { (_, file) -> Regex("""(?<![A-Za-z])Host\(""").findAll(SourceScan.code(file)).count() })
    }

    @Test
    fun whatTheAppStillAsksOfKotlinIsListed() {
        val app = SourceScan.appFiles().associate { (path, file) -> path to SourceScan.code(file) }
        for ((name, allowed) in staysKotlin) {
            assertEquals("who names $name", allowed, app.filterValues { Regex("""\b$name\b""").containsMatchIn(it) }.keys)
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
        /** `Host(keep, cache, wrap, consent, log, elapsedMs, transports)`. */
        const val CONSENT = 3
        const val TRANSPORTS = 6
    }
}
