package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.sealedbucket.backup.cloud.rust.FormatRefusal
import com.markfoundry.sealedbucket.backup.cloud.rust.FormatUnavailable
import com.markfoundry.sealedbucket.backup.cloud.rust.GateForTests
import com.markfoundry.sealedbucket.backup.cloud.rust.RustFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A format layer that cannot be used is never "does not open", "wrong code" or "no key": the classes over it say [FormatUnavailable], a
 * repository says [CloudWhy.FORMAT_UNAVAILABLE] with one log line, and the saved key is never forgotten under it. A refusal that is the
 * caller's own mistake is not "does not open" either, and a stream whose sink fails is ended for good.
 */
@OptIn(GateForTests::class)
class FormatUnusableTest {
    @get:Rule val tmp = TemporaryFolder()

    private val master = ByteArray(32) { (it + 3).toByte() }
    private val id = ByteArray(32) { 9 }
    private val linkError = NoClassDefFoundError("com/sun/jna/Structure")

    private fun unavailable(what: String, block: () -> Any?) {
        try {
            block()
            fail("$what was answered")
        } catch (e: FormatUnavailable) {
            // The IOException it is, never turned into a CloudCryptoException on the way.
        } catch (e: CloudCryptoException) {
            fail("$what reads as an object that does not open: $e")
        }
    }

    @Test
    fun onlyAnObjectThatDoesNotOpenIsACloudCryptoException() {
        for (why in listOf(FormatRefusal.Why.TAG, FormatRefusal.Why.DAMAGED, FormatRefusal.Why.NEWER)) {
            assertThrowsType(CloudCryptoException::class.java, why.name) { opening("x") { throw FormatRefusal(why, "r") } }
        }
        assertThrowsType(IllegalArgumentException::class.java, "REFUSED") { opening("x") { throw FormatRefusal(FormatRefusal.Why.REFUSED, "r") } }
        assertThrowsType(IllegalStateException::class.java, "NO_RANDOM") { opening("x") { throw FormatRefusal(FormatRefusal.Why.NO_RANDOM, "r") } }
        assertThrowsType(FormatUnavailable::class.java, "unavailable") { opening("x") { throw FormatUnavailable("u") } }
    }

    @Test
    fun underAnUnusableLibraryEveryFormatClassSaysUnavailable() {
        val code = CloudCode.generate()
        val thumb = CloudSeal.seal(master, CloudFormat.KIND_THUMB, id, byteArrayOf(1, 2, 3))
        val keyObject = CloudRepo.wrapMaster(code, master)
        val out = ByteArrayOutputStream()
        SealingOutputStream.fresh(out, master, CloudFormat.KIND_ORIGINAL, id, "{}".toByteArray(), 1).use { it.write(5); it.finishStream() }
        val original = out.toByteArray()
        RustFormat.failingWith(linkError) {
            unavailable("CloudSeal.open") { CloudSeal.open(master, CloudFormat.KIND_THUMB, id, thumb) }
            unavailable("CloudSeal.open of an original") { CloudSeal.open(master, CloudFormat.KIND_ORIGINAL, id, original) }
            unavailable("CloudFormat.openMeta") { CloudFormat.openMeta(master, id, original) }
            unavailable("CloudRepo.unwrapMaster") { CloudRepo.unwrapMaster(code, keyObject) }
            unavailable("CloudRepo.check") { CloudRepo.check(code) }
            unavailable("CloudKeys") { CloudKeys(master) }
            unavailable("CloudCode.parse") { CloudCode.parse(code.text) }
            unavailable("SealingOutputStream.fresh") { SealingOutputStream.fresh(ByteArrayOutputStream(), master, CloudFormat.KIND_ORIGINAL, id, null, null) }
        }
        code.wipe()
    }

    @Test
    fun aStreamWhoseSinkFailsIsEndedAndNeverSealsWhatItHeld() {
        var failNext = false
        val sink = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (failNext) {
                    failNext = false
                    throw IOException("the bucket went away")
                }
            }
        }
        val stream = SealingOutputStream.fresh(sink, master, CloudFormat.KIND_ORIGINAL, id, "{}".toByteArray(), null)
        stream.write(ByteArray(CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)) { 1 })
        failNext = true
        assertThrowsType(IOException::class.java, "the write that crossed") { stream.write(2) }
        // A caller that tries again (the sink works now) gets no object: the piece it lost is not sealed twice into a valid one.
        val e = assertThrowsType(IOException::class.java, "finish after a failed sink") { stream.finishStream() }
        assertEquals("the stream was closed before it was finished", e.message)
        val batch = SealingOutputStream::class.java.getDeclaredField("batch").apply { isAccessible = true }.get(stream) as ByteArray
        assertTrue("the held content is zeroed", batch.all { it == 0.toByte() })
    }

    @Test
    fun aRepositorySaysUnavailableLogsTheKindOnlyAndNeverForgetsTheKey() {
        val keep = tmp.newFolder("keep")
        val log = RecordingLog()
        val place = Destination("s3.example.com", "bucket-name", "phone-folder/", "r1")
        val host = Host(keep, tmp.newFolder("cache"), FakeDeviceWrap(), { _, _ -> null }, { _, _ -> true }, log)
        val secrets = File(keep, "cloud-secrets.bin")
        CloudSecrets(secrets, host.wrap).save("id", "k", CloudCode.generate(), master, place.targetId)
        val repository = Repository(host) { place }
        RustFormat.failingWith(linkError) {
            assertEquals(CloudWhy.FORMAT_UNAVAILABLE, repository.cannotStart())
            assertFalse(repository.formatUsable())
            assertFalse(repository.canForgetKeys())
            assertFalse("Stop using is refused", repository.forgetKeys())
            assertTrue("the key and the code are kept", secrets.isFile)
            assertFalse(BucketSetup(host).formatUsable())
        }
        val said = log.lines.filter { "format layer" in it }
        assertTrue(said.toString(), said.isNotEmpty() && said.all { it.endsWith("NoClassDefFoundError") })
        assertTrue("no name of the place is logged: $said", said.none { "s3.example.com" in it || "bucket-name" in it || "phone-folder" in it })
        // With the library back the same key is read and can be forgotten.
        assertNull(repository.cannotStart())
        assertTrue(repository.forgetKeys())
        assertFalse(secrets.isFile)
    }

    @Test
    fun aRestoreQueueNeverSavesTheReasonAnOlderBuildCannotRead() {
        val file = File(tmp.newFolder("queue"), "cloud-restore.json")
        val queue = RestoreQueueFile(file, "s".repeat(32))
        val data = checkNotNull(queue.begin(listOf("%064x".format(1) to 10L), allowMetered = false))
        queue.save(data.copy(refused = CloudWhy.FORMAT_UNAVAILABLE))
        assertFalse(file.readText(), file.readText().contains("refused"))
        queue.save(data.copy(refused = CloudWhy.NO_CONNECTION))
        assertTrue(file.readText().contains("NO_CONNECTION"))
    }

    private fun <T : Throwable> assertThrowsType(type: Class<T>, what: String, block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (type.isInstance(e)) return type.cast(e)
            fail("$what: ${e.javaClass.simpleName} instead of ${type.simpleName}")
        }
        fail("$what: nothing thrown")
        throw AssertionError()
    }
}
