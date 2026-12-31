package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.backup.cloud.CloudUnavailable
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import com.markfoundry.sealedbucket.backup.cloud.S3Client
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader.RepoCheck
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.InterruptedIOException
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The read-only session of the cloud library (design section 3.1): it checks the repository once, refuses what it must, never writes, tries a
 * request twice at most, follows the consent request by request, and a close ends what is in flight at once and for good.
 */
class CloudReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun stop() = rig.close()

    private fun writes() = rig.server.requests.filter { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" }

    private fun put(name: String, bytes: ByteArray) {
        rig.server.objects[name] = Stored(bytes, emptyMap())
    }

    /** Every read a library makes, so the zero-write check covers them all. */
    private fun readEverything(r: CloudReader) {
        r.reads.listAll("x/")
        r.reads.get("t/" + "a".repeat(64), limit = 256 * 1024)
        runCatching { r.reads.getRanged("o/" + "b".repeat(64), 0, CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL) - 1L) }
    }

    @Test
    fun aBucketOfThisPhoneIsReadAndNothingIsEverWrittenWhateverIsMissingOrDamaged() {
        rig.reader().use { r ->
            assertEquals(RepoCheck.Ok(keyObjectMissing = false), r.check())
            readEverything(r)
        }
        // A damaged marker, then none: a backup run would write it again; a reader does not.
        put("repo.json", "not json".toByteArray())
        rig.reader().use { assertEquals(RepoCheck.Ok(keyObjectMissing = false), it.check()) }
        rig.server.objects.remove("repo.json")
        rig.reader().use { assertEquals(RepoCheck.Ok(keyObjectMissing = false), it.check()) }
        // No key object either: the list is still read with this phone's key, and the key object is not written back.
        rig.server.objects.remove("k")
        rig.reader().use { r ->
            assertEquals(RepoCheck.Ok(keyObjectMissing = true), r.check())
            readEverything(r)
        }
        assertEquals("a reader never writes: ${writes()}", emptyList<Any>(), writes())
        // The same bucket in a backup run's preflight is repaired: the count above does see writes when there are some.
        rig.target().preflight()
        assertTrue(writes().map { it.key }.containsAll(listOf("k", "repo.json")))
    }

    @Test
    fun theReadOnlyClientHasNoWayToWriteHideOrDelete() {
        val public = BucketReads::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { it.name.substringBefore('$') }.toSet()
        // head is a read too: Free up space's look at a copy right before and after its photo moves (CopyCheck.look).
        assertEquals(setOf("list", "listAll", "get", "getRanged", "head", "marker", "keyObject", "cancel"), public)
        assertTrue("no S3 client leaves the reader", CloudReader::class.java.methods.none { it.returnType == S3Client::class.java })
        assertTrue(CloudReader::class.java.declaredFields.none { Modifier.isPublic(it.modifiers) && it.type == S3Client::class.java })
    }

    @Test
    fun aRepositoryOfANewerFormatIsRefusedAndNothingMoreIsRead() {
        for (marker in listOf("""{"gcb":3,"check":"x"}""", """{"gcb":"3"}""")) {
            put("repo.json", marker.toByteArray())
            rig.server.requests.clear()
            rig.reader().use { r ->
                assertEquals(marker, RepoCheck.Refused(CloudWhy.NEWER_FORMAT), r.check())
                assertEquals("the key object is not even asked for", listOf("repo.json"), rig.server.requests.map { it.key })
            }
        }
        assertEquals(emptyList<Any>(), writes())
    }

    @Test
    fun aKeyObjectThatDoesNotOpenToThisPhonesKeyIsADifferentBackup() {
        val cases = mapOf(
            "another master under the same code" to CloudRepo.wrapMaster(rig.code, CloudRepo.newMaster()),
            "this master under another code" to CloudRepo.wrapMaster(CloudCode.generate(), rig.master),
            "a key of zeros" to CloudRepo.wrapMaster(rig.code, ByteArray(32)),
            "bytes that are no key object" to ByteArray(120) { it.toByte() },
        )
        for ((what, k) in cases) {
            put("k", k)
            rig.reader().use { assertEquals(what, RepoCheck.Refused(CloudWhy.WRONG_CODE), it.check()) }
        }
        put("k", ByteArray(S3Client.REPO_FILE_LIMIT + 1))
        rig.reader().use { assertEquals("far too big to be ours", RepoCheck.Refused(CloudWhy.BAD_REPOSITORY), it.check()) }
        assertEquals(emptyList<Any>(), writes())
    }

    @Test
    fun theCodeIsWipedOnceTheAnswerIsFinalAndKeptForTryAgainWhenTheBucketDidNotAnswer() {
        val code = rig.code.copy()
        rig.server.inject(times = 2, fault = Fault.Status(503, "SlowDown")) { it.key == "repo.json" }
        rig.reader(code = code).use { r ->
            assertEquals(RepoCheck.Unreachable, r.check())
            assertTrue("kept for Try again", CoreKit.codeBytes(code).any { it != 0.toByte() })
            assertEquals(RepoCheck.Ok(keyObjectMissing = false), r.check())
            assertTrue("wiped after the key object was opened", CoreKit.codeBytes(code).all { it == 0.toByte() })
            val asked = rig.server.requests.size
            assertEquals("once a visit", RepoCheck.Ok(keyObjectMissing = false), r.check())
            assertEquals(asked, rig.server.requests.size)
        }
    }

    @Test
    fun aRequestIsTriedTwiceWithOneShortWait() {
        // More failures than tries: what is left of the rule after the second request is never asked for.
        rig.server.inject(times = 3, fault = Fault.Status(503, "SlowDown")) { it.key == "repo.json" }
        rig.reader().use { assertEquals(RepoCheck.Unreachable, it.check()) }
        assertEquals(2, rig.server.requests("GET").count { it.key == "repo.json" })
        assertEquals("one wait of a second, in slices that look at Stop", 1000L, rig.sleeps.sum())
        rig.reader().use { assertEquals("the rule's last failure, then the second try gets through", RepoCheck.Ok(keyObjectMissing = false), it.check()) }
        assertTrue(rig.sleeps.all { it <= 200 })
        rig.server.requests.clear()
        rig.sleeps.clear()
        rig.server.inject(times = 10, fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "3"))) { it.key == "repo.json" }
        rig.reader().use { assertEquals(RepoCheck.Unreachable, it.check()) }
        assertEquals(2, rig.server.requests("GET").count { it.key == "repo.json" })
        assertEquals("the bucket's own Retry-After", 3000L, rig.sleeps.sum())
    }

    @Test
    fun consentWithdrawnStopsTheVeryNextRequest() {
        rig.consent = false
        rig.reader().use { r ->
            assertEquals(RepoCheck.Refused(CloudWhy.NOT_ALLOWED), r.check())
            assertTrue("no request left the phone", rig.server.requests.isEmpty())
        }
        rig.consent = true
        rig.reader().use { r ->
            assertEquals(RepoCheck.Ok(keyObjectMissing = false), r.check())
            r.reads.listAll("x/")
            rig.consent = false
            val before = rig.server.requests.size
            val e = runCatching { r.reads.listAll("x/") }.exceptionOrNull()
            assertEquals(CloudWhy.NOT_ALLOWED, (e as? CloudUnavailable)?.why)
            assertEquals(before, rig.server.requests.size)
        }
    }

    @Test
    fun closingEndsTheRequestInFlightAtOnceAndEveryLaterOneAndWipesTheKeys() {
        rig.server.inject(fault = Fault.Slow(20_000)) { it.key == "repo.json" }
        val r = rig.reader()
        val result = AtomicReference<RepoCheck>()
        val thread = Thread { result.set(r.check()) }.also { it.isDaemon = true; it.start() }
        waitUntil("the request reached the bucket") { rig.server.requests.any { it.key == "repo.json" } }
        val at = System.currentTimeMillis()
        r.close()
        thread.join(5_000)
        assertFalse("the check ended", thread.isAlive)
        assertTrue("at once, not when the bucket answered", System.currentTimeMillis() - at < 5_000)
        assertEquals(RepoCheck.Closed, result.get())
        val before = rig.server.requests.size
        assertTrue(runCatching { r.reads.listAll("x/") }.exceptionOrNull() is InterruptedIOException)
        assertTrue(runCatching { r.newReads() }.exceptionOrNull() is InterruptedIOException)
        assertEquals("nothing more reaches the bucket", before, rig.server.requests.size)
        assertTrue("the keys are wiped", runCatching { r.withMaster { it.copyOf() } }.exceptionOrNull() is InterruptedIOException)
        assertEquals(OpenWhy.CLOSED, r.gate(allowMetered = true))
    }

    @Test
    fun aClientWhoseCancelThrowsStopsNeitherTheOtherClientsNorTheWipe() {
        val cancels = AtomicInteger()
        val transport = object : BucketTransport {
            override fun send(request: BucketRequest): HttpResponse = throw AssertionError("the bucket was asked")

            override fun cancelAll() {
                cancels.incrementAndGet()
                throw IllegalStateException("a host's transport")
            }
        }
        val policy = LoopbackNet.bucketPolicy("127.0.0.1", rig.server.bucket, rig.server.port)
        val code = rig.code.copy()
        val r = CloudReader(
            makeClient = { stop, tries -> S3Client(BucketGateway(policy, transport, { _, _ -> true }, { rig.server.credentials }, rig.server.region), "", stop, sleep = {}, maxTries = tries) },
            keys = CloudKeys(rig.master), code = code, stamp = "s", targetId = rig.targetId, link = { Link.NONE },
        )
        r.newReads()
        r.newReads()
        r.close()
        assertEquals("the session's client and both of its own are cancelled", 3, cancels.get())
        assertTrue("the code is wiped", CoreKit.codeBytes(code).all { it == 0.toByte() })
    }

    @Test
    fun aVideosOwnClientEndsAloneOrWithTheSession() {
        val r = rig.reader()
        val video = r.newReads()
        video.cancel()
        assertTrue(runCatching { video.listAll("x/") }.exceptionOrNull() is InterruptedIOException)
        r.reads.listAll("x/")
        var stopNow = false
        val another = r.newReads { stopNow }
        another.listAll("x/")
        stopNow = true
        assertTrue("its own stop", runCatching { another.listAll("x/") }.exceptionOrNull() is InterruptedIOException)
        // A video's window that the bucket is slow to send: ending the session ends it too, at once.
        val third = r.newReads()
        val slow = "t/" + "c".repeat(64)
        rig.server.inject(fault = Fault.Slow(20_000)) { it.key == slow }
        val failure = AtomicReference<Throwable?>()
        val thread = Thread { failure.set(runCatching { third.get(slow, limit = 1024) }.exceptionOrNull()) }.also { it.isDaemon = true; it.start() }
        waitUntil("the window was asked for") { rig.server.requests.any { it.key == slow } }
        val job = Job()
        r.closeWith(job)
        job.cancel()
        assertTrue("the screen's scope ended the session", r.closed)
        thread.join(5_000)
        assertFalse("the video's request ended with the session", thread.isAlive)
        assertTrue(failure.get() is InterruptedIOException)
        assertTrue(runCatching { third.listAll("x/") }.exceptionOrNull() is InterruptedIOException)
    }

    @Test
    fun aScopeThatEndsWhileAKeyIsInUseIsNotHeldUpByTheClose() {
        // A screen's scope is cancelled on the main thread; a thumbnail is being opened with the key on another one.
        val r = rig.reader()
        val inUse = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val user = Thread { r.withKeys { inUse.countDown(); release.await() } }.also { it.isDaemon = true; it.start() }
        inUse.await()
        val job = Job()
        r.closeWith(job)
        val ender = Thread { job.cancel() }.also { it.isDaemon = true; it.start() }
        try {
            ender.join(2_000)
            assertFalse("the end of the scope returns at once, while the key is in use", ender.isAlive)
            assertTrue(r.closed)
            assertTrue("nothing more is asked of the bucket", runCatching { r.reads.listAll("x/") }.exceptionOrNull() is InterruptedIOException)
        } finally {
            release.countDown()
        }
        user.join(5_000)
        assertTrue(runCatching { r.withMaster { it.copyOf() } }.exceptionOrNull() is InterruptedIOException)
    }

    @Test
    fun theNetworkRuleIsAskedWhenARequestIsAbout() {
        var link = Link.UNMETERED
        rig.reader(link = { link }).use { r ->
            assertNull(r.gate(allowMetered = false))
            link = Link.METERED
            assertEquals(OpenWhy.NEEDS_METERED, r.gate(allowMetered = false))
            assertNull("the user's tap", r.gate(allowMetered = true))
            link = Link.NONE
            assertEquals(OpenWhy.OFFLINE, r.gate(allowMetered = true))
        }
    }

    private fun waitUntil(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("never happened: $what")
            Thread.sleep(10)
        }
    }
}
