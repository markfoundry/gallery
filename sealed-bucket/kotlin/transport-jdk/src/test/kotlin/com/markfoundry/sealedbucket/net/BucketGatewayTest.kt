package com.markfoundry.sealedbucket.net

import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The gateway against the fake bucket over a real socket: what it sends, what it refuses, and that it never follows a redirect. */
class BucketGatewayTest {
    private val server = FakeS3Server()
    private val other = FakeS3Server()
    private val consent = AtomicBoolean(true)
    private val transport = JdkTransport(allowCleartext = true)

    @After
    fun stop() {
        server.close()
        other.close()
    }

    private fun gateway(s: FakeS3Server = server, creds: BucketCredentials = s.credentials, region: String = s.region) =
        BucketGateway(BucketPolicy.forLocalTests("127.0.0.1", s.bucket, s.port), transport, { _, _ -> consent.get() }, { creds }, region)

    private fun put(g: BucketGateway, key: String, body: ByteArray, meta: Map<String, String> = emptyMap()): HttpResponse =
        g.send(BucketCall("PUT", key, headers = mapOf("Content-Type" to "application/octet-stream") + meta, body = BucketBody(body.size.toLong()) { it.write(body) }, payloadSha256 = SigV4.sha256Hex(body)))

    private fun expectNet(block: () -> Unit): NetError = try {
        block()
        fail("expected a NetError")
        error("unreachable")
    } catch (e: NetError) {
        e
    }

    @Test
    fun aPutIsSignedWithTheRealPayloadHashAndSendsOnlyTheAllowedHeaders() {
        val body = ByteArray(5000) { (it * 31).toByte() }
        put(gateway(), "o/abc", body, mapOf("x-amz-meta-gcb-m" to "tag")).close()
        val seen = server.requests.single()
        assertTrue(seen.problem, seen.signatureOk)
        assertEquals(SigV4.sha256Hex(body), seen.headers["x-amz-content-sha256"])
        assertEquals("application/octet-stream", seen.headers["content-type"])
        assertEquals(BucketGateway.USER_AGENT, seen.headers["user-agent"])
        assertEquals("tag", server.objects.getValue("o/abc").meta["x-amz-meta-gcb-m"])
        assertArrayEquals(body, server.objects.getValue("o/abc").bytes)
        // Nothing but the allowed names, plus what the connection itself needs: no cookie, referer, origin or identifier.
        val allowed = setOf("authorization", "x-amz-date", "x-amz-content-sha256", "x-amz-meta-gcb-m", "content-type", "range", "user-agent")
        val plumbing = setOf("host", "connection", "content-length", "accept", "accept-encoding", "cache-control", "pragma")
        assertEquals(emptySet<String>(), seen.headers.keys - allowed - plumbing)
        for (bad in listOf("cookie", "referer", "origin", "x-requested-with", "x-forwarded-for")) assertNull(bad, seen.headers[bad])
        assertEquals("identity", seen.headers["accept-encoding"])
    }

    @Test
    fun noConsentMeansNoSocketAndWithdrawingStopsTheNextRequest() {
        consent.set(false)
        val e = expectNet { gateway().send(BucketCall("HEAD", null)).close() }
        assertTrue(e.toString(), e is NetError.ConsentRequired)
        assertEquals(0, server.requests.size)
        consent.set(true)
        gateway().send(BucketCall("HEAD", null)).close()
        assertEquals(1, server.requests.size)
        consent.set(false)
        expectNet { put(gateway(), "o/x", ByteArray(10)).close() }
        assertEquals("withdrawn: not one more request", 1, server.requests.size)
    }

    @Test
    fun aHeaderThatIsNotOnTheListIsRefusedBeforeAnySocketIsOpened() {
        for (name in listOf("Cookie", "Referer", "Origin", "Authorization", "X-Amz-Date", "x-amz-storage-class", "X-Forwarded-For", "User-Agent", "Host", "Expect")) {
            val e = expectNet { gateway().send(BucketCall("GET", "o/x", headers = mapOf(name to "v"))).close() }
            assertTrue("$name -> $e", e is NetError.BadRequestHeader)
        }
        assertEquals(0, server.requests.size)
        for (name in listOf("Range", "range", "Content-Type", "x-amz-meta-gcb-m", "X-Amz-Meta-Other")) assertTrue(name, BucketGateway.allowed(name))
    }

    @Test
    fun aRedirectIsNeverFollowedAndTheOtherHostSeesNothing() {
        server.inject(fault = FakeS3Server.Fault.Status(307, headers = mapOf("Location" to "http://127.0.0.1:${other.port}/${other.bucket}/o/x"))) { true }
        val e = expectNet { gateway().send(BucketCall("GET", "o/x")).close() }
        assertEquals(NetError.HttpStatus(307), e)
        assertEquals(1, server.requests.size)
        assertEquals("the Authorization header never reached another host", 0, other.requests.size)
    }

    @Test
    fun everyRedirectStatusIsAnError() {
        for (code in listOf(301, 302, 303, 307, 308)) {
            server.inject(fault = FakeS3Server.Fault.Status(code, headers = mapOf("Location" to "http://127.0.0.1:${other.port}/x"))) { true }
            assertEquals(NetError.HttpStatus(code), expectNet { gateway().send(BucketCall("HEAD", "o/x")).close() })
        }
        assertEquals(0, other.requests.size)
    }

    @Test
    fun aWrongKeyAndAWrongSecretAreAnswered403WithTheCodeInTheErrorText() {
        val wrongId = gateway(creds = BucketCredentials("NOTTHEKEY00000001", "x")).send(BucketCall("HEAD", null))
        assertEquals(403, wrongId.code)
        wrongId.close()
        val wrongSecret = gateway(creds = BucketCredentials(server.credentials.keyId, "wrong" + "secret")).send(BucketCall("GET", "o/x"))
        assertEquals(403, wrongSecret.code)
        assertTrue(String(wrongSecret.errorBody), "SignatureDoesNotMatch" in String(wrongSecret.errorBody))
        wrongSecret.close()
    }

    @Test
    fun theErrorTextIsCappedAt4KiB() {
        server.inject(fault = FakeS3Server.Fault.Status(500, "InternalError", "x".repeat(20_000))) { true }
        gateway().send(BucketCall("GET", "o/x")).use { r ->
            assertEquals(500, r.code)
            assertEquals(4096, r.errorBody.size)
        }
    }

    @Test
    fun aHeadGivesTheLengthAndNoBodyAndARangedGetGivesTheWindow() {
        val body = ByteArray(3000) { it.toByte() }
        put(gateway(), "o/r", body).close()
        gateway().send(BucketCall("HEAD", "o/r")).use { r ->
            assertEquals(200, r.code)
            assertEquals("3000", r.header("Content-Length"))
            assertNull(r.body)
        }
        gateway().send(BucketCall("GET", "o/r", headers = mapOf("Range" to "bytes=100-199"))).use { r ->
            assertEquals(206, r.code)
            assertArrayEquals(body.copyOfRange(100, 200), r.body!!.readBytes())
        }
        gateway().send(BucketCall("HEAD", "o/missing")).use { assertEquals(404, it.code) }
        assertTrue(server.requests.all { it.signatureOk })
    }

    @Test
    fun aKeyWithSpacesAndSymbolsAndADottedBucketAreSignedAsSent() {
        val dotted = FakeS3Server(bucket = "my.photos.2026")
        try {
            val g = gateway(dotted)
            put(g, "pre fix/o/a b\$c+d", ByteArray(7)).close()
            assertTrue(dotted.requests.single().problem, dotted.requests.single().signatureOk)
            assertTrue(dotted.objects.containsKey("pre fix/o/a b\$c+d"))
            // A query with a value that needs encoding.
            g.send(BucketCall("GET", null, query = listOf("list-type" to "2", "prefix" to "pre fix/o/", "max-keys" to "1"))).close()
            assertTrue(dotted.requests.last().problem, dotted.requests.last().signatureOk)
        } finally {
            dotted.close()
        }
    }

    @Test
    fun aDroppedConnectionIsAnUnreachableErrorThatCanBeRetried() {
        // The JDK itself repeats an idempotent request once when a connection is dropped, so more than one is dropped.
        server.inject(times = 5, fault = FakeS3Server.Fault.Drop) { true }
        val e = expectNet { gateway().send(BucketCall("HEAD", "o/x")).close() }
        assertTrue(e.toString(), e is NetError.Unreachable)
        assertTrue(e.retryable)
    }

    @Test
    fun consentIsAskedForTheDestinationsOwnHostAndBucket() {
        val asked = ArrayList<Pair<String, String>>()
        val g = BucketGateway(BucketPolicy.forLocalTests("127.0.0.1", server.bucket, server.port), transport, { h, b -> asked += h to b; false }, { server.credentials }, server.region)
        expectNet { g.send(BucketCall("HEAD", null)).close() }
        assertEquals(listOf("127.0.0.1" to server.bucket), asked)
        // Consent given for another bucket on the same host is not consent for this one.
        val other = BucketGateway(BucketPolicy.forLocalTests("127.0.0.1", server.bucket, server.port), transport, { h, b -> h == "127.0.0.1" && b == "another" }, { server.credentials }, server.region)
        expectNet { other.send(BucketCall("HEAD", null)).close() }
        assertEquals(0, server.requests.size)
    }
}
