@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.BucketSetup
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.SetupKeys
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketDoor
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The setup holds the recovery code and the master key only as the package's [SetupKeys]: whatever way a step ends (done, refused, a Back press,
 * a port that throws), every copy a step took and every key a backup opened to is zeroed when the step returns, and the code shown on the page
 * goes when the page discards it.
 * Kotlin's setup here; [CloudSetupKeysRustTest] runs the same on the engine.
 */
open class CloudSetupKeysTest {
    protected open val kotlin = true
    @get:Rule val tmp = TemporaryFolder()
    protected val rig by lazy { CloudRig(tmp.newFolder(), host = if (kotlin) CloudRig.ADDRESS else CloudRig.NAMED) }
    protected val keep by lazy { tmp.newFolder() }
    protected val device = FakeDeviceKey()
    protected val made = ArrayList<SetupKeys>()
    private val loads = ArrayList<Pair<ByteArray, CloudCode>>()
    private var ledger: () -> Unit = {}
    private var stopRun: () -> Unit = {}
    protected var closeFails = false

    @After
    fun stop() = rig.close()

    protected open fun setupOf(consent: BucketConsent): BucketSetup {
        val doors = BucketDoors { to, access ->
            val gateway = BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region)
            if (!closeFails) gateway else object : BucketDoor by gateway {
                override fun cancel() {
                    throw IllegalStateException("a close that fails")
                }
            }
        }
        return CoreKit.watchedSetup(Host(keep, tmp.root, device, doors, consent), made, loads)
    }

    /** How often the saved file was read: the engine reads it on its side, where no test sees it. */
    private fun loaded(times: Int) = if (kotlin) times else 0

    protected val flow by lazy {
        CloudSetupFlow(
            setupFor = ::setupOf,
            forgetLocal = {},
            forgetLedger = { ledger() },
            stopRun = { stopRun() },
            // This place is the destination: with none saved, a key of another backup is asked about first.
            currentBucket = { com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud(rig.host, rig.server.bucket, "") },
        )
    }

    private fun form() = CloudFormCheck.Ok(CloudConfig(CloudProvider.B2, rig.host, rig.server.region, rig.server.bucket, ""), rig.server.credentials.keyId, rig.server.credentials.secret)

    private fun zero(bytes: ByteArray) = bytes.all { it == 0.toByte() }

    private fun discarded(keys: SetupKeys) = zero(CoreKit.masterOf(keys)) && zero(CoreKit.codeBytes(keys.code))

    /** Every key the setup handed out is zeroed, but [shown] (the code still on the page); and every saved file it read to compare. */
    protected fun assertWiped(what: String, shown: SetupKeys? = null) {
        assertTrue("$what: keys were made", made.isNotEmpty())
        for (k in made) if (k !== shown) assertTrue("$what: a key a step held is zeroed", discarded(k))
        if (shown != null) assertTrue("$what: the code on the page stays until it goes", !discarded(shown))
        for ((master, code) in loads) assertTrue("$what: the saved secrets read to compare", zero(master) && zero(CoreKit.codeBytes(code)))
    }

    protected fun newPending(): Pair<CloudSetupFlow.Pending, SetupKeys> {
        made.clear()
        val pending = flow.newCode(flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository)
        return pending to made.single()
    }

    @Test
    fun aNewRepositoryZeroesTheCopyOfEveryStepWhateverWayItEnds() {
        // Mistyped, then a full phone, then a port that throws, then done.
        val (pending, shown) = newPending()
        assertEquals(CloudSetupFlow.Finished.WrongLastFour, flow.finishNew(pending, "ZZZZ"))
        assertEquals("a mistyped confirmation copies nothing", 1, made.size)
        ledger = { throw com.markfoundry.sealedbucket.backup.LedgerFull() }
        assertTrue(flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Problem)
        assertWiped("a ledger with no room", shown)
        ledger = { throw IllegalStateException("a port that fails") }
        try {
            flow.finishNew(pending, pending.code.lastFour)
            fail("the port's failure goes to the caller")
        } catch (_: IllegalStateException) {
        }
        assertWiped("a port that throws", shown)
        stopRun = { throw IllegalStateException("a stop that fails") }
        try {
            flow.finishNew(pending, pending.code.lastFour)
            fail("the port's failure goes to the caller")
        } catch (_: IllegalStateException) {
        }
        assertWiped("a run's stop that throws", shown)
        ledger = {}
        stopRun = {}
        assertTrue(flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Done)
        assertEquals("one copy for each confirm", 5, made.size)
        assertWiped("done", shown)
        pending.discard()
        assertWiped("the page went")
    }

    @Test
    fun aBackPressWhileTheKeyObjectIsWrittenZeroesTheStepsCopy() {
        val (pending, shown) = newPending()
        rig.server.onRequest = { if (it.method == "PUT" && it.key == "k") pending.attempt.cancel() }
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertEquals(2, made.size)
        assertWiped("Back during the write", shown)
        pending.discard()
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertEquals("a discarded setup gives no copy", 2, made.size)
        assertWiped("the page went")
    }

    @Test
    open fun aDiscardWhoseCloseThrowsStillZeroesTheKeysAndHandsOutNoCopy() {
        closeFails = true
        val (pending, _) = newPending()
        try {
            pending.discard()
            fail("the close's failure goes to the caller")
        } catch (_: IllegalStateException) {
        }
        assertWiped("a close that throws")
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertEquals("no copy of what was discarded", 1, made.size)
    }

    @Test
    fun anExistingBackupZeroesTheKeyItOpenedToAndTheSavedSecretsItComparedWhateverWayItEnds() {
        rig.writeRepo()
        CloudSecrets(File(keep, "cloud-secrets.bin"), device).save("old-id", "old-key", CoreKit.newCode(), CloudRepo.newMaster(), "cloud:old/place/")
        fun existing() = flow.look(form(), consent = true) as CloudSetupFlow.Look.ExistingRepository
        // Another key was kept here, so the ledger is cleared: a port that throws there.
        ledger = { throw IllegalStateException("a port that fails") }
        try {
            flow.finishExisting(existing(), rig.code.text)
            fail("the port's failure goes to the caller")
        } catch (_: IllegalStateException) {
        }
        // Compared twice: before the marker is written, and again right before anything is cleared (a key file that opened may not any more).
        assertEquals("the key it opened to, and the saved secrets it compared", 1 to loaded(2), made.size to loads.size)
        assertWiped("a port that throws")
        ledger = {}
        assertTrue(flow.finishExisting(existing(), rig.code.text) is CloudSetupFlow.Finished.Done)
        assertEquals(2 to loaded(4), made.size to loads.size)
        assertWiped("done")
        // A key object that wraps zeros: refused before anything is compared.
        rig.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(rig.code, ByteArray(32)), emptyMap())
        assertTrue(flow.finishExisting(existing(), rig.code.text) is CloudSetupFlow.Finished.Problem)
        assertEquals(3 to loaded(4), made.size to loads.size)
        assertWiped("a key of zeros")
    }
}
