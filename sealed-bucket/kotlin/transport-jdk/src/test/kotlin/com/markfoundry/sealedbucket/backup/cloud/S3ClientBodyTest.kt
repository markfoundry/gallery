package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.BodyStream
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketRequest
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.LoopbackNet
import com.markfoundry.sealedbucket.net.NetError
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * A connection that goes quiet while an answer's body is read is a dropped connection: tried again, counted, and never a Stop. The JDK
 * reports the timeout as a `SocketTimeoutException`, which is an `InterruptedIOException`: the engine would end the run as stopped.
 */
class S3ClientBodyTest {
    /** An answer whose body fails with [error] for its first [failing] sends, then gives [bytes]. */
    private class Quiet(val failing: Int, val bytes: ByteArray, val code: Int = 200, val error: () -> IOException = { SocketTimeoutException("read timed out") }) : BucketTransport {
        var sends = 0

        override fun send(request: BucketRequest): HttpResponse {
            sends++
            val raw: InputStream = if (sends <= failing) object : InputStream() {
                override fun read(): Int = throw error()
                override fun read(b: ByteArray, off: Int, len: Int): Int = throw error()
            } else ByteArrayInputStream(bytes)
            return HttpResponse(code, emptyMap(), BodyStream(raw))
        }
    }

    private fun client(transport: BucketTransport): S3Client {
        val creds = BucketCredentials("a".repeat(8), "b".repeat(16))
        val gateway = BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", "bkt", 9), transport, { _, _ -> true }, { creds }, "us-test-1")
        return S3Client(gateway, "", sleep = {})
    }

    @Test
    fun aBodyThatTimesOutOnceIsAskedForAgainAndReadInFull() {
        val transport = Quiet(failing = 1, bytes = byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), client(transport).get("o/x"))
        assertEquals(2, transport.sends)
    }

    @Test
    fun everyKindOfReadIsAskedForAgain() {
        val two = byteArrayOf(7, 8)
        val xml = "<ListBucketResult></ListBucketResult>".toByteArray()
        // 206: a ranged read only takes the body of a partial answer.
        val reads = listOf<Triple<(S3Client) -> Any?, ByteArray, Int>>(
            Triple({ it.firstBytes("o/x", 2) }, two, 206),
            Triple({ it.getRanged("o/x", 0, 1) }, two, 206),
            Triple({ it.list("o/") }, xml, 200),
            Triple({ it.listUploads("o/") }, xml, 200),
            Triple({ it.createUpload("o/x", emptyMap()) }, "<InitiateMultipartUploadResult><UploadId>u</UploadId></InitiateMultipartUploadResult>".toByteArray(), 200),
        )
        for ((read, bytes, code) in reads) {
            val transport = Quiet(failing = 1, bytes = bytes, code = code)
            read(client(transport))
            assertEquals(2, transport.sends)
        }
    }

    @Test
    fun aReadThatFailsBecauseTheTransportWasCancelledIsAStopAndAnyOtherFailureIsABrokenConnection() {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("socket closed")
        }
        val cancelled = runCatching { BodyStream(broken) { true }.read() }.exceptionOrNull()
        assertTrue("a cancelled read is the caller's own end: $cancelled", cancelled is com.markfoundry.sealedbucket.net.RequestStopped)
        val other = runCatching { BodyStream(broken) { false }.read() }.exceptionOrNull()
        assertTrue("a read that broke is a broken connection: $other", other is NetError.Unreachable)
    }

    @Test
    fun aBodyThatKeepsTimingOutIsABrokenConnectionAndNeverAStop() {
        val transport = Quiet(failing = 100, bytes = ByteArray(0))
        val s3 = client(transport)
        try {
            s3.get("o/x")
            fail("a body that never came was taken as read")
        } catch (e: InterruptedIOException) {
            fail("a read timeout was taken for a stop")
        } catch (e: NetError.Unreachable) {
            assertTrue(CloudErrors.isTransient(e))
        }
        assertEquals("five tries, as for a request that did not answer", 5, transport.sends)
        assertEquals("and it counts toward 'could not reach the bucket'", 1, s3.failedInARow)
    }

    @Test
    fun theBodyStreamTurnsAnyFailureIntoABrokenConnection() {
        for (e in listOf(SocketTimeoutException("quiet"), java.net.SocketException("reset"), IOException("eof"))) {
            val stream = BodyStream(object : InputStream() {
                override fun read(): Int = throw e
            })
            try {
                stream.read()
                fail("read did not fail")
            } catch (u: NetError.Unreachable) {
                assertEquals("the cause is kept for the log's class name only", e, u.cause)
            }
        }
    }
}
