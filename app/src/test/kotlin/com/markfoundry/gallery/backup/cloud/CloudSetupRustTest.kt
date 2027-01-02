@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.BucketSetup
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.SetupAttempt
import com.markfoundry.sealedbucket.backup.cloud.SetupKeys
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.FakeS3Server
import org.junit.Assert.assertEquals
import org.junit.Test

// The setup flow's tests with the Rust engine's setup, over the same fake cloud and the same phone key.

class CloudSetupFlowRustTest : CloudSetupFlowTest() {
    override val kotlin = false

    /** No host can hand the engine a key: a place whose key object wraps zeros does. */
    override fun emptyKeys(code: CloudCode): List<SetupKeys> = CloudRig(tmp.newFolder(), host = CloudRig.NAMED).use { other ->
        other.server.objects["k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(other.code, ByteArray(32)), emptyMap())
        val setup = BucketSetup(Host(tmp.newFolder(), tmp.newFolder(), com.markfoundry.gallery.vault.FakeDeviceKey(), { _, _ -> null }, { _, _ -> true }, transports = other::newTransport))
        val a = checkNotNull(setup.attempt(Destination(other.host, other.server.bucket, "", other.server.region), other.server.credentials) { false })
        listOf((a.open(other.code) as SetupAttempt.Opened.Ok).keys)
    }
}

class CloudSetupCancelRustTest : CloudSetupCancelTest() {
    override val kotlin = false
}

class CloudSetupKeysRustTest : CloudSetupKeysTest() {
    override val kotlin = false

    override fun setupOf(consent: BucketConsent): BucketSetup = Watched(
        BucketSetup(
            Host(keep, tmp.root, device, { _, _ -> null }, consent, transports = {
                val network = rig.newTransport()
                object : BucketTransport {
                    override fun send(request: BucketRequest) = network.send(request)

                    override fun cancelAll() {
                        network.cancelAll()
                        if (closeFails) throw IllegalStateException("a close that fails")
                    }
                }
            }),
        ),
        made,
    )

    /** A close that fails is this side's, and has nothing more to stop: the engine's port drops it, so the page is never told. */
    @Test
    override fun aDiscardWhoseCloseThrowsStillZeroesTheKeysAndHandsOutNoCopy() {
        closeFails = true
        val (pending, _) = newPending()
        pending.discard()
        assertWiped("a close that throws")
        assertEquals(CloudSetupFlow.Finished.Cancelled, flow.finishNew(pending, pending.code.lastFour))
        assertEquals("no copy of what was discarded", 1, made.size)
    }

    /** [inner], with every key it makes or copies in [made]. */
    private class Watched(private val inner: BucketSetup, private val made: MutableList<SetupKeys>) : BucketSetup by inner {
        override fun attempt(to: Destination, credentials: BucketCredentials, stop: () -> Boolean): SetupAttempt? = inner.attempt(to, credentials, stop)?.let { a ->
            object : SetupAttempt by a {
                override fun newKeys(): SetupKeys = Keys(a.newKeys(), made)

                override fun open(code: CloudCode): SetupAttempt.Opened = a.open(code).let { if (it is SetupAttempt.Opened.Ok) SetupAttempt.Opened.Ok(Keys(it.keys, made)) else it }

                override fun create(keys: SetupKeys, live: () -> Boolean) = a.create((keys as Keys).own, live)

                override fun writeMarker(keys: SetupKeys, live: () -> Boolean) = a.writeMarker((keys as Keys).own, live)

                override fun heldBefore(keys: SetupKeys) = a.heldBefore((keys as Keys).own)

                override fun keep(keys: SetupKeys) = a.keep((keys as Keys).own)
            }
        }
    }

    private class Keys(val own: SetupKeys, private val made: MutableList<SetupKeys>) : SetupKeys by own {
        init {
            made += own
        }

        override fun copy(): SetupKeys? = own.copy()?.let { Keys(it, made) }
    }
}
