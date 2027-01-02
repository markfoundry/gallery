@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.BucketSetup
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.S3Client
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.JdkTransport
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import java.io.File
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Back on the setup page ends the setup that is running: the connection that waits for a slow bucket is closed, nothing more is written and
 * nothing is kept, and a Stop that lands in the middle of a body on the last try is a Stop (never a broken connection that trips the breaker).
 * The setup is Kotlin's here; [CloudSetupCancelRustTest] runs the same on the engine.
 */
open class CloudSetupCancelTest {
    protected open val kotlin = true
    @get:Rule val tmp = TemporaryFolder()
    private val rig by lazy { CloudRig(tmp.newFolder(), host = if (kotlin) CloudRig.ADDRESS else CloudRig.NAMED) }
    private val secretsFile by lazy { File(tmp.newFolder(), "cloud-secrets.bin") }
    private val device = FakeDeviceKey()
    private val secrets by lazy { CloudSecrets(secretsFile, device) }
    private var forgotten = 0
    private var inCommit: (() -> Unit)? = null

    @After
    fun stop() = rig.close()

    private val flow by lazy {
        CloudSetupFlow(
            setupFor = { consent ->
                BucketSetup(
                    if (!kotlin) Host(secretsFile.parentFile, tmp.root, device, { _, _ -> null }, consent, transports = rig::newTransport) else Host(secretsFile.parentFile, tmp.root, device, { to, access -> BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port), LoopbackNet.transport(), consent, access, to.region) }, consent),
                )
            },
            forgetLocal = { forgotten++ },
            forgetLedger = { inCommit?.invoke() },
        )
    }

    private fun form() = CloudFormCheck.Ok(CloudConfig(CloudProvider.B2, rig.host, rig.server.region, rig.server.bucket, ""), rig.server.credentials.keyId, rig.server.credentials.secret)

    /** Runs [block] on another thread; the answer and how long it took are read after [wait]. */
    private class Running<T>(block: () -> T) {
        private val result = AtomicReference<Any?>()
        private val thread = Thread { result.set(block()) }.also { it.isDaemon = true; it.start() }
        fun finished(ms: Long): Boolean = thread.join(ms).let { !thread.isAlive }

        @Suppress("UNCHECKED_CAST")
        val value: T get() = result.get() as T
    }

    private fun waitUntil(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("never happened: $what")
            Thread.sleep(10)
        }
    }

    // ---------------------------------------------------------------------------------------------------------------------- Test connection

    @Test
    fun backWhileTheBucketIsSlowToAnswerClosesTheConnectionAndTheLookEndsAtOnce() {
        rig.server.inject(times = 100, fault = FakeS3Server.Fault.Slow(20_000)) { true }
        val cancel = CloudSetupFlow.Cancel()
        val looking = Running { flow.look(form(), consent = true, cancel = cancel) }
        waitUntil("the bucket was asked") { rig.server.requests.isNotEmpty() }
        assertTrue("nothing has answered yet", !looking.finished(50))
        assertTrue(cancel.cancel())
        assertTrue("the look ended without waiting for the bucket", looking.finished(3_000))
        assertTrue(looking.value is CloudSetupFlow.Look.Stop)
        assertEquals("one request, never asked again after Back", 1, rig.server.requests.size)
        assertTrue(rig.server.objects.isEmpty())
    }

    @Test
    fun aLookThatIsCancelledBeforeItStartsAsksTheBucketNothing() {
        val cancel = CloudSetupFlow.Cancel()
        cancel.cancel()
        assertTrue(flow.look(form(), consent = true, cancel = cancel) is CloudSetupFlow.Look.Stop)
        assertTrue(rig.server.requests.isEmpty())
    }

    // ---------------------------------------------------------------------------------------------------------------------- the steps after it

    @Test
    fun backWhileTheKeyObjectIsBeingWrittenClosesTheConnectionAndKeepsNothing() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        rig.server.inject(times = 100, fault = FakeS3Server.Fault.Slow(20_000)) { it.method == "PUT" && it.key == "k" }
        val making = Running { flow.finishNew(pending, pending.code.lastFour) }
        waitUntil("the key object was being written") { rig.server.requests.any { it.method == "PUT" && it.key == "k" } }
        assertTrue("nothing was kept yet, so Back may end it", look.attempt.cancel())
        assertTrue(making.finished(3_000))
        assertEquals(CloudSetupFlow.Finished.Cancelled, making.value)
        assertFalse(rig.server.objects.containsKey("repo.json"))
        assertFalse(secrets.exists())
        assertEquals(0, forgotten)
    }

    @Test
    fun backOnceTheSetupBeganToKeepWhatItMadeIsRefusedSoItIsNeverHalfKept() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        var answered: Boolean? = null
        inCommit = { answered = look.attempt.cancel() }
        val done = flow.finishNew(pending, pending.code.lastFour)
        assertEquals("Back is told to wait", false, answered)
        assertTrue("the setup finished: $done", done is CloudSetupFlow.Finished.Done)
        assertTrue(secrets.exists())
    }

    @Test
    fun aDiscardWhileTheSetupKeepsItsSecretsNeitherZeroesWhatIsKeptNorTheKeyObjectTheCodeWrapped() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        val text = pending.code.text
        // The page is destroyed (it discards) just as the keep begins: the step works on its own copies of the code and the key.
        inCommit = { pending.discard() }
        val done = flow.finishNew(pending, pending.code.lastFour)
        assertTrue("$done", done is CloudSetupFlow.Finished.Done)
        val saved = secrets.load()!!
        assertEquals("the code that is kept is the real one", text, saved.code.text)
        assertTrue(saved.master.any { it != 0.toByte() })
        assertTrue("the pending code itself is zeroed", CoreKit.codeBytes(pending.code).all { it == 0.toByte() })
        assertTrue("and what the bucket holds opens with the real code", CloudRepo.unwrapMaster(saved.code, rig.objectBytes("k")).contentEquals(saved.master))
    }

    @Test
    fun backIsAnsweredAgainOnceAKeepThatFailedLeftNothingKept() {
        val look = flow.look(form(), consent = true) as CloudSetupFlow.Look.NewRepository
        val pending = flow.newCode(look)
        inCommit = { throw com.markfoundry.sealedbucket.backup.LedgerFull() }
        assertTrue(flow.finishNew(pending, pending.code.lastFour) is CloudSetupFlow.Finished.Problem)
        assertTrue("nothing is running and nothing was kept: Back may end it", look.attempt.cancel())
    }

    // ---------------------------------------------------------------------------------------------------------------------- the transport

    @Test
    fun cancellingTheTransportEndsARequestThatWaitsAndRefusesTheNextOne() {
        rig.server.inject(times = 100, fault = FakeS3Server.Fault.Slow(20_000)) { true }
        val transport = LoopbackNet.transport()
        val request = BucketRequest("GET", "http://127.0.0.1:${rig.server.port}/${rig.server.bucket}/x", mapOf("Host" to "127.0.0.1:${rig.server.port}"))
        val waiting = Running { runCatching { transport.send(request) }.exceptionOrNull() }
        waitUntil("the request was made") { rig.server.requests.isNotEmpty() }
        transport.cancelAll()
        assertTrue("it ended at once", waiting.finished(3_000))
        assertTrue("a stop, not a broken connection: ${waiting.value}", waiting.value is InterruptedIOException)
        val before = rig.server.requests.size
        val next = runCatching { transport.send(request) }.exceptionOrNull()
        assertTrue("a cancelled transport opens nothing: $next", next is InterruptedIOException)
        assertEquals(before, rig.server.requests.size)
    }

    @Test
    fun anAnswerWhoseBodyIsReadAfterTheTransportWasCancelledEndsAsAStopAndOtherwiseAsABrokenConnection() {
        // 200 with a body that is shorter than it says: reading it ends in an IOException, which only the cancel can make a stop.
        rig.server.inject(times = 2, fault = FakeS3Server.Fault.Status(200, "Body", "x", declaredLength = 5_000)) { true }
        val url = "http://127.0.0.1:${rig.server.port}/${rig.server.bucket}/x"
        fun readsToTheEnd(cancel: Boolean): Throwable? {
            val transport = LoopbackNet.transport()
            val body = transport.send(BucketRequest("GET", url, mapOf("Host" to "127.0.0.1:${rig.server.port}"))).body!!
            if (cancel) transport.cancelAll()
            return runCatching { while (body.read(ByteArray(256)) >= 0) Unit }.exceptionOrNull()
        }
        val cancelled = readsToTheEnd(cancel = true)
        assertTrue("cancelled: $cancelled", cancelled is com.markfoundry.sealedbucket.net.RequestStopped)
        val broken = readsToTheEnd(cancel = false)
        assertTrue("not cancelled: $broken", broken is NetError.Unreachable)
    }

    @Test
    fun aStopInTheMiddleOfABodyIsAStopAndAWriteThatTimesOutIsABrokenConnection() {
        val transport = LoopbackNet.transport()
        val url = "http://127.0.0.1:${rig.server.port}/${rig.server.bucket}/x"
        fun send(writer: () -> Unit) = runCatching { transport.send(BucketRequest("PUT", url, mapOf("Host" to "127.0.0.1:${rig.server.port}"), com.markfoundry.sealedbucket.net.BucketBody(4) { writer() })) }.exceptionOrNull()
        val stopped = send { throw com.markfoundry.sealedbucket.net.RequestStopped() }
        assertTrue("a Stop in a body is a Stop: $stopped", stopped is InterruptedIOException)
        val timedOut = send { throw SocketTimeoutException("write timed out") }
        assertTrue("a socket that timed out is a broken connection: $timedOut", timedOut is NetError.Unreachable)
    }

    /** A transport that asks for a Stop just as the [at]th request begins, the way a Stop press lands while a part is being written. */
    private class StopsDuringSend(private val inner: JdkTransport, private val at: Int, private val stop: () -> Unit) : BucketTransport {
        var sends = 0

        override fun send(request: BucketRequest): HttpResponse {
            sends++
            if (sends == at) stop()
            return inner.send(request)
        }
    }

    @Test
    fun aStopDuringTheBodyOfTheLastTryEndsTheRunAsStoppedAndIsNotCountedAgainstTheBucket() {
        // The first four tries are dropped by the bucket; the Stop lands in the body of the fifth, where a try that fails is the last.
        rig.server.inject(times = 4, fault = FakeS3Server.Fault.Drop) { it.method == "PUT" && it.key == "o/x" }
        var stopped = false
        val transport = StopsDuringSend(LoopbackNet.transport(), at = 5) { stopped = true }
        val gateway = BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port), transport, { _, _ -> true }, { rig.server.credentials }, rig.server.region)
        val s3 = S3Client(gateway, "", stop = { stopped && transport.sends >= 5 }, sleep = {})
        val e = runCatching { s3.put("o/x", ByteArray(200_000)) }.exceptionOrNull()
        assertEquals(5, transport.sends)
        assertTrue("it ended as a stop: $e", e is InterruptedIOException)
        assertEquals("a stop says nothing about the bucket", 0, s3.failedInARow)
    }
}
