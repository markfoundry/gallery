package com.markfoundry.sealedbucket.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BucketEndpointTest {
    private fun host(text: String) = BucketEndpoint.host(text)

    @Test
    fun aDnsNameIsTakenWithOrWithoutHttpsAndASlash() {
        for (t in listOf("s3.us-west-004.backblazeb2.com", " S3.US-WEST-004.BACKBLAZEB2.COM ", "https://s3.us-west-004.backblazeb2.com", "https://s3.us-west-004.backblazeb2.com/", "abc123.r2.cloudflarestorage.com")) {
            assertEquals(t, BucketEndpoint.Host.Ok(t.trim().lowercase().removePrefix("https://").removeSuffix("/")), host(t))
        }
    }

    @Test
    fun anAddressIsRefusedInEveryWritingOfIt() {
        for (t in listOf("1.2.3.4", "10.0.0.1", "192.168.1.5", "127.0.0.1", "https://8.8.8.8", "0x7f.0.0.1", "[::1]", "::1", "[2001:db8::1]", "2130706433", "1.2.3")) {
            val r = host(t)
            assertEquals("$t -> $r", false, r is BucketEndpoint.Host.Ok)
        }
        assertEquals(BucketEndpoint.Host.AnAddress, host("1.2.3.4"))
    }

    @Test
    fun localhostAndNamesWithoutADotAreRefused() {
        for (t in listOf("localhost", "intranet", "my.localhost", "a.localhost")) assertEquals(t, false, host(t) is BucketEndpoint.Host.Ok)
    }

    @Test
    fun aPortAPathAUserNameAnotherSchemeAndSpacesAreRefused() {
        assertEquals(BucketEndpoint.Host.NotHttps, host("http://s3.example.com"))
        assertEquals(BucketEndpoint.Host.NotHttps, host("ftp://s3.example.com"))
        for (t in listOf("s3.example.com:443", "s3.example.com:8443", "s3.example.com/bucket", "user@s3.example.com", "user:pw@s3.example.com", "s3.example.com?x=1", "s3.example.com#x", "s3.example.com\\x")) {
            assertEquals(t, BucketEndpoint.Host.HasPortPathOrUser, host(t))
        }
        for (t in listOf("s3 .example.com", "s3.exa mple.com", "s3.exämple.com", "s3..example.com", "-s3.example.com", "s3-.example.com", ".example.com", "example.com.")) {
            assertEquals(t, false, host(t) is BucketEndpoint.Host.Ok)
        }
        assertEquals(BucketEndpoint.Host.Empty, host("  "))
        assertEquals(BucketEndpoint.Host.Empty, host("https://"))
    }

    @Test
    fun aBucketNameFollowsTheRulesOfS3R2AndB2() {
        assertEquals("my-photos", BucketEndpoint.bucket(" my-photos "))
        assertEquals("my.photos.2026", BucketEndpoint.bucket("my.photos.2026"))
        for (t in listOf("ab", "My-Photos", "-photos", "photos-", ".photos", "pho..tos", "pho tos", "pho/tos", "1.2.3.4", "x".repeat(64), "")) assertNull(t, BucketEndpoint.bucket(t))
    }

    @Test
    fun aPrefixIsEmptyOrAFolderPathWithATrailingSlash() {
        assertEquals("", BucketEndpoint.prefix(""))
        assertEquals("", BucketEndpoint.prefix(" / "))
        assertEquals("phone/", BucketEndpoint.prefix("phone"))
        assertEquals("a/b/", BucketEndpoint.prefix("/a/b/"))
        for (t in listOf("a/../b", "..", "a//b", "a\\b", "a\u0001b", "x".repeat(101))) assertNull(t, BucketEndpoint.prefix(t))
    }

    @Test
    fun aRegionIsALowerCaseWordOfDashesAndDigits() {
        assertEquals("us-west-004", BucketEndpoint.region("us-west-004"))
        assertEquals("auto", BucketEndpoint.region(" auto "))
        for (t in listOf("", "x", "US-WEST", "us west", "us_west")) assertNull(t, BucketEndpoint.region(t))
    }
}
