package com.markfoundry.sealedbucket.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The addresses of a share link (spec/WEB_SHARING.md section 3): the viewer's origin as the owner types it, and a presigned object address. */
class ShareAddressTest {
    @Test
    fun theViewerIsAnHttpsDnsNameWithNoPortPathOrUser() {
        for (typed in listOf("d1.cloudfront.net", "https://d1.cloudfront.net", "https://d1.cloudfront.net/", "  D1.CloudFront.NET ")) assertEquals(typed, "https://d1.cloudfront.net", ShareAddress.viewer(typed))
        for (bad in listOf("", "http://d1.cloudfront.net", "ftp://d1.cloudfront.net", "https://d1.cloudfront.net:8443", "https://d1.cloudfront.net/viewer", "https://u@d1.cloudfront.net", "1.2.3.4", "localhost", "viewer", "https://d1.cloudfront.net/#x")) {
            assertNull(bad, ShareAddress.viewer(bad))
        }
    }

    @Test
    fun aLinkIsTheOriginASlashAndTheFragment() {
        assertEquals("https://v.example/#2.a.b", ShareAddress.link("https://v.example", "2.a.b"))
        assertEquals("https://v.example" to "2.a.b", ShareAddress.splitLink("https://v.example/#2.a.b"))
        for (bad in listOf("https://v.example/#", "https://v.example#2", "https://v.example/x#2", "https://v.example/?q#2", "http://v.example/#2", "https://v.example:1/#2")) assertNull(bad, ShareAddress.splitLink(bad))
    }

    @Test
    fun anObjectAddressIsHttpsAndEndsWithTheObjectsName() {
        val name = "s/0123456789abcdef0123456789abcdef"
        assertTrue(ShareAddress.isObjectUrl("https://h.example/b/p/$name?X-Amz-Expires=1", name))
        assertTrue("a host with a port (the local fake of the tests)", ShareAddress.isObjectUrl("https://127.0.0.1:4000/b/$name", name))
        for (bad in listOf("http://h.example/b/$name", "https://h.example/b/x$name", "https://h.example/b/$name/", "https://h.example/b/$name#f", "https://u@h.example/b/$name", "https:///b/$name", "https://h.example/b/${name}x", "h.example/b/$name")) {
            assertFalse(bad, ShareAddress.isObjectUrl(bad, name))
        }
    }
}
