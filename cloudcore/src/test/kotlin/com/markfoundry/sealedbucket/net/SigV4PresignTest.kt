package com.markfoundry.sealedbucket.net

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Query-string signing (docs/WEB_SHARING.md section 4). The documentation's presigned example (virtual-host form) through the lower-level
 * [SigV4.presignPath], and a path-style Backblaze-shaped address whose signature was computed independently, with Python's `hmac` and `hashlib` over
 * the canonical request written out by hand. The example key is built at runtime, so no key-shaped literal sits in the source.
 */
class SigV4PresignTest {
    private val credentials = BucketCredentials("AKIA" + "IOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLE" + "KEY")

    /** The query of an address as name and value, in its order. */
    private fun query(url: String) = url.substringAfter('?').split('&').map { it.substringBefore('=') to it.substringAfter('=') }

    @Test
    fun theDocumentationsPresignedGetIsReproduced() {
        val p = SigV4.presignPath(credentials, "us-east-1", "examplebucket.s3.amazonaws.com", "/test.txt", "20130524T000000Z", 86_400)
        assertEquals("aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404", p.signature)
        assertTrue(p.url, p.url.startsWith("https://examplebucket.s3.amazonaws.com/test.txt?"))
        assertEquals(
            listOf(
                "X-Amz-Algorithm" to "AWS4-HMAC-SHA256",
                "X-Amz-Credential" to "${credentials.keyId}%2F20130524%2Fus-east-1%2Fs3%2Faws4_request",
                "X-Amz-Date" to "20130524T000000Z",
                "X-Amz-Expires" to "86400",
                "X-Amz-SignedHeaders" to "host",
                "X-Amz-Signature" to p.signature,
            ),
            query(p.url),
        )
    }

    @Test
    fun aPathStyleAddressMatchesAnIndependentComputation() {
        // A dotted bucket, a folder with a space, a share manifest's name, a week: Python's hmac gave this signature for the same request.
        val p = SigV4.presign(credentials, "us-west-004", "s3.us-west-004.backblazeb2.com", "my.bucket", "my photos/s/0123456789abcdef0123456789abcdef", "20261229T103000Z", 604_800)
        assertEquals("c0c3fcb1dfd8344d0e50a135e218ffdf79547d328aab8f196fc64761cc698c86", p.signature)
        assertEquals("https://s3.us-west-004.backblazeb2.com/my.bucket/my%20photos/s/0123456789abcdef0123456789abcdef", p.url.substringBefore('?'))
        assertEquals("604800", query(p.url).toMap()["X-Amz-Expires"])
        assertEquals("the signature is the last field, after the signed query", "X-Amz-Signature", query(p.url).last().first)
    }

    @Test
    fun aKeyWithAPlusATildeSpacesAndOtherLettersMatchesAnIndependentComputation() {
        // Python's hmac and its own RFC 3986 encoder gave this signature for the same request.
        val p = SigV4.presign(credentials, "us-west-004", "s3.us-west-004.backblazeb2.com", "my.bucket", "Fotos \u00e9t\u00e9/a+b~c d/s/0123456789abcdef0123456789abcdef", "20261229T103000Z", 3600)
        assertEquals("ebeff814ed23c7be81265483bc71a3039e6d0551f31aaa5b57e10f4b73324628", p.signature)
        assertEquals("https://s3.us-west-004.backblazeb2.com/my.bucket/Fotos%20%C3%A9t%C3%A9/a%2Bb~c%20d/s/0123456789abcdef0123456789abcdef", p.url.substringBefore('?'))
    }

    /** The shared vectors (`vectors/sigv4`): the same signature and, byte for byte, the same address in every port. */
    @Test
    fun everyPresignedRequestOfTheSharedVectorsGivesTheAddressTheFileSays() {
        val v = SigV4Vectors.read()
        val cases = v.getJSONArray("presigned")
        assertEquals(5, cases.length())
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val p = SigV4.presignPath(SigV4Vectors.signer(v, c), c.getString("region"), c.getString("host"), c.getString("path"), c.getString("date"), c.getLong("expires"))
            assertEquals(c.getString("name"), c.getString("signature"), p.signature)
            assertEquals(c.getString("name"), String(Base64.getUrlDecoder().decode(c.getString("url"))), p.url)
        }
    }

    @Test
    fun aLifeOfOneSecondToSevenDaysIsAcceptedAndNothingElse() {
        for (ok in listOf(1L, 60L, 604_800L)) SigV4.presign(credentials, "r1", "h.example", "b", "k", "20261229T103000Z", ok)
        for (bad in listOf(0L, -1L, 604_801L, Long.MAX_VALUE)) {
            try {
                SigV4.presign(credentials, "r1", "h.example", "b", "k", "20261229T103000Z", bad)
                fail("$bad seconds was signed")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun theSignatureDependsOnEverySignedPart() {
        fun sig(region: String = "r1", host: String = "h.example", bucket: String = "b", key: String = "o/k", at: String = "20261229T103000Z", life: Long = 3600, who: BucketCredentials = credentials) =
            SigV4.presign(who, region, host, bucket, key, at, life).signature
        val base = sig()
        for ((what, other) in mapOf(
            "region" to sig(region = "r2"), "host" to sig(host = "g.example"), "bucket" to sig(bucket = "c"), "key" to sig(key = "o/l"),
            "time" to sig(at = "20261229T103001Z"), "life" to sig(life = 3601), "secret" to sig(who = BucketCredentials(credentials.keyId, credentials.secret + "x")),
            "key id" to sig(who = BucketCredentials(credentials.keyId + "X", credentials.secret)),
        )) assertFalse("$what is signed", other == base)
    }

    @Test
    fun onlyAGetIsPresigned() {
        try {
            SigV4.presignPath(credentials, "r1", "h.example", "/b/k", "20261229T103000Z", 60, "PUT")
            fail("a PUT was presigned")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aBadDateIsRefused() {
        for (bad in listOf("2026-12-29T10:30:00Z", "20261229T103000", "20261229 103000Z")) {
            try {
                SigV4.presign(credentials, "r1", "h.example", "b", "k", bad, 60)
                fail("$bad was signed")
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
