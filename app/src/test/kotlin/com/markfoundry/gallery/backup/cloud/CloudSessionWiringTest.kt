package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.JdkTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The places that build a run's pieces (the app's half needs a Context, so it is read, not run) wire what the unit tests of the pieces rely on. The run's
 * own wiring is the package's `Repository` now (its behaviour is `RepositoryTest`'s); the app gives it its folders, its key, its doors and its consent.
 */
class CloudSessionWiringTest {
    private val session = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudStores.kt" }.second)
    private val repository = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/Repository.kt" }.second)

    /** The body of `fun [name](` in [text], which must be there: a missing one would leave a check reading the whole file. */
    private fun body(text: String, name: String): String {
        val at = text.indexOf("fun $name(")
        assertTrue("fun $name( is there", at >= 0)
        val open = text.indexOf('{', SourceScan.close(text, text.indexOf('(', at)))
        return text.substring(at, SourceScan.close(text, open) + 1)
    }

    /** How often [what] is in [text]: a scan that names the number cannot pass on a file that no longer holds the code. */
    private fun count(text: String, what: String) = Regex(Regex.escape(what)).findAll(text).count()

    @Test
    fun theStateAndTheJournalOfARunAreStampedForItsKeyAndPlace() {
        val run = body(repository, "backupTarget")
        assertEquals("the stamp is made from the destination's ledger id", 1, count(run, "keys.stamp(to.targetId)"))
        assertEquals("the state file is read and written for it", 1, count(run, "CloudState(File(host.keep, RepoFiles.STATE), stamp)"))
        assertEquals("and so is the journal", 1, count(run, "CloudIndex(s3, keys, File(host.keep, RepoFiles.JOURNAL), state, stamp = stamp)"))
    }

    @Test
    fun theSavedMasterKeyIsZeroedOnceTheRunHoldsItsOwnCopy() {
        assertEquals(1, count(body(repository, "backupTarget"), "keys = CloudKeys(saved.master)\n            saved.master.fill(0)"))
    }

    @Test
    fun theAppGivesTheRunItsNoBackupFolderTheSecretsKeyAndOneConsentForTheCheckAndTheDoors() {
        assertEquals(1, count(body(session, "target"), "phoneRepository(app).backup(parts, options, stop)"))
        assertEquals(1, count(body(session, "phoneRepository"), "repository({ CloudStores.config(app).flow.value }, app.noBackupFilesDir, app.cacheDir, KeystoreDeviceKey(CloudStores.KEY_ALIAS))"))
        assertEquals("the key the secrets are sealed with", 1, count(session, "CloudSecrets(File(context.applicationContext.noBackupFilesDir, SECRETS_FILE), KeystoreDeviceKey(KEY_ALIAS))"))
        val made = body(session, "repository")
        assertEquals("the consent the doors ask before every request is the one a run is checked against", 1, count(made, "Host(keep, cache, wrap, doors(consent), consent, AppLog, android.os.SystemClock::elapsedRealtime, transports)"))
        // `doors` there is the parameter (the debug harness gives its own); the phone's are the app's own, CloudSession.doors.
        assertEquals("the phone's doors are the app's", 1, count(made, "doors: (BucketConsent) -> BucketDoors = ::doors, transports: () -> BucketTransport = ::transports): Repository {"))
        assertEquals("read from the saved choices at each ask", 1, count(made, "BucketConsent { host, bucket -> config().consents(host, bucket) }"))
    }

    @Test
    fun aSetupKeepsTheSecretsInTheFolderARunReadsSealedWithTheSameKey() {
        // A setup that wrote the secrets in one folder or under one key and a run that read another would be a key that is gone, with no word of why.
        val setup = body(session, "setup")
        assertEquals(1, count(setup, "BucketSetup(Host(app.noBackupFilesDir, app.cacheDir, KeystoreDeviceKey(CloudStores.KEY_ALIAS), doors(consent), consent, AppLog, android.os.SystemClock::elapsedRealtime, ::transports))"))
    }

    @Test
    fun theAppsNamesForTheDestinationsFilesAreThePackages() {
        // A setup that wrote one name and a run that read another would be a key that is gone, with no word of why.
        val names = CoreKit.localNames
        assertEquals(names.getValue("SECRETS"), CloudStores.SECRETS_FILE)
        assertEquals(names.getValue("STATE"), CloudStores.STATE_FILE)
        assertEquals(names.getValue("LIBRARY"), CloudStores.LIBRARY_DIR)
        assertEquals(names.getValue("DEVICE_KEY"), CloudStores.KEY_ALIAS)
    }

    @Test
    fun theWorkerReleasesTheTargetsKeysHoweverTheRunEnds() {
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        assertTrue(Regex("""is CloudSession\.Made\.Ready -> \{\s*keyed = made\.run\s*null\s*\}""").containsMatchIn(worker))
        // The run's own try: what it throws is caught on the way (RunGuardTest), and the finally still closes it.
        val finallyBlock = worker.substringAfter("return runBackup()\n").substringAfter("} finally {").substringBefore("} finally {")
        assertTrue("released in the finally of doWork", finallyBlock.contains("keyed?.release()"))
    }

    @Test
    fun forgettingABucketClearsTheLedgerFirstSoAFullPhoneLeavesTheKeyWhereItWasAndTheWordsSayWhy() {
        val forget = session.substringAfter("fun forgetNow(context: Context, targetId: String?): ForgetEnd {").substringBefore("\n    }\n")
        // The keys go through the phone's repository (Repository.forgetKeys, the same secrets file).
        assertEquals(1, Regex(Regex.escape("CloudSession.phoneRepository(app).forgetKeys()")).findAll(forget).count())
        assertTrue("the one step that can fail goes first", forget.indexOf("BackupStores.ledger(app).clear(it)") in 0 until forget.indexOf("CloudSession.phoneRepository(app).forgetKeys()"))
        assertTrue(forget.contains("catch (e: LedgerFull)") && forget.contains("return ForgetEnd.NO_ROOM"))
        assertTrue(session.contains("fun forget(context: Context, targetId: String?): Boolean = forgetNow(context, targetId) == ForgetEnd.DONE"))
        val entry = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue("the Stop using flow keeps the choices when nothing was forgotten", entry.contains("if (!forgotten) {") && entry.contains("CloudText.COULD_NOT_FORGET"))
    }

    @Test
    fun choosingADriveWhileABucketIsTheDestinationIsRefusedBeforeAnythingChangesAndNeverForgetsTheKey() {
        val entry = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        val pick = entry.substringAfter("val chosen = uri.toString()").substringBefore("BackupOutcomes.consumed(context)")
        val refusal = pick.indexOf("if (store.flow.value.needsStopUsingBeforeADrive) {")
        assertTrue("it asks the configuration", refusal >= 0)
        assertTrue("and refuses before it takes a grant, ends work or changes the choice", refusal < pick.indexOf("SafGrants.take(") && refusal < pick.indexOf("stopAndWait") && refusal < pick.indexOf("withDestination"))
        assertTrue(pick.substring(refusal).take(200).contains("CloudText.STOP_USING_FIRST"))
        assertFalse("the key and the code are only ever removed by Stop using, after its confirmation", pick.contains("CloudStores.forget") || pick.contains("CloudConfig()"))
        assertTrue(
            "Change does not turn \"Only while charging\" back on, nor the saved copies' cap back to its default, nor \"Skip files already backed up\" back on, nor the automatic backup back on",
            session.contains("config(app).update { done.withRulesOf(it) }") &&
                SourceScan.code(java.io.File(SourceScan.main, "domain/CloudConfig.kt"))
                    .contains("copy(chargingOnly = old.chargingOnly, savedCapBytes = old.savedCapBytes, skipDuplicates = old.skipDuplicates, autoBackup = old.autoBackup)"),
        )
    }

    @Test
    fun aRunLooksForCopiesOnlyWithTheSwitchOnOverASessionOfItsOwnThatStopsWithTheRun() {
        // The list's session is made for every run (it says what was deleted from the backup); copies are looked for through it only with the switch on.
        assertEquals("off: nothing is hashed", 1, count(body(repository, "backupTarget"), "contents = contents.takeIf { options.skipDuplicates },"))
        assertEquals("read for what was deleted whatever the switch says", 1, count(body(repository, "backupTarget"), "listSource = contents,"))
        // The run the app makes is the engine's: it is given the caller's own choices and stop.
        assertEquals(1, count(body(repository, "backup"), "CloudBackup(engine, parts, options, host.log, stop)"))
        val run = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/CloudBackup.kt" }.second)
        assertEquals(1, count(run, "skipDuplicates = options.skipDuplicates,"))
        assertEquals(1, count(run, "uploads = options.uploads,"))
        assertEquals("the switch is the one the user saved", 1, count(body(session, "target"), "BackupOptions(skipDuplicates = CloudStores.config(app).flow.value.skipDuplicates)"))
        val made = body(repository, "contentsFor")
        assertEquals("its requests stop with the run's", 1, count(made, "{ s() || stop() }"))
        assertTrue("its own copies of the key and the code, which it wipes", count(made, "CloudKeys(master)") == 1 && count(made, "master.fill(0)") == 1 && count(made, "code = saved.code.copy()") == 1)
        assertEquals("the library's saved list, so only new parts of the list are fetched", 1, count(made, "SegmentCache(File(host.keep, RepoFiles.LIBRARY), stamp, host.log)"))
        val target = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/BucketBackupTarget.kt" }.second)
        assertTrue("released with the target however the run ends", target.substringAfter("override fun release() {").substringBefore("}").contains("contents?.close()"))
    }

    @Test
    fun theAppsDoorsOpenOnlyForAValidDestinationAndANewOneForEachClient() {
        // What a run's loaded key and code become when there is no door is RepositoryTest's ("no door to that place"): wiped.
        val doors = CloudSession.doors { _, _ -> true }
        val access = { BucketCredentials("id", "k") }
        assertNull("no policy for that host", doors.open(Destination("not a host", "bkt", "", "us-east-1"), access))
        val place = Destination("s3.us-west-004.backblazeb2.com", "bkt", "", "us-west-004")
        val one = doors.open(place, access)
        assertNotNull(one)
        assertNotSame("a cancel closes only its own client's connections", one, doors.open(place, access))
    }

    @Test
    fun aDebugHarnessCanPutDoorsOfItsOwnInPlaceAndNothingInTheAppsOwnCodeDoes() {
        // The rebuild drill (docs/REBUILD_DRILL.md) runs the real worker, setup and library against a local bucket on an emulator: its doors go in here.
        val access = { BucketCredentials("id", "k") }
        val place = Destination("s3.us-west-004.backblazeb2.com", "bkt", "", "us-west-004")
        val own = CloudSession.doors { _, _ -> true }.open(place, access)
        try {
            CloudSession.harnessDoors = { _ -> BucketDoors { to, _ -> own.takeIf { to == place } } }
            assertSame("the harness's doors are asked in place of the app's", own, CloudSession.doors { _, _ -> true }.open(place, access))
            assertNull(CloudSession.doors { _, _ -> true }.open(place.copy(bucket = "other"), access))
        } finally {
            CloudSession.harnessDoors = null
        }
        assertNotSame("without one the app's own doors answer", own, CloudSession.doors { _, _ -> true }.open(place, access))
        // Main code declares it and reads it once; only app/src/debug may set it.
        val named = SourceScan.files().filter { "harnessDoors" in SourceScan.code(it.second) }.map { it.first }
        assertEquals(listOf("backup/cloud/CloudStores.kt"), named)
        assertEquals("declared, read once in doors, and asked for by the engine's network", 3, count(session, "harnessDoors"))
        assertEquals(0, count(session, "harnessDoors ="))
        assertEquals(1, count(session, "@Volatile internal var harnessDoors: ((BucketConsent) -> BucketDoors)? = null"))
    }

    @Test
    fun theEnginesNetworkIsThePlainTransportAndAHarnessWithoutOneOfItsOwnReachesNone() {
        assertTrue(CloudSession.transports() is JdkTransport)
        assertNotSame("one for each client", CloudSession.transports(), CloudSession.transports())
        try {
            CloudSession.harnessDoors = { _ -> BucketDoors { _, _ -> null } }
            assertThrows("a harness that gave doors only never sends to the real network", IllegalStateException::class.java) { CloudSession.transports() }
            val own = object : BucketTransport {
                override fun send(request: BucketRequest) = throw AssertionError("not asked")
            }
            CloudSession.harnessTransports = { own }
            assertSame(own, CloudSession.transports())
        } finally {
            CloudSession.harnessDoors = null
            CloudSession.harnessTransports = null
        }
        val named = SourceScan.files().filter { "harnessTransports" in SourceScan.code(it.second) }.map { it.first }
        assertEquals(listOf("backup/cloud/CloudStores.kt"), named)
        assertEquals("declared, and read once", 2, count(session, "harnessTransports"))
        assertEquals(0, count(session, "harnessTransports ="))
    }

    @Test
    fun forgettingABucketAlsoClearsTheLedgerRowsOfItsTarget() {
        assertTrue(session.contains("targetId?.let { BackupStores.ledger(app).clear(it) }"))
        assertTrue(session.contains("BackupStores.ledger(context.applicationContext).clear(targetId)"))
        val entry = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue("the page passes the target it is forgetting", entry.contains("CloudStores.forget(context, cloudTarget)") || entry.contains("CloudStores.forgetNow(context, cloudTarget)"))
    }
}
