package com.markfoundry.gallery.net

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The transport against a local server (tests only): what it refuses before a socket. What it sends on the JVM is checked with the model
 * gateway's headers in the app (`JdkTransportModelHeadersTest`).
 */
class JdkTransportTest {
    private val server = FakeS3Server()

    @After
    fun stop() = server.close()

    @Test
    fun aHeaderValueThatCannotBeSentIsAPermanentBadRequestNotAConnectionProblem() {
        server.objects["x"] = FakeS3Server.Stored(ByteArray(10), emptyMap())
        val e = try {
            JdkTransport(allowCleartext = true).get("http://127.0.0.1:${server.port}/${server.bucket}/x", mapOf("If-Range" to "a\r\nX-Evil: 1")).close()
            fail("expected a NetError")
            error("unreachable")
        } catch (e: NetError) {
            e
        }
        assertTrue(e.toString(), e is NetError.BadRequestHeader)
        assertFalse("retrying cannot help", e.retryable)
        assertEquals("no request was made", 0, server.requests.size)
    }
}
