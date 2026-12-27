package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.net.FakeS3Server
import com.markfoundry.gallery.net.FakeS3Server.Fault
import java.io.InterruptedIOException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class S3ClientTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rig by lazy { CloudRig(tmp.newFolder(), prefix = "pre/") }
    private val s3 get() = rig.s3()

    @After
    fun stop() = rig.close()

    @Test
    fun aListingPagesThroughEveryObjectUnderAPrefixAndHandsBackKeysWithoutIt() {
        for (n in 1..25) rig.server.objects["pre/o/%03d".format(n)] = FakeS3Server.Stored(ByteArray(n), emptyMap())
        rig.server.objects["pre/x/other"] = FakeS3Server.Stored(ByteArray(1), emptyMap())
        rig.server.objects["elsewhere/o/zzz"] = FakeS3Server.Stored(ByteArray(1), emptyMap())
        val page = s3.list("o/", maxKeys = 10)
        assertEquals(10, page.objects.size)
        assertEquals("o/001", page.objects.first().key)
        assertTrue(page.next != null)
        val all = s3.listAll("o/")
        assertEquals(25, all.size)
        assertEquals(25L, all.last().size)
    }

    @Test
    fun aKeyWithSymbolsInItSurvivesTheXmlOfAListing() {
        rig.server.objects["pre/o/a&b<c>"] = FakeS3Server.Stored(ByteArray(3), emptyMap())
        assertEquals("o/a&b<c>", s3.listAll("o/").single().key)
    }

    @Test
    fun aCompleteThatAnswers200WithAnErrorInTheBodyIsAnError() {
        val id = s3.createUpload("o/x", emptyMap())
        rig.server.uploads.getValue(id).parts[1] = ByteArray(10)
        rig.server.inject(fault = Fault.Status(200, "InternalError", "try again")) { it.method == "POST" && it.has("uploadId") }
        try {
            s3.complete("o/x", id, listOf(1 to "\"x\""))
            fail("a 200 with an Error in it was taken as done")
        } catch (e: S3Error) {
            assertEquals("InternalError", e.code)
        }
    }

    @Test
    fun theKeyOfAnObjectInAMissingBucketIsToldFromAMissingObject() {
        assertNull(s3.head("o/nothing"))
        assertNull(s3.get("o/nothing"))
        rig.server.inject(fault = Fault.Status(404, "NoSuchBucket", "gone")) { it.method == "GET" }
        try {
            s3.get("o/nothing")
            fail("a missing bucket was taken for a missing object")
        } catch (e: S3Error) {
            assertEquals("NoSuchBucket", e.code)
        }
    }

    @Test
    fun aRangedGetReturnsOnlyTheWindow() {
        rig.server.objects["pre/o/r"] = FakeS3Server.Stored(ByteArray(1000) { it.toByte() }, emptyMap())
        assertArrayEquals(ByteArray(10) { (100 + it).toByte() }, s3.get("o/r", 100L..109L))
    }

    @Test
    fun aStopDuringTheBackOffEndsTheWaitAtOnce() {
        rig.server.inject(times = 100, fault = Fault.Status(503, "SlowDown", headers = mapOf("Retry-After" to "60"))) { true }
        var slept = 0L
        val client = S3Client(rig.gateway(), "pre/", stop = { slept >= 400 }, sleep = { slept += it })
        try {
            client.head("o/x")
            fail("expected a stop")
        } catch (_: InterruptedIOException) {
        }
        assertTrue("slept $slept ms of 60,000", slept in 400..600)
        assertEquals(1, rig.server.requests.size)
    }

    @Test
    fun theBackOffIsOneTwoFourEightSecondsAndFiveTriesAreMade() {
        rig.server.inject(times = 100, fault = Fault.Status(500, "InternalError")) { true }
        try {
            s3.head("o/x")
            fail("expected an error")
        } catch (e: S3Error) {
            assertEquals(500, e.status)
        }
        assertEquals(5, rig.server.requests.size)
        assertEquals(1000L + 2000 + 4000 + 8000, rig.sleeps.sum())
    }

    @Test
    fun aRefusalIsNotRetried() {
        rig.server.inject(times = 100, fault = Fault.Status(403, "AccessDenied")) { true }
        try {
            s3.head("o/x")
            fail("expected an error")
        } catch (e: S3Error) {
            assertEquals(403, e.status)
        }
        assertEquals(1, rig.server.requests.size)
        assertEquals(0, rig.sleeps.size)
    }

    @Test
    fun anAbortOfAnUploadThatIsGoneIsFine() {
        s3.abort("o/x", "no-such-upload")
    }
}
