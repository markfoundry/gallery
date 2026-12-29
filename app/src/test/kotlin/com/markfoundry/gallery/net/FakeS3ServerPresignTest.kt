package com.markfoundry.gallery.net

import java.net.HttpURLConnection
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fake bucket checks a presigned request on its own (docs/WEB_SHARING.md section 4), so a signer that agrees with itself but not with S3 fails, and
 * a request after its life is refused. Addresses are made by [SigV4.presign] for `127.0.0.1:<port>`; the test reaches the fake over plain http (the
 * signature covers the `Host`, not the scheme).
 */
class FakeS3ServerPresignTest {
    private val server = FakeS3Server()
    private val signedAt = "20261229T103000Z"
    private val signedAtMs = java.time.Instant.parse("2026-12-29T10:30:00Z").toEpochMilli()
    private val body = ByteArray(5000) { (it * 7).toByte() }

    init {
        server.objects["phone/o/abc"] = FakeS3Server.Stored(body, emptyMap())
        server.presignClockMs = { signedAtMs + 1000 }
    }

    @After
    fun close() = server.close()

    private fun presign(key: String = "phone/o/abc", life: Long = 3600, who: BucketCredentials = server.credentials, region: String = server.region) =
        SigV4.presign(who, region, "127.0.0.1:${server.port}", server.bucket, key, signedAt, life).url

    private class Answer(val code: Int, val contentRange: String?, val body: ByteArray, val error: String)

    private fun get(url: String, range: String? = "bytes=10-19", extra: Map<String, String> = emptyMap()): Answer {
        val c = java.net.URI(url.replaceFirst("https://", "http://")).toURL().openConnection() as HttpURLConnection
        try {
            range?.let { c.setRequestProperty("Range", it) }
            for ((k, v) in extra) c.setRequestProperty(k, v)
            val code = c.responseCode
            val bytes = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            return Answer(code, c.getHeaderField("Content-Range"), bytes, if (code >= 400) String(bytes) else "")
        } finally {
            c.disconnect()
        }
    }

    @Test
    fun aPresignedRangedGetIsAnsweredWithTheRange() {
        val a = get(presign())
        assertEquals(206, a.code)
        assertEquals("bytes 10-19/5000", a.contentRange)
        assertArrayEquals(body.copyOfRange(10, 20), a.body)
        assertTrue(server.requests.single().signatureOk)
        assertEquals(200, get(presign(), range = null).code)
    }

    @Test
    fun itIsRefusedOnceItsLifeHasPassedAndNotBefore() {
        val url = presign(life = 60)
        server.presignClockMs = { signedAtMs + 60_000 }
        assertEquals("the last moment still reads", 206, get(url).code)
        server.presignClockMs = { signedAtMs + 60_001 }
        val late = get(url)
        assertEquals(403, late.code)
        assertTrue(late.error, "AccessDenied" in late.error && "expired" in late.error)
    }

    @Test
    fun aChangedAddressIsRefused() {
        val url = presign()
        for ((what, other) in mapOf(
            "another object" to url.replace("/o/abc?", "/o/abd?"),
            "a longer life" to url.replace("X-Amz-Expires=3600", "X-Amz-Expires=3601"),
            "a changed signature" to url.dropLast(1) + (if (url.last() == '0') "1" else "0"),
            "another region" to presign(region = "us-east-1"),
            "another key" to presign(who = BucketCredentials(server.credentials.keyId, server.credentials.secret + "x")),
        )) {
            val a = get(other)
            assertEquals(what, 403, a.code)
            assertFalse(what, server.requests.last().signatureOk)
        }
        assertTrue("another key id is its own error", "InvalidAccessKeyId" in get(presign(who = BucketCredentials("other-id", server.credentials.secret))).error)
    }

    @Test
    fun aHeaderSignatureAndAQuerySignatureTogetherAreRefused() {
        val a = get(presign(), extra = mapOf("Authorization" to "AWS4-HMAC-SHA256 Credential=x"))
        assertEquals(403, a.code)
        assertEquals("only one way of signing is allowed", server.requests.last().problem)
    }

    @Test
    fun aLifeOutsideOneSecondToSevenDaysIsRefusedWhateverItsSignature() {
        val url = presign()
        for (life in listOf("0", "604801", "-1", "1e3")) {
            val a = get(url.replace("X-Amz-Expires=3600", "X-Amz-Expires=$life"))
            assertEquals(life, 400, a.code)
            assertTrue(a.error, "AuthorizationQueryParametersError" in a.error)
        }
    }
}
