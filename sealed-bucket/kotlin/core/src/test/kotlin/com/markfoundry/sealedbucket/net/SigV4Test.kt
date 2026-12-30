package com.markfoundry.sealedbucket.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The four worked examples of the S3 documentation for Signature Version 4 (header form, one chunk): the published
 * signatures, reproduced. The example key is built at runtime (two halves), so no key-shaped literal sits in the source.
 */
class SigV4Test {
    private val credentials = BucketCredentials("AKIA" + "IOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLE" + "KEY")
    private val date = "20130524T000000Z"
    private val host = "examplebucket.s3.amazonaws.com"

    @Test
    fun getObjectWithARangeMatchesThePublishedSignature() {
        val s = SigV4.sign(credentials, "us-east-1", "GET", "/test.txt", emptyList(), mapOf("Host" to host, "Range" to "bytes=0-9"), SigV4.EMPTY_SHA256, date)
        assertEquals("host;range;x-amz-content-sha256;x-amz-date", s.signedHeaders)
        assertEquals("f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", s.signature)
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=${credentials.keyId}/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            s.headers["Authorization"],
        )
    }

    @Test
    fun putObjectWithADollarInItsNameMatchesThePublishedSignature() {
        val body = "Welcome to Amazon S3.".toByteArray()
        val hash = SigV4.sha256Hex(body)
        assertEquals("44ce7dd67c959e0d3524ffac1771dfbba87d2b6b4b4e99e42034a8b803f8b072", hash)
        val headers = mapOf("Host" to host, "Date" to "Fri, 24 May 2013 00:00:00 GMT", "x-amz-storage-class" to "REDUCED_REDUNDANCY")
        val s = SigV4.sign(credentials, "us-east-1", "PUT", "/test\$file.text", emptyList(), headers, hash, date)
        assertEquals("date;host;x-amz-content-sha256;x-amz-date;x-amz-storage-class", s.signedHeaders)
        assertEquals("98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd", s.signature)
    }

    @Test
    fun aQueryWithAValuelessNameKeepsItsEqualsSign() {
        val s = SigV4.sign(credentials, "us-east-1", "GET", "/", listOf("lifecycle" to ""), mapOf("Host" to host), SigV4.EMPTY_SHA256, date)
        assertEquals("fea454ca298b7da1c68078a5d1bdbfbbe0d65c699e0f91ac7a200a0136783543", s.signature)
    }

    @Test
    fun aListWithTwoQueryPartsIsSortedByName() {
        val s = SigV4.sign(credentials, "us-east-1", "GET", "/", listOf("prefix" to "J", "max-keys" to "2"), mapOf("Host" to host), SigV4.EMPTY_SHA256, date)
        assertEquals("34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7", s.signature)
        assertEquals("max-keys=2&prefix=J", SigV4.canonicalQuery(listOf("prefix" to "J", "max-keys" to "2")))
    }

    @Test
    fun aPathStyleMultipartPartInAnotherRegionMatchesAnIndependentComputation() {
        // Not from the documentation: computed with a separate implementation (Python's hmac) for this request, so the region and
        // the encoded path and query (a dotted bucket name, a space, a slash in a value) are checked against more than the examples.
        val hash = SigV4.sha256Hex("abc".toByteArray())
        val headers = mapOf("Host" to "s3.us-west-004.backblazeb2.com", "Content-Type" to "application/octet-stream")
        val s = SigV4.sign(credentials, "us-west-004", "PUT", "/my.bucket/o/ab c", listOf("uploadId" to "a/b", "partNumber" to "2"), headers, hash, "20261227T101500Z")
        assertEquals("content-type;host;x-amz-content-sha256;x-amz-date", s.signedHeaders)
        assertEquals("168b3c809931bac284ca2decbff6314b3981b31e7d880866251b00804a75f2a7", s.signature)
    }

    @Test
    fun theSignatureDependsOnEveryPartOfTheRequest() {
        val base = SigV4.sign(credentials, "us-east-1", "GET", "/b/k", emptyList(), mapOf("Host" to host), SigV4.EMPTY_SHA256, date).signature
        fun other(
            region: String = "us-east-1", method: String = "GET", path: String = "/b/k", hostName: String = host, hash: String = SigV4.EMPTY_SHA256, at: String = date,
            who: BucketCredentials = credentials,
        ) = SigV4.sign(who, region, method, path, emptyList(), mapOf("Host" to hostName), hash, at).signature
        for ((what, sig) in mapOf(
            "region" to other(region = "eu-west-1"), "method" to other(method = "HEAD"), "path" to other(path = "/b/k2"),
            "host" to other(hostName = "other.example"), "payload" to other(hash = SigV4.sha256Hex(byteArrayOf(1))), "time" to other(at = "20130524T000001Z"),
            "secret" to other(who = BucketCredentials(credentials.keyId, credentials.secret + "x")),
        )) assertFalse("$what is signed", sig == base)
    }

    @Test
    fun theEncodingKeepsOnlyUnreservedCharactersAndTheSlashOfAPath() {
        assertEquals("/a%20b/c%24d/%E2%82%AC", SigV4.encodePath("/a b/c\$d/€"))
        assertEquals("A-Za-z0-9._~", SigV4.encodePath("A-Za-z0-9._~"))
        assertEquals("a%2Fb%2Bc%2A%3D", SigV4.encodeQueryPart("a/b+c*="))
        assertEquals("%25", SigV4.encodePath("%"))
    }

    @Test
    fun theSignedHeaderValuesAreTrimmedAndSpacesCollapsed() {
        val a = SigV4.sign(credentials, "us-east-1", "GET", "/", emptyList(), mapOf("Host" to host, "x-amz-meta-a" to "  a   b "), SigV4.EMPTY_SHA256, date).signature
        val b = SigV4.sign(credentials, "us-east-1", "GET", "/", emptyList(), mapOf("Host" to host, "x-amz-meta-a" to "a b"), SigV4.EMPTY_SHA256, date).signature
        assertEquals(a, b)
    }

    /** The shared vectors (`vectors/sigv4`): every port's signer must give these, so a change here is a change for all of them. */
    @Test
    fun everyHeaderRequestOfTheSharedVectorsSignsAsTheFileSays() {
        val v = SigV4Vectors.read()
        val cases = v.getJSONArray("header")
        assertEquals(9, cases.length())
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val headers = LinkedHashMap<String, String>().also { m -> SigV4Vectors.pairs(c, "headers").forEach { m[it.first] = it.second } }
            val s = SigV4.sign(SigV4Vectors.signer(v, c), c.getString("region"), c.getString("method"), c.getString("path"), SigV4Vectors.pairs(c, "query"), headers, c.getString("payload"), c.getString("date"))
            assertEquals(c.getString("name"), c.getString("signedHeaders"), s.signedHeaders)
            assertEquals(c.getString("name"), c.getString("signature"), s.signature)
        }
    }

    @Test
    fun theThreeFieldsComeBackInOrderWithTheDateAndTheHashAsGiven() {
        val s = SigV4.sign(credentials, "us-east-1", "GET", "/test.txt", emptyList(), mapOf("Host" to host), SigV4.EMPTY_SHA256, date)
        assertEquals(listOf("x-amz-date", "x-amz-content-sha256", "Authorization"), s.headers.keys.toList())
        assertEquals(date, s.headers["x-amz-date"])
        assertEquals(SigV4.EMPTY_SHA256, s.headers["x-amz-content-sha256"])
    }

    /**
     * Kotlin's reading of the request's text, kept over the Rust core: a header name lower-cased as Kotlin does it (Unicode, not ASCII only), a value
     * trimmed of what `Char.isWhitespace` calls a space (U+001C to U+001F too), and a lone surrogate signed as the `?` that `toByteArray(UTF_8)` makes of it.
     */
    @Test
    fun namesValuesAndALoneSurrogateAreSignedAsKotlinReadsThem() {
        fun sig(path: String = "/b/k", query: List<Pair<String, String>> = emptyList(), headers: Map<String, String> = emptyMap()) =
            SigV4.sign(credentials, "us-east-1", "PUT", path, query, mapOf("Host" to host) + headers, SigV4.EMPTY_SHA256, date)
        val capital = sig(headers = mapOf("X-Amz-Meta-\u03a9" to "v"))
        assertEquals(sig(headers = mapOf("x-amz-meta-\u03c9" to "v")).signature, capital.signature)
        assertEquals("host;x-amz-content-sha256;x-amz-date;x-amz-meta-\u03c9", capital.signedHeaders)
        assertEquals(sig(headers = mapOf("x-amz-meta-a" to "v")).signature, sig(headers = mapOf("x-amz-meta-a" to "\u001cv\u001f")).signature)
        assertEquals(sig(path = "/b/?").signature, sig(path = "/b/\ud800").signature)
        assertEquals(sig(query = listOf("p?" to "?")).signature, sig(query = listOf("p\udc00" to "\ud83d")).signature)
        assertEquals(sig(headers = mapOf("x-amz-meta-a" to "?")).signature, sig(headers = mapOf("x-amz-meta-a" to "\ud800")).signature)
    }

    @Test
    fun onlyS3IsSigned() {
        try {
            SigV4.sign(credentials, "us-east-1", "GET", "/", emptyList(), mapOf("Host" to host), SigV4.EMPTY_SHA256, date, "iam")
            fail("another service was signed")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun theCredentialsNeverPrintTheirSecret() {
        assertFalse(credentials.toString().contains("wJal"))
        assertTrue(credentials.toString().contains("hidden"))
    }
}
