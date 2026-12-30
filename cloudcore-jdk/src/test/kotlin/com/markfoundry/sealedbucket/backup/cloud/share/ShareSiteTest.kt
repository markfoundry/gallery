package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.FakeDeviceWrap
import com.markfoundry.sealedbucket.net.FakeShareService
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The share site (docs/WEB_SHARING.md section 7): sealed by the phone's key with nothing readable in the file, stamped for its destination, consent for
 * the exact host (a changed host asks again), and tier 2 only with a token and that consent. The token is built at runtime.
 */
class ShareSiteTest {
    @get:Rule val tmp = TemporaryFolder()
    private val device = FakeDeviceWrap()
    private val owner = FakeShareService.claim(5)
    private val target = "cloud:s3.example.com/photos/phone/"

    private fun store() = ShareSiteStore(File(tmp.root, "no_backup/share-site.bin"), device)

    @Test
    fun theSiteComesBackAndNothingInTheFileIsReadable() {
        store().save(ShareSite("https://d1.cloudfront.net", owner, "d1.cloudfront.net", target))
        val text = String(File(tmp.root, "no_backup/share-site.bin").readBytes(), Charsets.ISO_8859_1)
        for (word in listOf(owner, "cloudfront", "s3.example.com", "viewer", "consent")) assertFalse("$word is readable in the file", word in text)
        val back = store().load(target)!!
        assertEquals("https://d1.cloudfront.net", back.viewer)
        assertEquals(owner, back.tokenText())
        assertEquals("d1.cloudfront.net", back.host)
        assertTrue(back.serviceReady)
        assertEquals("ShareSite(hidden)", back.toString())
    }

    @Test
    fun anotherDestinationsSiteOrAFileThatDoesNotOpenReadsAsNone() {
        store().save(ShareSite("https://d1.cloudfront.net", owner, "d1.cloudfront.net", target))
        assertNull(store().load("cloud:s3.example.com/photos/other/"))
        device.lose()
        assertNull(store().load(target))
        File(tmp.root, "no_backup/share-site.bin").writeBytes(ByteArray(40) { 7 })
        assertNull(store().load(target))
        store().clear()
        assertFalse(File(tmp.root, "no_backup/share-site.bin").exists())
        assertNull(store().load(target))
    }

    @Test
    fun aChangedHostAsksAgainAndTheServiceNeedsTheTokenAndConsentForThatHost() {
        val site = ShareSite("https://d1.cloudfront.net", owner, "", target)
        assertFalse("no consent yet", site.serviceReady)
        val allowed = site.withConsent(true)
        assertTrue(allowed.serviceReady)
        assertTrue(allowed.consents("d1.cloudfront.net"))
        assertFalse(allowed.consents("d2.cloudfront.net"))
        assertTrue("the same host keeps it", allowed.withViewer("https://d1.cloudfront.net").serviceReady)
        val moved = allowed.withViewer("https://d2.cloudfront.net")
        assertFalse("another host asks again", moved.serviceReady)
        assertFalse(moved.consents("d1.cloudfront.net") || moved.consents("d2.cloudfront.net"))
        assertFalse("no token, no service", allowed.withToken(null).serviceReady)
        assertTrue("a viewer address alone is a site for tier 1", !ShareSite("https://d1.cloudfront.net", null, "", target).hasToken)
        assertFalse(allowed.withConsent(false).serviceReady)
    }

    @Test
    fun onlyAViewerOriginAndATokenTheServiceTakesAreKept() {
        for (bad in listOf("d1.cloudfront.net", "https://d1.cloudfront.net/", "http://d1.cloudfront.net", "https://1.2.3.4", "https://d1.cloudfront.net/x")) {
            assertTrue(bad, runCatching { ShareSite(bad, null, "", target) }.isFailure)
        }
        for (bad in listOf("", owner.dropLast(1), "$owner=", owner.replaceRange(4, 5, "+"))) {
            assertTrue(bad, runCatching { ShareSite("https://d1.cloudfront.net", bad, "", target) }.isFailure)
        }
    }

    @Test
    fun wipeClearsTheTokensBytes() {
        val site = ShareSite("https://d1.cloudfront.net", owner, "", target)
        site.wipe()
        assertTrue(site.tokenText()!!.all { it == '\u0000' })
    }
}
