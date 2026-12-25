package com.markfoundry.gallery.net

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The transport against a local server (tests only): what it refuses before a socket, and what it sends. */
class JdkTransportTest {
    private val server = FakeModelServer()

    @After
    fun stop() = server.close()

    @Test
    fun aHeaderValueThatCannotBeSentIsAPermanentBadRequestNotAConnectionProblem() {
        server.serve("/x", ByteArray(10))
        val e = try {
            JdkTransport(allowCleartext = true).get(server.base + "/x", mapOf("If-Range" to "a\r\nX-Evil: 1")).close()
            fail("expected a NetError")
            error("unreachable")
        } catch (e: NetError) {
            e
        }
        assertTrue(e.toString(), e is NetError.BadRequestHeader)
        assertFalse("retrying cannot help", e.retryable)
        assertEquals("no request was made", 0, server.requests.size)
    }

    @Test
    fun onTheJvmTurningCachingOffAddsOnlyAFixedNoCachePair() {
        server.serve("/x", ByteArray(10))
        JdkTransport(allowCleartext = true).get(server.base + "/x", ModelGateway.FIXED_HEADERS).close()
        val sent = server.requests.single().headers
        // On the JVM, useCaches = false makes the JDK add a fixed "no-cache" pair (Android's stack sends neither: checked on the emulator);
        // neither names the user or the phone.
        assertEquals("no-cache", sent["cache-control"])
        assertEquals("no-cache", sent["pragma"])
    }
}
