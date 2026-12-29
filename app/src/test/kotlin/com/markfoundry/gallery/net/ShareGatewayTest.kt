package com.markfoundry.gallery.net

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The share service gateway (docs/WEB_SHARING.md sections 6 and 7) against the fake owner function over a real socket: what it sends, what it refuses
 * before a socket is opened, and that it never follows a redirect. The owner token is built at runtime (a key-shaped literal trips the secret scanner).
 */
class ShareGatewayTest {
    companion object {
        /** A token the service takes: 43 base64url characters, made here. */
        fun token(seed: Int = 1): String = (0 until 43).map { "abcdefXYZ0123456789-_"[(it * 7 + seed) % 21] }.joinToString("")
    }

    private val owner = token()
    private val service = FakeShareService(owner)
    private val other = FakeShareService(owner)
    private val consent = AtomicBoolean(true)
    private val asked = AtomicReference<String?>(null)
    private val saved = AtomicReference<String?>(owner)

    @After
    fun stop() {
        service.close()
        other.close()
    }

    private fun gateway(s: FakeShareService = service, transport: BucketTransport = JdkTransport(allowCleartext = true), deadlineMs: Long = ShareGateway.DEADLINE_MS) =
        ShareGateway(SharePolicy.forLocalService("127.0.0.1", s.port), transport, { host -> asked.set(host); consent.get() }, { saved.get() }, deadlineMs)

    private fun expectNet(block: () -> Unit): NetError = try {
        block()
        fail("expected a NetError")
        error("unreachable")
    } catch (e: NetError) {
        e
    }

    @Test
    fun aPingCarriesTheTokenInItsHeaderOnlyAndNothingElseThatIdentifies() {
        val a = gateway().send("GET", "/api/owner/ping")
        assertEquals(200, a.code)
        assertEquals("""{"ok":true,"v":2}""", String(a.body))
        val seen = service.requests.single()
        assertEquals(emptyList<String>(), service.problems)
        assertEquals("/api/owner/ping", seen.path)
        assertEquals(owner, seen.headers["x-gallery-owner"])
        assertEquals(ShareGateway.USER_AGENT, seen.headers["user-agent"])
        // Exactly these names, plus what the connection itself needs: no cookie, referer, origin, Authorization or identifier.
        val allowed = setOf("x-gallery-owner", "accept", "user-agent")
        val plumbing = setOf("host", "connection", "accept-encoding", "cache-control", "pragma")
        assertEquals(emptySet<String>(), seen.headers.keys - allowed - plumbing)
        assertFalse("the token is never in the address", seen.path.contains(owner))
        assertEquals("the consent was asked for the exact host", "127.0.0.1", asked.get())
    }

    @Test
    fun aPutSendsItsJsonBodyWithItsType() {
        val id = "a".repeat(32)
        val body = """{"exp":0,"keys":["s/$id"]}""".toByteArray()
        assertEquals(201, gateway().send("PUT", "/api/owner/shares/$id", body).code)
        val seen = service.requests.single()
        assertEquals("application/json", seen.headers["content-type"])
        assertEquals(String(body), String(seen.body))
        assertEquals(emptyList<String>(), service.problems)
    }

    @Test
    fun noConsentMeansNoSocketAndWithdrawingStopsTheNextRequest() {
        consent.set(false)
        val e = expectNet { gateway().send("GET", "/api/owner/ping") }
        assertTrue(e is NetError.ConsentRequired)
        assertTrue(service.requests.isEmpty())
        consent.set(true)
        val g = gateway()
        g.send("GET", "/api/owner/ping")
        consent.set(false)
        assertTrue(expectNet { g.send("DELETE", "/api/owner/shares") } is NetError.ConsentRequired)
        assertEquals(1, service.requests.size)
    }

    @Test
    fun noTokenOrOneTheServiceCouldNotTakeMeansNoSocket() {
        for (bad in listOf(null, "", "short", owner + "x", owner.dropLast(1) + "=", owner.replaceRange(0, 1, " "))) {
            saved.set(bad)
            assertTrue(expectNet { gateway().send("GET", "/api/owner/ping") } is NetError.BadRequestHeader)
        }
        assertTrue(service.requests.isEmpty())
        // The token is read again for each request: one removed after a call stops the next.
        saved.set(owner)
        val g = gateway()
        g.send("GET", "/api/owner/ping")
        saved.set(null)
        assertTrue(expectNet { g.send("GET", "/api/owner/ping") } is NetError.BadRequestHeader)
        assertEquals(1, service.requests.size)
    }

    @Test
    fun aRedirectIsNeverFollowedSoTheTokenCannotReachAnotherHost() {
        for (code in listOf(301, 302, 303, 307, 308)) {
            service.fault = FakeShareService.Fault.Status(code, headers = listOf("Location" to "http://127.0.0.1:${other.port}/api/owner/ping"))
            val e = expectNet { gateway().send("GET", "/api/owner/ping") }
            assertEquals(code, (e as NetError.HttpStatus).code)
        }
        assertTrue("the other host got nothing", other.requests.isEmpty())
    }

    @Test
    fun anAnswerLongerThanTheCapIsRefusedAndAnErrorBodyIsCapped() {
        service.fault = FakeShareService.Fault.Huge(ShareGateway.MAX_ANSWER + 1)
        assertTrue(expectNet { gateway().send("GET", "/api/owner/ping") } is NetError.BadAnswer)
        service.fault = FakeShareService.Fault.Huge(ShareGateway.MAX_ANSWER)
        assertEquals(ShareGateway.MAX_ANSWER, gateway().send("GET", "/api/owner/ping").body.size)
        service.fault = FakeShareService.Fault.Status(500, "x".repeat(10_000))
        val a = gateway().send("GET", "/api/owner/ping")
        assertEquals(500, a.code)
        assertTrue(a.body.size <= ShareGateway.MAX_ANSWER)
    }

    @Test
    fun onlyTheFourOwnerCallsCanBeAskedAndNothingElseOpensASocket() {
        val id = "0123456789abcdef".repeat(2)
        assertTrue(ShareGateway.allowed("GET", "/api/owner/ping", null))
        assertTrue(ShareGateway.allowed("PUT", "/api/owner/shares/$id", ByteArray(2)))
        assertTrue(ShareGateway.allowed("DELETE", "/api/owner/shares/$id", null))
        assertTrue(ShareGateway.allowed("DELETE", "/api/owner/shares", null))
        val refused = listOf(
            Triple("POST", "/api/owner/ping", null), Triple("GET", "/api/owner/shares", null), Triple("PUT", "/api/owner/shares/$id", null),
            Triple("PUT", "/api/owner/shares", ByteArray(2)), Triple("DELETE", "/api/owner/shares/${id.uppercase()}", null),
            Triple("DELETE", "/api/owner/shares/${id}0", null), Triple("GET", "/api/shares/$id", null), Triple("GET", "/api/owner/ping?x=1", null),
            Triple("GET", "/api/owner/ping", ByteArray(1)), Triple("PUT", "/api/owner/shares/$id", ByteArray(ShareGateway.MAX_BODY + 1)),
            Triple("DELETE", "/api/owner/shares/../ping", null),
        )
        for ((m, p, b) in refused) {
            assertFalse("$m $p", ShareGateway.allowed(m, p, b))
            try {
                gateway().send(m, p, b)
                fail("$m $p was sent")
            } catch (_: IllegalArgumentException) {
                // Refused before anything else.
            }
        }
        assertTrue(service.requests.isEmpty())
    }

    @Test
    fun theSitesPolicyIsAnHttpsDnsNameOnPort443AndOwnerPathsOnly() {
        for (bad in listOf("", "localhost", "photos", "1.2.3.4", "[::1]", "a.example:8443", "a.example/x", "user@a.example", "https://a.example", "A.example", "a..example")) {
            assertNull(bad, SharePolicy.forSite(bad))
        }
        val p = SharePolicy.forSite("d1234.cloudfront.net")!!
        assertEquals("https://d1234.cloudfront.net/api/owner/ping", p.url("/api/owner/ping"))
        p.check("https://d1234.cloudfront.net/api/owner/ping")
        p.check("https://d1234.cloudfront.net:443/api/owner/shares")
        val refused = listOf(
            "http://d1234.cloudfront.net/api/owner/ping", "https://evil.example/api/owner/ping", "https://x.d1234.cloudfront.net/api/owner/ping",
            "https://d1234.cloudfront.net:8443/api/owner/ping", "https://u@d1234.cloudfront.net/api/owner/ping", "https://d1234.cloudfront.net/api/owner/ping?a=b",
            "https://d1234.cloudfront.net/api/owner/ping#x", "https://d1234.cloudfront.net/api/shares/x", "https://d1234.cloudfront.net/",
        )
        for (url in refused) assertTrue(url, runCatching { p.check(url) }.exceptionOrNull() is NetError)
    }

    @Test
    fun cancelEndsARequestThatWaitsForASlowService() {
        service.fault = FakeShareService.Fault.Slow(10_000)
        val transport = JdkTransport(allowCleartext = true)
        val g = gateway(transport = transport)
        val started = System.nanoTime()
        Thread {
            Thread.sleep(300)
            g.cancel()
        }.start()
        try {
            g.send("GET", "/api/owner/ping")
            fail("answered")
        } catch (_: RequestStopped) {
            // The caller's own end.
        }
        assertTrue("ended at once, not when the service answered", System.nanoTime() - started < 5_000_000_000L)
    }

    @Test
    fun anEndlessAnswerEndsAtTheCapWithoutReadingOn() {
        service.fault = FakeShareService.Fault.Endless
        val started = System.nanoTime()
        assertTrue(expectNet { gateway().send("GET", "/api/owner/ping") } is NetError.BadAnswer)
        assertTrue("stopped at the cap, not at the end of the stream", System.nanoTime() - started < 3_000_000_000L)
    }

    @Test
    fun aWholeRequestHasADeadlineEvenWhenTheServiceIsSlowOrDripsItsAnswer() {
        for (fault in listOf(FakeShareService.Fault.Slow(10_000), FakeShareService.Fault.Drip(1_000, 100))) {
            service.fault = fault
            val started = System.nanoTime()
            val e = expectNet { gateway(deadlineMs = 400).send("GET", "/api/owner/ping") }
            assertTrue("$fault: an unreachable service, not the user's stop: $e", e is NetError.Unreachable)
            assertTrue("$fault: ended by the deadline", System.nanoTime() - started < 4_000_000_000L)
        }
        assertEquals(30_000L, ShareGateway.DEADLINE_MS)
        assertEquals("${com.markfoundry.gallery.AppInfo.NAME}-share-links", ShareGateway.USER_AGENT)
    }
}
