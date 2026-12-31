package com.markfoundry.sealedbucket.net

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

    private val raw = ArrayList<java.io.Closeable>()

    @After
    fun stop() {
        server.close()
        for (c in raw) runCatching { c.close() }
    }

    /** A server on this machine that takes each connection and hands it to [serve] on a thread of its own. Closed with the test. */
    private fun rawServer(serve: (java.net.Socket) -> Unit): Int {
        val socket = java.net.ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress())
        // A small window, so a body that is not read fills it (and the sender's own buffer) long before it is all sent.
        socket.receiveBufferSize = 16 * 1024
        raw += socket
        Thread {
            while (true) {
                val c = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                synchronized(raw) { raw += c }
                Thread { runCatching { serve(c) } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        return socket.localPort
    }

    /** A body of [length] zeros written in slices as the client writes a part; [sent] counts what the socket took. */
    private fun zeros(length: Long, sent: java.util.concurrent.atomic.AtomicLong) = BucketBody(length) { out ->
        val slice = ByteArray(64 * 1024)
        var left = length
        while (left > 0) {
            val n = minOf(slice.size.toLong(), left).toInt()
            out.write(slice, 0, n)
            sent.addAndGet(n.toLong())
            left -= n
        }
    }

    @Test(timeout = 60_000)
    fun aBodyThatStopsGoingOutEndsThatRequestAsABrokenConnectionAndTheTransportGoesOnWorking() {
        // A path that died mid-part: the connection is open and nothing is read from it.
        val held = java.util.concurrent.CountDownLatch(1)
        val port = rawServer { held.await() }
        val transport = JdkTransport(allowCleartext = true, stallMs = 400)
        val sent = java.util.concurrent.atomic.AtomicLong()
        val length = 64L shl 20
        val started = System.nanoTime()
        val e = try {
            transport.send(BucketRequest("PUT", "http://127.0.0.1:$port/b/part", emptyMap(), zeros(length, sent))).close()
            fail("the request was to end without an answer")
            error("unreachable")
        } catch (e: NetError) {
            e
        } finally {
            held.countDown()
        }
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(e.toString(), e is NetError.Unreachable)
        assertTrue("a connection that broke is asked again", e.retryable)
        assertTrue("it stood still part way: ${sent.get()}", sent.get() in 1 until length)
        assertTrue("ended by the stall time, not by the socket's own (which has none): $tookMs ms", tookMs in 400..20_000)
        assertTrue("its connection is closed and forgotten", transport.open.isEmpty())
        // Nothing else of the transport changed (cancelAll would refuse every later request): the run's last writes still go out.
        transport.send(BucketRequest("PUT", "http://127.0.0.1:${server.port}/${server.bucket}/y", emptyMap(), zeros(3L shl 20, sent))).use { r ->
            assertEquals("answered (refused only for the signature this test does not make)", 403, r.code)
        }
        assertEquals("the fake read all of the later body", 3 shl 20, server.requests.last().body.size)
    }

    @Test(timeout = 60_000)
    fun aSlowBodyThatKeepsMovingIsNeverCutHoweverLongItTakes() {
        val length = 24L shl 20
        // A slow bucket: it reads a little, waits, reads on. The whole body takes several stall times; no single piece does.
        val port = rawServer { c ->
            val input = c.getInputStream()
            var last4 = 0
            while (last4 != 0x0D0A0D0A) last4 = (last4 shl 8) or input.read()
            val buf = ByteArray(256 * 1024)
            var got = 0L
            while (got < length) {
                val n = input.read(buf)
                if (n < 0) return@rawServer
                got += n
                Thread.sleep(15)
            }
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            c.getOutputStream().flush()
        }
        val transport = JdkTransport(allowCleartext = true, stallMs = 400)
        val sent = java.util.concurrent.atomic.AtomicLong()
        val started = System.nanoTime()
        transport.send(BucketRequest("PUT", "http://127.0.0.1:$port/b/part", emptyMap(), zeros(length, sent))).use { assertEquals(200, it.code) }
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(length, sent.get())
        assertTrue("it took longer than the stall time and was left alone: $tookMs ms", tookMs > 800)
    }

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

    /**
     * A connection that is never opened: it counts its disconnects, each of which throws as the JDK's did under load, and notes whether the
     * transport already took a failure for a Stop ([stopped]) when it was closed.
     */
    private class Throwing(private val stopped: () -> Boolean) : HttpURLConnection(URL("http://127.0.0.1/")) {
        var disconnects = 0
        var stoppedFirst = false

        override fun disconnect() {
            disconnects++
            stoppedFirst = stopped()
            throw NullPointerException("inside the JDK's disconnect")
        }

        override fun usingProxy() = false

        override fun connect() = error("never opened")
    }

    @Test
    fun aStopClosesEveryConnectionEvenWhenTheirDisconnectThrowsAndTheThrowGoesNoFurther() {
        val transport = JdkTransport()
        // Every one throws, so a loop that stops at the first throw (or one catch around the whole loop) leaves the others open.
        val connections = List(4) { Throwing { transport.failureOf(IOException("closed")) is RequestStopped } }
        transport.open += connections
        transport.cancelAll()
        assertEquals("each is disconnected once", List(4) { 1 }, connections.map { it.disconnects })
        // A read that the disconnect breaks is the caller's own Stop, not a connection to try again: the flag is set before any closes.
        assertEquals("stopped before each close", List(4) { true }, connections.map { it.stoppedFirst })
    }
}
