package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.LoopbackNet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The transport with the model gateway's fixed headers against the downloader's local server (tests only): what it sends on the JVM. */
class JdkTransportModelHeadersTest {
    private val server = FakeModelServer()

    @After
    fun stop() = server.close()

    @Test
    fun onTheJvmTurningCachingOffAddsOnlyAFixedNoCachePair() {
        server.serve("/x", ByteArray(10))
        LoopbackNet.transport().get(server.base + "/x", ModelGateway.FIXED_HEADERS).close()
        val sent = server.requests.single().headers
        // On the JVM, useCaches = false makes the JDK add a fixed "no-cache" pair (Android's stack sends neither: checked on the emulator);
        // neither names the user or the phone.
        assertEquals("no-cache", sent["cache-control"])
        assertEquals("no-cache", sent["pragma"])
    }
}
