package com.markfoundry.sealedbucket.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BucketPolicyTest {
    private val policy = BucketPolicy.forDestination("s3.us-west-004.backblazeb2.com", "my.photos")!!

    private fun refused(url: String): NetError = try {
        policy.check(url)
        fail("$url was allowed")
        error("unreachable")
    } catch (e: NetError) {
        e
    }

    @Test
    fun theSavedHostAndBucketPassOnHttpsPort443() {
        for (u in listOf(
            "https://s3.us-west-004.backblazeb2.com/my.photos",
            "https://s3.us-west-004.backblazeb2.com/my.photos/o/abc",
            "https://s3.us-west-004.backblazeb2.com:443/my.photos/o/abc?x=1",
            "https://S3.US-WEST-004.BACKBLAZEB2.COM/my.photos/o/abc",
        )) assertNotNull(u, policy.check(u))
    }

    @Test
    fun anythingButTheExactHostOnHttpsIsRefused() {
        assertTrue(refused("http://s3.us-west-004.backblazeb2.com/my.photos/o") is NetError.InsecureUrl)
        assertTrue(refused("https://evil.example.com/my.photos/o") is NetError.HostNotAllowed)
        assertTrue(refused("https://my.photos.s3.us-west-004.backblazeb2.com/o") is NetError.HostNotAllowed)
        assertTrue(refused("https://x.s3.us-west-004.backblazeb2.com/my.photos/o") is NetError.HostNotAllowed)
        assertTrue(refused("https://s3.us-west-004.backblazeb2.com.evil.example/my.photos/o") is NetError.HostNotAllowed)
        assertTrue(refused("https://s3.us-west-004.backblazeb2.com:8443/my.photos/o") is NetError.HostNotAllowed)
        assertTrue(refused("https://user@s3.us-west-004.backblazeb2.com/my.photos/o") is NetError.BadUrl)
        assertTrue(refused("https://user:pw@s3.us-west-004.backblazeb2.com/my.photos/o") is NetError.BadUrl)
        assertTrue(refused("https://127.0.0.1/my.photos/o") is NetError.HostNotAllowed)
        assertTrue(refused("https://[::1]/my.photos/o") is NetError.BadUrl || refused("https://[::1]/my.photos/o") is NetError.HostNotAllowed)
        assertTrue(refused("not a url") is NetError.BadUrl)
        assertTrue(refused("//s3.us-west-004.backblazeb2.com/my.photos") is NetError.BadUrl)
    }

    @Test
    fun aPathOutsideTheSavedBucketIsRefused() {
        assertTrue(refused("https://s3.us-west-004.backblazeb2.com/other/o") is NetError.BadUrl)
        assertTrue(refused("https://s3.us-west-004.backblazeb2.com/my.photos2/o") is NetError.BadUrl)
        assertTrue(refused("https://s3.us-west-004.backblazeb2.com/") is NetError.BadUrl)
        assertTrue(refused("https://s3.us-west-004.backblazeb2.com/my.photos/o#frag") is NetError.BadUrl)
    }

    @Test
    fun aDestinationWithAnAddressALocalNameOrABadBucketIsNoPolicyAtAll() {
        for ((h, b) in listOf("127.0.0.1" to "photos", "localhost" to "photos", "1.2.3.4" to "photos", "[::1]" to "photos", "s3.example.com:8443" to "photos", "http://s3.example.com" to "photos", "S3.Example.com" to "photos", "s3.example.com" to "Bad Bucket", "s3.example.com" to "")) {
            assertNull("$h $b", BucketPolicy.forDestination(h, b))
        }
        assertEquals("s3.example.com", BucketPolicy.forDestination("s3.example.com", "photos")!!.hostHeader)
    }

    @Test
    fun theTestPolicyNamesExactlyOnePortOverHttp() {
        val t = BucketPolicy.forLocalTests("127.0.0.1", "photos", 4000)
        assertNotNull(t.check("http://127.0.0.1:4000/photos/o"))
        assertEquals("127.0.0.1:4000", t.hostHeader)
        for (u in listOf("http://127.0.0.1:4001/photos/o", "http://127.0.0.1/photos/o", "https://127.0.0.1:4000/photos/o", "http://localhost:4000/photos/o")) {
            try {
                t.check(u)
                fail("$u allowed")
            } catch (_: NetError) {
            }
        }
    }
}
