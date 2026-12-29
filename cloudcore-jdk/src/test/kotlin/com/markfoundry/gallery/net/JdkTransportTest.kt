package com.markfoundry.gallery.net

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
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

    /** A connection that is never opened: it counts its disconnects, each of which throws as the JDK's did under load. */
    private class Throwing : HttpURLConnection(URL("http://127.0.0.1/")) {
        var disconnects = 0

        override fun disconnect() {
            disconnects++
            throw NullPointerException("inside the JDK's disconnect")
        }

        override fun usingProxy() = false

        override fun connect() = error("never opened")
    }

    @Test
    fun aStopClosesEveryConnectionEvenWhenTheirDisconnectThrowsAndTheThrowGoesNoFurther() {
        val transport = JdkTransport()
        // Every one throws, so a loop that stops at the first throw (or one catch around the whole loop) leaves the others open.
        val connections = List(4) { Throwing() }
        transport.open += connections
        transport.cancelAll()
        assertEquals("each is disconnected once", List(4) { 1 }, connections.map { it.disconnects })
        assertTrue("the stop holds for what fails after it", transport.failureOf(IOException("closed")) is RequestStopped)
    }
}
