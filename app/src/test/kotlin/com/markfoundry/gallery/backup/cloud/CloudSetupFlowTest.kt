@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.BucketSetup
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CloudSetup
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.SetupKeepFailed
import com.markfoundry.sealedbucket.backup.cloud.SetupKeys
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.File
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The flow with the setup in Kotlin; [CloudSetupFlowRustTest] runs the same on the engine. */
open class CloudSetupFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    protected open val kotlin = true
    protected val rig by lazy { CloudRig(tmp.newFolder(), host = if (kotlin) CloudRig.ADDRESS else CloudRig.NAMED) }
    protected val secretsFile by lazy { File(tmp.newFolder(), "cloud-secrets.bin") }
    private val device = FakeDeviceKey()
    private var keystoreBroken = false
    private var ledgerFull = false
    private var keyLocked = false
    private var forgetEnd = CloudStores.ForgetEnd.DONE
    private var forgetWorks = true
    private var forgets = 0
    private var whileForgetting: () -> Unit = {}
    private var restoreStuck = false
    private var stopStuck = false
    private var backupStopped = false

    /** The phone's key, which can be made to fail the way the Keystore does (a `ProviderException`, which is not a `GeneralSecurityException`). */
    private val phoneKey = object : com.markfoundry.gallery.vault.DeviceKey {
        override fun seal(plain: ByteArray, ad: ByteArray): ByteArray = if (keystoreBroken) throw java.security.ProviderException("keystore") else device.seal(plain, ad)
        override fun open(sealed: ByteArray, ad: ByteArray): ByteArray = if (keyLocked) throw java.security.ProviderException("keystore") else device.open(sealed, ad)
        override fun delete() = device.delete()
    }
    /** The setup under test, over the phone's folder and key. */
    private fun setupOf(consent: BucketConsent): BucketSetup = CoreKit.setupOf(
        if (kotlin) {
            Host(secretsFile.parentFile, tmp.root, phoneKey, { to, access -> BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }, consent)
        } else {
            Host(secretsFile.parentFile, tmp.root, phoneKey, { _, _ -> error("no door is asked of a host with a network") }, consent, transports = rig::newTransport)
        },
    )

    /** Keys of zeros, as the setup under test can hold them; in Kotlin a short one too. */
    protected open fun emptyKeys(code: CloudCode): List<SetupKeys> = listOf(CoreKit.setupKeys(code, ByteArray(32)), CoreKit.setupKeys(code, ByteArray(31) { 1 }))

    protected val secrets by lazy { CloudSecrets(secretsFile, phoneKey) }
    private var forgotten = 0
    private val events = ArrayList<String>()
    private val ledgerCleared = ArrayList<String>()

    /** Each call of forgetSelections: the destination, whether the run was stopped by then, and whether nothing else was cleared yet. */
    private val selectionsForgotten = ArrayList<Triple<String, Boolean, Boolean>>()
    private var currentBucketId: String? = null
    private val kept = ArrayList<CloudConfig>()
    private val secretsWhenKept = ArrayList<String?>()
    private var whileStopping: () -> Unit = {}

    @After
    fun stop() = rig.close()

    private val flow by lazy {
        CloudSetupFlow(
            setupFor = ::setupOf,
            forgetLocal = {
                forgotten++
                events += "forget"
            },
            forgetLedger = {
                if (ledgerFull) throw com.markfoundry.sealedbucket.backup.LedgerFull()
                if (restoreStuck) throw RestoreDidNotStop()
                ledgerCleared += it
                events += "ledger"
            },
            forgetSelections = { selectionsForgotten += Triple(it, backupStopped, ledgerCleared.isEmpty() && forgotten == 0) },
            stopRun = {
                events += "stop"
                if (stopStuck) throw RestoreDidNotStop()
                backupStopped = true
                whileStopping()
            },
            currentBucket = { currentBucketId },
            keepChoices = {
                kept += it
                secretsWhenKept += secrets.load()?.targetId
            },
            forgetKey = { stillAsked ->
                forgets++
                whileForgetting()
                if (!stillAsked()) return@CloudSetupFlow CloudStores.ForgetEnd.KEPT
                if (forgetEnd == CloudStores.ForgetEnd.DONE && forgetWorks) secrets.clear()
                forgetEnd
            },
        )
    }

    private fun form(keyId: String = rig.server.credentials.keyId, secret: String = rig.server.credentials.secret) =
        CloudFormCheck.Ok(CloudConfig(CloudProvider.B2, rig.host, rig.server.region, rig.server.bucket, ""), keyId, secret)

    private fun writes() = rig.server.requests.filter { it.method != "GET" && it.method != "HEAD" }

    // ------------------------------------------------------------------------------------------------------------ form

    @Test
    fun aBackblazeFormGetsItsRegionFromTheHostAndAFolderNameWithASlash() {
        val ok = CloudFormCheck.check(CloudForm(CloudProvider.B2, "https://S3.EU-central-003.backblazeb2.com/", "", "my-photos", " 0123456789abcdef ", " secret-value ", "phone")) as CloudFormCheck.Ok
        assertEquals("s3.eu-central-003.backblazeb2.com", ok.config.host)
        assertEquals("eu-central-003", ok.config.region)
        assertEquals("phone/", ok.config.prefix)
        assertEquals("0123456789abcdef", ok.keyId)
        assertEquals("secret-value", ok.secret)
        assertFalse("consent is only given on its own sheet", ok.config.allowed)
        assertEquals("us-west-004", (CloudFormCheck.check(CloudForm(CloudProvider.B2, "s3.us-west-004.backblazeb2.com", "us-west-004", "my-photos", "a", "b")) as CloudFormCheck.Ok).config.region)
    }

    @Test
    fun everyFieldThatIsWrongSaysSoInPlainWordsAndNothingIsSentOrSaved() {
        val bad = CloudFormCheck.check(CloudForm(CloudProvider.B2, "192.168.1.5", "U S", "A", " ", "", "a/../b")) as CloudFormCheck.Problems
        assertEquals(setOf(CloudField.HOST, CloudField.REGION, CloudField.BUCKET, CloudField.KEY_ID, CloudField.SECRET, CloudField.PREFIX), bad.byField.keys)
        assertTrue(bad.byField.getValue(CloudField.HOST).contains("host name"))
        val hosts = listOf("", "http://x.example.com", "x.example.com:8080", "user@x.example.com", "localhost", "nodot", "a_b.example.com")
        for (h in hosts) assertTrue("$h was accepted", CloudFormCheck.check(CloudForm(CloudProvider.CUSTOM, h, "us-east-1", "my-photos", "a", "b")) is CloudFormCheck.Problems)
        assertTrue(CloudFormCheck.check(CloudForm(CloudProvider.CUSTOM, "s3.example.com", "", "my-photos", "a b", "c")) is CloudFormCheck.Problems)
    }

    // ------------------------------------------------------------------------------------------------------ consent first

    @Test
    fun withoutConsentNoRequestIsMadeAndTheWordsSayWhy() {
        val look = flow.look(form(), consent = false) as CloudSetupFlow.Look.Stop
        assertTrue(look.title, "Not allowed" in look.title)
        assertEquals(0, rig.server.requests.size)
    }

    // -------------------------------------------------------------------------------------------------------- a new one

    @Test
    fun aNewRepositoryIsMadeOnlyAfterTheLastFourAreTypedAndTheKeyObjectReadsBack() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        assertTrue("looking writes nothing", writes().isEmpty())
        val pending = flow.newCode(look)
        assertEquals(CloudSetupFlow.Finished.WrongLastFour, flow.finishNew(pending, "ZZZZ"))
        assertTrue("a wrong confirmation writes nothing", writes().isEmpty())
        assertFalse(secrets.exists())
        val done = flow.finishNew(pending, pending.code.lastFour.lowercase()) as CloudSetupFlow.Finished.Done
        assertTrue("the consent goes with the config", done.config.allowed)
        assertEquals(1, forgotten)
        assertEquals(listOf("k", "repo.json"), writes().map { it.key })
        val saved = secrets.load()!!
        assertEquals(rig.server.credentials.keyId, saved.keyId)
        assertEquals(pending.code.text, saved.code.text)
        assertArrayEquals(saved.master, CloudRepo.unwrapMaster(saved.code, rig.objectBytes("k")))
    }

    @Test
    fun aNewRepositoryIsKeptWithTheCodeCheckStillToDo() {
        val pending = flow.newCode(flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository)
        val done = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Done
        assertFalse("typing the last four from the screen is not the check: the page asks again from the user's own copy", done.config.codeConfirmed)
        assertFalse(kept.single().codeConfirmed)
    }

    @Test
    fun leavingBeforeTheConfirmationLeavesNothingInTheBucketOrOnThePhone() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        pending.discard()
        assertTrue(writes().isEmpty())
        assertTrue(rig.server.objects.isEmpty())
        assertFalse(secrets.exists())
        assertEquals(0, forgotten)
    }

    @Test
    fun aBackPressInTheMiddleOfCreatingNeverMakesARepositoryWithAZeroKey() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        // The exact interleaving: the page is left (Back) just as the confirm step asks the bucket whether the folder is still empty.
        rig.server.onRequest = { if (it.method == "GET" && it.key == "repo.json") pending.discard() }
        val result = flow.finishNew(pending, pending.code.lastFour)
        assertEquals(CloudSetupFlow.Finished.Cancelled, result)
        assertTrue("nothing is written after the cancel: ${writes()}", writes().isEmpty())
        assertTrue(rig.server.objects.isEmpty())
        assertFalse("no key is kept", secrets.exists())
        assertEquals(0, forgotten)
    }

    @Test
    fun aBackPressAfterTheKeyObjectWasWrittenWritesNoRepoJsonAndKeepsNothing() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        val text = pending.code.text
        rig.server.onRequest = { if (it.method == "PUT" && it.key == "k") pending.discard() }
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertEquals(listOf("k"), writes().map { it.key })
        assertFalse(rig.server.objects.containsKey("repo.json"))
        assertFalse(secrets.exists())
        // The key that went into the object was the real one under the real code (copies taken before the discard), never zeros.
        val real = (CloudCode.parse(text) as CloudCode.Parsed.Ok).code
        assertTrue(CloudRepo.unwrapMaster(real, rig.objectBytes("k")).any { it != 0.toByte() })
    }

    @Test
    fun aBackPressDuringTheLastWriteKeepsNothingOnThePhone() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        rig.server.onRequest = { if (it.method == "PUT" && it.key == "repo.json") pending.discard() }
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertFalse("the key is not kept for a page that is gone", secrets.exists())
        assertEquals("nothing on the phone is cleared either", 0, forgotten)
    }

    @Test
    fun aFailedConfirmCanBeTriedAgainWithTheSameKey() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        rig.server.inject(times = 1, fault = FakeS3Server.Fault.Status(403, "AccessDenied")) { it.method == "PUT" && it.key == "k" }
        assertTrue(flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Problem)
        assertFalse(secrets.exists())
        val done = flow.finishNew(pending, pending.code.lastFour)
        assertTrue("the key is still there for the second try: $done", done is CloudSetupFlow.Finished.Done)
        assertTrue(secrets.load()!!.master.any { it != 0.toByte() })
    }

    @Test
    fun aRepositoryWhoseKeyObjectWrapsZerosIsToldSoAndNeverKept() {
        // What an older version made when Back was pressed at the wrong moment: a key object around 32 zero bytes.
        rig.server.objects["repo.json"] = FakeS3Server.Stored(CloudRepo.repoJson(rig.code), emptyMap())
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, ByteArray(32)), emptyMap())
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        val r = flow.finishExisting(look, rig.code.text) as CloudSetupFlow.Finished.Problem
        assertTrue(r.title, "cannot be used" in r.title)
        assertFalse(secrets.exists())
        assertEquals(0, forgotten)
    }

    // ------------------------------------------------------------------- what an older destination left behind

    private val targetId get() = com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud(rig.host, rig.server.bucket, "")

    @Test
    fun aNewRepositoryClearsTheLedgerRowsOfItsPlaceAfterTheRunWasStopped() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        assertEquals(CloudSetupFlow.Finished.WrongLastFour, flow.finishNew(pending, "ZZZZ"))
        assertTrue("a mistyped confirmation changes nothing, and stops no run", events.isEmpty())
        flow.finishNew(pending, pending.code.lastFour)
        assertEquals(listOf(targetId), ledgerCleared)
        assertEquals("the run ends first, then the ledger, then the old records go (after the key was kept)", listOf("stop", "ledger", "forget"), events)
        assertEquals("the selections that waited for the place go after the run stopped and before anything is cleared", listOf(Triple(targetId, true, true)), selectionsForgotten)
    }

    @Test
    fun theSelectionsOfAPlaceAreForgottenWheneverItsLedgerOrItsRecordsAreClearedAndOnlyThen() {
        currentBucketId = targetId
        rig.writeRepo()
        // The phone holds this very key: the selections go exactly when something of the place was cleared.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, rig.master, targetId)
        assertTrue(flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals("cleared: ledger ${ledgerCleared.size}, records $forgotten", ledgerCleared.size + forgotten > 0, selectionsForgotten.isNotEmpty())
        // The phone holds another key: the ledger and the records of the place are cleared, and a file sent under the old key must not read as listed.
        selectionsForgotten.clear()
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, CloudRepo.newMaster(), targetId)
        flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text)
        assertEquals(listOf(Triple(targetId, true, true)), selectionsForgotten)
        // The phone holds this key for another place: the ledger's rows stay, the records of the bucket on this phone (its journal) go,
        // and with them the selections, or a file that was sent and not listed would read as listed from the empty journal.
        selectionsForgotten.clear()
        ledgerCleared.clear()
        val before = forgotten
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, rig.master, "cloud:elsewhere/bucket/")
        assertTrue(flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals("the ledger is kept", emptyList<String>(), ledgerCleared)
        assertEquals("the records go", before + 1, forgotten)
        assertEquals("after the run was stopped", listOf(targetId to true), selectionsForgotten.map { it.first to it.second })
    }

    @Test
    fun anExistingRepositoryKeepsItsLedgerOnlyWhenItsKeyIsTheOneThePhoneHolds() {
        currentBucketId = targetId
        rig.writeRepo()
        // The phone holds this very key (set up again after "stop using"): the rows are true.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, rig.master, targetId)
        val same = flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text)
        assertTrue(same is CloudSetupFlow.Finished.Done)
        assertEquals(emptyList<String>(), ledgerCleared)
        // The phone holds another key (another repository was there before): the rows belong to that one.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, CloudRepo.newMaster(), targetId)
        flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text)
        assertEquals(listOf(targetId), ledgerCleared)
        // The phone holds no key at all (a new phone, or a forgotten destination): nothing can be said to be true.
        ledgerCleared.clear()
        secretsFile.delete()
        flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text)
        assertEquals(listOf(targetId), ledgerCleared)
    }

    // ------------------------------------------------------------------------------ what keeping a destination may and may not lose

    @Test
    fun theNewKeyIsKeptBeforeTheOldJournalAndStateAreClearedAndBoundToItsDestination() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        assertTrue(flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Done)
        assertEquals("the run ends, the ledger's rows go, the key is kept, and only then the old journal", listOf("stop", "ledger", "forget"), events)
        assertEquals("the secrets say which destination they are for", targetId, secrets.load()!!.targetId)
    }

    @Test
    fun aLedgerThatCannotBeClearedEndsInWordsAndLosesNothing() {
        currentBucketId = targetId
        secrets.save("old-id", "old-secret", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/")
        val before = secretsFile.readBytes()
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        ledgerFull = true
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertTrue(r.title, "Could not keep" in r.title)
        assertArrayEquals("the old secrets are as they were", before, secretsFile.readBytes())
        assertEquals("the old journal and state are as they were", 0, forgotten)
        // Once there is room the setup is done again: the repository was made, so it is an existing one now, and the recovery code written down opens it.
        ledgerFull = false
        val again = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertTrue(flow.finishExisting(again, pending.code.text) is CloudSetupFlow.Finished.Done)
    }

    /** Review of 28 Dec: the page's stopRun refuses first (the restore stops before the backup), so the words claim no backup was stopped. */
    @Test
    fun aRestoreThatDidNotStopAtTheRunsStopSaysSoStopsNothingAndLosesNothing() {
        currentBucketId = targetId
        secrets.save("old-id", "old-secret", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/")
        val before = secretsFile.readBytes()
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        stopStuck = true
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertEquals(CloudSetupFlow.RESTORE_DID_NOT_STOP, r)
        assertTrue(r.body.startsWith("The restore did not stop. Try again."))
        assertFalse("nothing about space", r.body.contains("space"))
        assertFalse("and no backup was stopped", r.body.contains("backup that was running was stopped") || backupStopped)
        assertArrayEquals("the old secrets are as they were", before, secretsFile.readBytes())
        assertEquals("the old journal and state are as they were", 0, forgotten)
        assertTrue("no ledger row cleared", ledgerCleared.isEmpty())
        stopStuck = false
        val again = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertTrue("Try again works", flow.finishExisting(again, pending.code.text) is CloudSetupFlow.Finished.Done)
    }

    /** The ledger's own stop refusing after the run's stop: the backup was stopped by then, and the words say so. */
    @Test
    fun aRestoreThatDidNotStopAtTheLedgerSaysTheBackupWasStopped() {
        currentBucketId = targetId
        secrets.save("old-id", "old-secret", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/")
        val before = secretsFile.readBytes()
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        restoreStuck = true
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertEquals(CloudSetupFlow.RESTORE_DID_NOT_STOP_BACKUP_STOPPED, r)
        assertTrue(r.body.startsWith("The restore did not stop. Try again.") && r.body.contains("Back up now starts it again"))
        assertFalse(r.body.contains("space"))
        assertArrayEquals(before, secretsFile.readBytes())
        restoreStuck = false
    }

    @Test
    fun aKeepThatFailedCanBeConfirmedAgainWithTheSameRecoveryCode() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        ledgerFull = true
        assertTrue((flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem).title.contains("Could not keep"))
        ledgerFull = false
        // Create again: the repository was made by the first try, and it is this one.
        assertTrue("not 'this folder is not empty any more'", flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Done)
        assertArrayEquals(CoreKit.masterOf(pending.copies()!!), secrets.load()!!.master)
    }

    @Test
    fun aStepWhoseKeepFailedCanStillBeLeft() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        ledgerFull = true
        assertTrue(flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Problem)
        assertTrue("nothing was kept, so Back is not refused as if the commit had happened", look.attempt.cancel())
    }

    @Test
    fun aBackPressWhileTheBackupIsBeingEndedOrTheLedgerClearedIsRefusedAtOnceAndTheSetupFinishes() {
        val ending = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val blocking = CloudSetupFlow(
            setupFor = ::setupOf,
            forgetLocal = {},
            forgetLedger = {},
            stopRun = {
                events += "stop"
                ending.countDown()
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            },
        )
        val look = blocking.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = blocking.newCode(look)
        var finished: CloudSetupFlow.Finished? = null
        val worker = Thread { finished = blocking.finishNew(pending, pending.code.lastFour) }
        worker.start()
        assertTrue("the backup is being ended", ending.await(10, java.util.concurrent.TimeUnit.SECONDS))
        // The page's Back press, on the main thread: answered at once (the setup is about to finish), and never waits for the backup to end.
        var answered: Boolean? = null
        val back = Thread { answered = look.attempt.cancel() }
        back.start()
        back.join(3_000)
        assertFalse("Back waited for the end of the backup", back.isAlive)
        assertEquals(false, answered)
        release.countDown()
        worker.join(10_000)
        assertTrue("the setup was not cancelled after the user's backup was stopped", finished is CloudSetupFlow.Finished.Done)
    }

    // ------------------------------------------------------------------------------------- Change: another bucket is refused

    private fun idOfForm() = com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud(rig.host, rig.server.bucket, "")

    @Test
    fun aSetupForAnotherBucketIsRefusedWhileOneIsInUseWithTheWordsOfStopUsingAndTheSamePlaceIsNot() {
        currentBucketId = com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("other.example.com", "old-bucket", "")
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.Stop
        assertTrue(look.body, "Stop using first" in look.body && "only the recovery code you wrote down can open the old backup" in look.body && "key and recovery code" in look.body)
        assertEquals("the bucket was not asked", 0, rig.server.requests.size)
        assertEquals("nothing was kept, stopped or cleared", emptyList<String>(), events)
        assertTrue(kept.isEmpty() && secrets.load() == null)
        // New keys for the bucket that is in use: its key stays, nothing else is replaced.
        currentBucketId = idOfForm()
        assertTrue(flow.look(form(), consent = true) is CloudSetupFlow.Look.NewRepository)
        // No bucket is in use (a drive, or nothing): a setup is never refused.
        currentBucketId = null
        assertTrue(flow.look(form(), consent = true) is CloudSetupFlow.Look.NewRepository)
    }

    @Test
    fun aDestinationThatBecameAnotherBucketAfterTheTestIsRefusedBeforeAnythingIsWrittenOrKept() {
        currentBucketId = targetId
        val old = secrets.also { it.save("old-id", "old-secret", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/") }
        val before = secretsFile.readBytes()
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        currentBucketId = "cloud:old/place/"
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertTrue(r.body, "Stop using first" in r.body)
        assertArrayEquals("the old key and code are where they were", before, secretsFile.readBytes())
        assertTrue(old.load() != null)
        assertTrue("no repository was made in the new bucket", writes().isEmpty())
        assertEquals(emptyList<String>(), events)
        assertTrue(kept.isEmpty())
        // The same for a code typed for a backup that is already there.
        // A backup whose marker is missing: a setup that is kept writes the marker, and a setup that is refused must not.
        rig.writeRepo()
        rig.server.objects.remove("repo.json")
        currentBucketId = null
        val again = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertNull(again.check)
        currentBucketId = "cloud:old/place/"
        val writesBefore = writes().size
        val typed = flow.finishExisting(again, rig.code.text) as CloudSetupFlow.Finished.Problem
        assertTrue(typed.body, "Stop using first" in typed.body)
        assertEquals("nothing was written to the bucket for a setup that was refused", writesBefore, writes().size)
        assertFalse(rig.server.objects.containsKey("repo.json"))
        assertArrayEquals(before, secretsFile.readBytes())
        assertTrue(kept.isEmpty())
    }

    @Test
    fun aDestinationThatBecameAnotherBucketWhileTheRepositoryWasBeingMadeIsRefusedAtTheCommitAndKeepsNothing() {
        currentBucketId = targetId
        secrets.save("old-id", "old-secret", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/")
        val before = secretsFile.readBytes()
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        // Another screen chooses another bucket while the key object is being written: the commit looks again before it removes the old key.
        rig.server.onRequest = { if (it.method == "PUT" && it.key == "k") currentBucketId = "cloud:old/place/" }
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertTrue(r.body, "Stop using first" in r.body)
        assertArrayEquals(before, secretsFile.readBytes())
        assertEquals("the run was not stopped for a setup that kept nothing", emptyList<String>(), events)
        assertTrue(kept.isEmpty())
    }

    // --------------------------------------------------------------------- the choices are kept inside the commit

    @Test
    fun theChoicesAreKeptInsideTheCommitAfterTheSecretsSoAPageThatIsGoneInTheWaitCannotLeaveNewSecretsUnderTheOldDestination() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        val ending = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        // The page's coroutine is cancelled while the running backup is being stopped (it can take half a minute): a locale or font change, or leaving the page.
        whileStopping = {
            ending.countDown()
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        var result: CloudSetupFlow.Finished? = null
        kotlinx.coroutines.runBlocking {
            val page = launch(kotlinx.coroutines.Dispatchers.Default) {
                result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { flow.finishNew(pending, pending.code.lastFour) }
            }
            assertTrue(ending.await(10, java.util.concurrent.TimeUnit.SECONDS))
            page.cancel()
            release.countDown()
            page.join()
        }
        assertNull("the page never saw the answer", result)
        assertEquals("the new key was kept", idOfForm(), secrets.load()?.targetId)
        assertEquals("and the choices that go with it were kept by the commit itself, not by the page", listOf(form().config.withConsent(true)), kept)
        assertEquals("after the secrets: the choices never come first", listOf<String?>(idOfForm()), secretsWhenKept)
    }

    @Test
    fun aKeepThatFailsKeepsNoChoicesAndSaysTheRunWasStoppedAndBackUpNowStartsItAgain() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        keystoreBroken = true
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertTrue(r.title, "Could not keep" in r.title)
        assertTrue(r.body, "The backup that was running was stopped: Back up now starts it again." in r.body && "recovery code you wrote down opens this backup" in r.body)
        assertTrue("no choice was written: the old destination and the old secrets stay together", kept.isEmpty())
        assertTrue("the run was ended before the keep, so the words are true", events.contains("stop"))
    }

    @Test
    fun aKeyStoreThatFailsIsNeverBlamedOnSpaceAndAFullDiskIsNeverBlamedOnTheKeyStore() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        keystoreBroken = true
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertEquals(CloudSetupFlow.KEY_STORE_FAILED, r)
        assertFalse("freeing space does not mend a key store", "space" in r.body)
        assertTrue(r.body, "Restarting the phone may help" in r.body)
        assertFalse("a key that stays unreadable fails every setup: the words never promise that setting up again works", "set up again" in r.body)
        assertTrue("the words for a disk that is full stay about space", "Free up some space" in CloudSetupFlow.COULD_NOT_KEEP.body)
        assertEquals(CloudSetupFlow.COULD_NOT_KEEP, CloudSetupFlow.couldNotKeep(java.io.IOException("could not save the secrets")))
        assertEquals(CloudSetupFlow.KEY_STORE_FAILED, CloudSetupFlow.couldNotKeep(java.io.IOException("could not seal", java.security.KeyStoreException("unreadable"))))
    }

    @Test
    fun aSetupThatIsLeftBeforeItKeepsAnythingNeverEndsTheUsersBackup() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        assertTrue(look.attempt.cancel())
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertFalse("the backup was not stopped for a setup that kept nothing", events.contains("stop"))
    }

    @Test
    fun aKeystoreThatFailsEndsInWordsAndTheOldSecretsJournalAndStateStay() {
        currentBucketId = targetId
        secrets.save("old-id", "old-secret", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/")
        val before = secretsFile.readBytes()
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        keystoreBroken = true
        val r = flow.finishNew(pending, pending.code.lastFour) as CloudSetupFlow.Finished.Problem
        assertTrue(r.title, "Could not keep" in r.title)
        assertArrayEquals(before, secretsFile.readBytes())
        assertEquals("the journal that holds the entries of files already in a bucket was not deleted", 0, forgotten)
        assertFalse(events.contains("forget"))
    }

    @Test
    fun theSameKeyAtTheSamePlaceKeepsItsPendingEntriesAndItsUploadIdsAndAnyOtherDoesNot() {
        currentBucketId = targetId
        rig.writeRepo()
        fun existing() = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        // Set up again after "stop using" or on the same phone: the same repository at the same place. What the phone holds of it is still true.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, rig.master, targetId)
        assertTrue(flow.finishExisting(existing(), rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals("nothing local was cleared", emptyList<String>(), events.filter { it == "forget" || it == "ledger" })
        assertEquals(0, forgotten)
        // The same key at another folder: the records are stamped for the place, so they go; the ledger's rows are the new place's own and stay.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, rig.master, "cloud:somewhere/else/")
        assertTrue(flow.finishExisting(existing(), rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals(1, forgotten)
        assertEquals(emptyList<String>(), ledgerCleared)
        // Another key at this place: both go.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, CloudRepo.newMaster(), targetId)
        assertTrue(flow.finishExisting(existing(), rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals(2, forgotten)
        assertEquals(listOf(targetId), ledgerCleared)
        assertEquals("and the key that was kept is the bucket's", targetId, secrets.load()!!.targetId)
        assertArrayEquals(rig.master, secrets.load()!!.master)
    }

    @Test
    fun aSecretsFileFromAnEarlierBuildThatNamesNoPlaceKeepsItsJournalWhenSetUpAgainWithTheSameKey() {
        currentBucketId = targetId
        rig.writeRepo()
        // Rounds 1 and 2 wrote no destination in the secrets file.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, rig.master, "")
        val existing = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertTrue(flow.finishExisting(existing, rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals("the pending index entries of this phone are still true and stay", 0, forgotten)
        assertEquals(emptyList<String>(), ledgerCleared)
        assertEquals("and the file now names its place", targetId, secrets.load()!!.targetId)
        // Another key under such a file is another repository: its records go.
        secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, CloudRepo.newMaster(), "")
        val again = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertTrue(flow.finishExisting(again, rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals(1, forgotten)
    }

    @Test
    fun theWordsForAKeyOfZerosSayThatWhatWasUploadedIsReadableAndWhatToDo() {
        // A repository an older build left half made: its key object wraps 32 zero bytes, and files were sealed under what anyone can derive from that.
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, ByteArray(32)), emptyMap())
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        val problem = flow.finishExisting(look, rig.code.text) as CloudSetupFlow.Finished.Problem
        assertTrue(problem.body, "readable by anyone who can read your cloud" in problem.body && "Delete those objects" in problem.body && "set up a new backup" in problem.body)
        assertFalse("nothing was kept", secrets.exists())
    }

    @Test
    fun aKeyOfZerosIsNeverWrittenOrKeptAndIsAnAnswerNotAnException() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val code = flow.newCode(look).code
        for (keys in emptyKeys(code)) assertEquals(CloudSetup.Created.EmptyKey, look.attempt.setup.create(keys))
        assertTrue(writes().isEmpty())
    }

    @Test
    fun aSetupCutShortWhoseKeyObjectWrapsZerosIsToldSoAndWritesNoMarkerOrKeepsAnything() {
        // The same older-build leftover with no repo.json: finishing it must not try to write a marker for a key of zeros (that threw into the page).
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, ByteArray(32)), emptyMap())
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertNull(look.check)
        val r = flow.finishExisting(look, rig.code.text) as CloudSetupFlow.Finished.Problem
        assertTrue(r.title, "cannot be used" in r.title)
        assertTrue(r.body, "another" in r.body)
        assertTrue("no marker was written: ${writes()}", writes().isEmpty())
        assertFalse(secrets.exists())
        assertEquals(0, forgotten)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun aDiscardedSetupCannotBeConfirmedAtAll() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        pending.discard()
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertTrue(writes().isEmpty())
    }

    // ------------------------------------------------------------------------------------------- not here, and a wrong key

    @Test
    fun aFolderThatHoldsFilesIsNotMadeIntoABackupAndTheWordsSayWhatToDo() {
        rig.server.objects["holiday.jpg"] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        val stop = flow.look(form(), consent = true) as CloudSetupFlow.Look.Stop
        assertTrue(stop.title, "already holds files" in stop.title)
        assertTrue(stop.body, "Folder" in stop.body)
        assertTrue(writes().isEmpty())
    }

    @Test
    fun aWrongKeyIsToldAsTheKeyAndNothingIsWritten() {
        val stop = flow.look(form(secret = "wrong" + "secretvalue"), consent = true) as CloudSetupFlow.Look.Stop
        assertTrue(stop.title, "refused the key" in stop.title)
        assertTrue(writes().isEmpty())
    }

    // --------------------------------------------------------------------------------------------------------- existing

    @Test
    fun anExistingBackupOpensWithItsCodeAndAWrongOrAVaultCodeIsToldApart() {
        rig.writeRepo()
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertEquals(CloudRepo.check(rig.code), look.check)
        val vault = flow.finishExisting(look, RecoveryCode.generate().text) as CloudSetupFlow.Finished.WrongCode
        assertTrue(vault.message, "Vault" in vault.message)
        val other = flow.finishExisting(look, CoreKit.newCode().text) as CloudSetupFlow.Finished.WrongCode
        assertTrue(other.message, "not the recovery code" in other.message)
        assertTrue((flow.finishExisting(look, "ABC") as CloudSetupFlow.Finished.WrongCode).message.contains("32"))
        assertTrue((flow.finishExisting(look, rig.code.text.dropLast(1) + (if (rig.code.text.last() == 'A') "B" else "A")) as CloudSetupFlow.Finished.WrongCode).message.contains("wrong"))
        assertTrue("nothing was kept or written", !secrets.exists() && writes().isEmpty())
        val done = flow.finishExisting(look, rig.code.text.lowercase().replace("-", " ")) as CloudSetupFlow.Finished.Done
        assertTrue(done.config.allowed)
        assertArrayEquals(rig.master, secrets.load()!!.master)
        assertTrue("an existing backup is not written to", writes().isEmpty())
    }

    @Test
    fun anExistingBackupOpenedByItsWholeCodeIsKeptWithTheCodeCheckDone() {
        rig.writeRepo()
        val done = flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text) as CloudSetupFlow.Finished.Done
        assertTrue("the user just typed all of the code", done.config.codeConfirmed)
        assertTrue(kept.single().codeConfirmed)
    }

    @Test
    fun aSetupThatWasCutShortIsFinishedWithItsOwnCodeAndWritesTheMarkerLast() {
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, rig.master), emptyMap())
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertNull(look.check)
        assertTrue(flow.finishExisting(look, CoreKit.newCode().text) is CloudSetupFlow.Finished.WrongCode)
        assertTrue(writes().isEmpty())
        assertTrue(flow.finishExisting(look, rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals(listOf("repo.json"), writes().map { it.key })
    }

    @Test
    fun aRepositoryWhoseMarkerWasDeletedIsOpenedWithItsCodeAndOnlyTheMarkerIsWritten() {
        rig.writeRepo()
        rig.server.objects.remove("repo.json")
        rig.server.objects["o/" + "a".repeat(64)] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        rig.server.objects["x/" + "b".repeat(32)] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        assertNull(look.check)
        assertTrue(flow.finishExisting(look, CoreKit.newCode().text) is CloudSetupFlow.Finished.WrongCode)
        assertTrue(writes().isEmpty())
        assertTrue(flow.finishExisting(look, rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals(listOf("repo.json"), writes().map { it.key })
        assertArrayEquals(rig.master, secrets.load()!!.master)
    }

    @Test
    fun aFormNeverPrintsTheApplicationKeyOrTheKeyId() {
        val typedId = listOf("ab", "12", "cd").joinToString("")
        val typedKey = listOf("xy", "98", "zw").joinToString("")
        val shown = CloudForm(host = "s3.example.com", bucket = "b", keyId = typedId, secret = typedKey).toString()
        assertFalse(shown.contains(typedId))
        assertFalse(shown.contains(typedKey))
        assertTrue("the rest still helps a person reading a log", shown.contains("s3.example.com") && shown.contains("bucket=b"))
    }

    @Test
    fun aFolderNamedLikeTheBackupsOwnTopLevelNamesIsRefusedAndOthersAreNot() {
        fun problem(prefix: String) = (CloudFormCheck.check(CloudForm(host = "s3.example.com", region = "r1", bucket = "bkt", keyId = "id", secret = "sk", prefix = prefix)) as? CloudFormCheck.Problems)?.byField?.get(CloudField.PREFIX)
        for (name in listOf("o", "t/", "/x/", "k", "s", "repo.json", "o/phone", "k/a/b", "phone/o/", "phone/s/", "a/s/b", "a/repo.json", "a/b/x", "phone/k/photos")) assertTrue("$name is refused in the form with words", problem(name)?.contains("Choose another folder name") == true)
        // The share manifests' folder (sealed-bucket/spec/WEB_SHARING.md section 3) is named in the words with the others.
        assertTrue(problem("s")!!.contains("o, t, x, k, s, repo.json"))
        for (name in listOf("", "phone", "O", "S", "other", "tt/", "xk", "ss", "phone/photos/", "repo.json2", "a/ox/b", "a/shares/b")) assertNull("$name is a fine folder", problem(name))
    }

    // ------------------------------------------------------------------------ a key file that is there and does not open

    /** A key of another backup, kept here and opened by this phone; its bytes. */
    private fun anotherKeyIsKept(): ByteArray {
        secrets.save("old-id", "old-value", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/")
        return secretsFile.readBytes()
    }

    private fun assertNothingWasDone(before: ByteArray) {
        assertArrayEquals("the key file is as it was", before, secretsFile.readBytes())
        assertTrue("nothing was cleared or kept", ledgerCleared.isEmpty() && selectionsForgotten.isEmpty() && forgotten == 0 && kept.isEmpty())
    }

    @Test
    fun aKeyThatDoesNotOpenStopsTheSetupBeforeAnyRequestAndThePageOffersStopUsingOnlyWithNoDestinationSaved() {
        val before = anotherKeyIsKept()
        keyLocked = true
        val stop = flow.look(form(), consent = true) as CloudSetupFlow.Look.Stop
        assertEquals(CloudSetupFlow.KEY_UNREADABLE, stop)
        assertTrue(stop.stopUsing == CloudSetupFlow.LeftKey.UNREADABLE && "restart the phone" in stop.body && "Stop using" in stop.body)
        currentBucketId = targetId
        val inUse = flow.look(form(), consent = true) as CloudSetupFlow.Look.Stop
        assertNull("the Back up page's own Stop using is there to press", inUse.stopUsing)
        assertTrue(inUse.body, "use Stop using first" in inUse.body)
        assertEquals(0, rig.server.requests.size)
        assertNothingWasDone(before)
        // The fault passed: the setup goes on.
        keyLocked = false
        assertTrue(flow.look(form(), consent = true) is CloudSetupFlow.Look.NewRepository)
    }

    @Test
    fun aKeyThatStopsOpeningBeforeTheConfirmMakesNothingInTheCloudAndChangesNothing() {
        currentBucketId = targetId
        val before = anotherKeyIsKept()
        val pending = flow.newCode(flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository)
        keyLocked = true
        assertEquals(CloudSetupFlow.KEY_UNREADABLE_NOTHING_DONE, flow.finishNew(pending, pending.code.lastFour))
        assertTrue("no repository was made", writes().isEmpty())
        assertEquals("and no run was stopped", emptyList<String>(), events)
        assertNothingWasDone(before)
        keyLocked = false
        assertTrue("the same confirm works once it opens", flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Done)
    }

    @Test
    fun aKeyThatStopsOpeningBeforeACodeIsAcceptedWritesNoMarker() {
        val before = anotherKeyIsKept()
        rig.writeRepo()
        rig.server.objects.remove("repo.json")
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        keyLocked = true
        assertEquals(CloudSetupFlow.KEY_UNREADABLE_NOTHING_DONE, flow.finishExisting(look, rig.code.text))
        assertTrue(writes().isEmpty())
        assertEquals(emptyList<String>(), events)
        assertNothingWasDone(before)
    }

    /** The second ask: it opened when the setup was confirmed, and not once the run was stopped. */
    @Test
    fun aKeyThatStopsOpeningWhileTheRunIsStoppedClearsNothingAndKeepsNothing() {
        currentBucketId = targetId
        val before = anotherKeyIsKept()
        rig.writeRepo()
        whileStopping = { keyLocked = true }
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        val r = flow.finishExisting(look, rig.code.text) as CloudSetupFlow.Finished.Problem
        assertEquals(CloudSetupFlow.KEY_UNREADABLE_BACKUP_STOPPED, r)
        assertTrue(r.body, "the new one was not kept" in r.body && "Back up now starts it again" in r.body)
        assertEquals(listOf("stop"), events)
        assertNothingWasDone(before)
        assertTrue("and Back works", look.attempt.cancel())
        // The same for a new one.
        keyLocked = false
        rig.server.objects.clear()
        val pending = flow.newCode(flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository)
        assertEquals(CloudSetupFlow.KEY_UNREADABLE_BACKUP_STOPPED, flow.finishNew(pending, pending.code.lastFour))
        assertNothingWasDone(before)
    }

    @Test
    fun everyReasonAKeepFailsHasItsOwnWords() {
        val said = SetupKeepFailed.Why.entries.associateWith { CloudSetupFlow.couldNotKeep(SetupKeepFailed(it)) }
        assertEquals(CloudSetupFlow.KEY_STORE_FAILED, said[SetupKeepFailed.Why.KEY_STORE])
        assertEquals(CloudSetupFlow.COULD_NOT_KEEP, said[SetupKeepFailed.Why.FULL])
        for (why in SetupKeepFailed.Why.entries - SetupKeepFailed.Why.FULL) assertFalse("$why is not about room", "space" in said.getValue(why).body)
        assertEquals(CloudSetupFlow.KEY_UNREADABLE_BACKUP_STOPPED, said[SetupKeepFailed.Why.UNREADABLE])
        assertEquals(CloudSetupFlow.SETUP_TOO_OLD, said[SetupKeepFailed.Why.FORGOTTEN])
    }

    @Test
    fun stopUsingRemovesAKeyThatDoesNotOpenOnlyWithNoDestinationAndOnlyWhileItDoesNotOpen() {
        val unreadable = CloudSetupFlow.LeftKey.UNREADABLE
        val before = anotherKeyIsKept()
        assertEquals("one that opens by now is kept", CloudSetupFlow.KEY_OPENS_AGAIN, flow.stopUsing(unreadable))
        keyLocked = true
        currentBucketId = targetId
        assertEquals(CloudSetupFlow.KEY_UNREADABLE_IN_USE, flow.stopUsing(unreadable))
        currentBucketId = null
        assertEquals(0, forgets)
        // Refused by what runs: nothing is removed, and it can be asked again.
        for (end in CloudStores.ForgetEnd.entries - CloudStores.ForgetEnd.DONE) {
            forgetEnd = end
            val r = flow.stopUsing(unreadable)
            assertTrue("$end: ${r.title}", "not removed" in r.title)
            assertEquals("$end", if (end == CloudStores.ForgetEnd.UNAVAILABLE) null else unreadable, r.stopUsing)
            assertArrayEquals(before, secretsFile.readBytes())
        }
        forgetEnd = CloudStores.ForgetEnd.DONE
        forgetWorks = false
        assertTrue("a delete that failed is not said to be done", "not removed" in flow.stopUsing(unreadable).title)
        forgetWorks = true
        assertEquals(CloudSetupFlow.KEY_FORGOTTEN, flow.stopUsing(unreadable))
        assertFalse(secrets.exists())
        assertEquals("no request", 0, rig.server.requests.size)
        // And the phone can be set up again.
        val pending = flow.newCode(flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository)
        assertTrue(flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Done)
    }

    /** The restore and the deletes are waited for first, up to a minute: a key that opens by then stays. */
    @Test
    fun aKeyThatOpensAgainWhileStopUsingWaitsIsNotRemoved() {
        val before = anotherKeyIsKept()
        keyLocked = true
        whileForgetting = { keyLocked = false }
        assertEquals(CloudSetupFlow.KEY_OPENS_AGAIN, flow.stopUsing(CloudSetupFlow.LeftKey.UNREADABLE))
        assertEquals("it was asked while it did not open", 1, forgets)
        assertArrayEquals(before, secretsFile.readBytes())
        // And a destination saved meanwhile is the Back up page's to leave.
        keyLocked = true
        whileForgetting = { currentBucketId = targetId }
        assertEquals(CloudSetupFlow.KEY_UNREADABLE_IN_USE, flow.stopUsing(CloudSetupFlow.LeftKey.UNREADABLE))
        assertArrayEquals(before, secretsFile.readBytes())
    }

    // --------------------------------------------------------- a key that opens, of another backup, and no destination saved

    @Test
    fun aKeyOfAnotherBackupIsNeverReplacedWithoutAskingWhenNoDestinationIsSaved() {
        val before = anotherKeyIsKept()
        // A new backup: asked before a new code is shown.
        val stop = flow.look(form(), consent = true) as CloudSetupFlow.Look.Stop
        assertEquals(CloudSetupFlow.KEY_OF_ANOTHER, stop)
        assertEquals(CloudSetupFlow.LeftKey.ANOTHER, stop.stopUsing)
        assertTrue(stop.body, "only the recovery code you wrote down could open that backup" in stop.body && "Stop using" in stop.body)
        // One that is there, its marker missing: asked once its code has opened it, before the marker is written.
        rig.writeRepo()
        rig.server.objects.remove("repo.json")
        fun refused() {
            val r = flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text) as CloudSetupFlow.Finished.Problem
            assertEquals(CloudSetupFlow.KEY_OF_ANOTHER.title to CloudSetupFlow.LeftKey.ANOTHER, r.title to r.stopUsing)
        }
        refused()
        assertTrue(writes().isEmpty())
        assertEquals(emptyList<String>(), events)
        assertNothingWasDone(before)
        // This very key, kept for another place.
        secrets.save("old-id", "old-value", rig.code, rig.master, "cloud:old/place/")
        val moved = secretsFile.readBytes()
        refused()
        assertNothingWasDone(moved)
        // Stop using removes it after the user's word, and the setup goes on.
        assertEquals(CloudSetupFlow.KEY_FORGOTTEN, flow.stopUsing(CloudSetupFlow.LeftKey.ANOTHER))
        assertTrue(flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text) is CloudSetupFlow.Finished.Done)
    }

    /** A setup cut off between its key and its choices is done again at the same place: that key is its own, and nothing is asked. */
    @Test
    fun theSameKeyAtTheSamePlaceIsNotAskedAboutWhenNoDestinationIsSaved() {
        rig.writeRepo()
        for (place in listOf(targetId, "")) {
            secrets.save(rig.server.credentials.keyId, rig.server.credentials.secret, rig.code, rig.master, place)
            assertTrue("[$place]", flow.finishExisting(flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository, rig.code.text) is CloudSetupFlow.Finished.Done)
        }
    }

    @Test
    fun aDestinationThatIsLostWhileTheRunIsStoppedStillKeepsTheOtherKey() {
        val before = anotherKeyIsKept()
        currentBucketId = targetId
        val pending = flow.newCode(flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository)
        whileStopping = { currentBucketId = null }
        assertEquals(CloudSetupFlow.KEY_OF_ANOTHER_BACKUP_STOPPED, flow.finishNew(pending, pending.code.lastFour))
        assertNothingWasDone(before)
    }
}
