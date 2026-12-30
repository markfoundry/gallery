package com.markfoundry.sealedbucket.backup.cloud.share

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Both forms of a link (docs/WEB_SHARING.md section 3), and every refusal of the strict reading. */
class ShareLinkTest {
    private val viewer = "https://d111111abcdef8.cloudfront.net"
    private val s = ByteArray(32) { (it * 3 + 1).toByte() }
    private val id = ShareId.parse("0123456789abcdef0123456789abcdef")!!
    private val manifest = "https://s3.us-west-004.backblazeb2.com/bkt/phone/s/${id.hex}?X-Amz-Expires=86400&X-Amz-Signature=" + "ab".repeat(32)
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    @Test
    fun bothFormsAreWrittenAsTheSpecSaysAndReadBack() {
        val one = ShareLink.presigned(viewer, s, id, manifest)
        assertEquals("$viewer/#1.${b64(s)}.${id.hex}.${b64(manifest.toByteArray())}", one.text)
        val two = ShareLink.service(viewer, s, id)
        assertEquals("$viewer/#2.${b64(s)}.${id.hex}", two.text)
        for (link in listOf(one, two)) {
            val back = ShareLink.parse(link.text)!!
            assertEquals(link.tier, back.tier)
            assertEquals(viewer, back.viewer)
            assertEquals(id, back.id)
            assertArrayEquals(s, back.s())
            assertEquals(link.manifestUrl, back.manifestUrl)
            assertEquals(link.text, back.text)
        }
        assertFalse("a link never prints its S", one.toString().contains(b64(s)) || two.toString().contains(id.hex))
    }

    @Test
    fun theViewerAddressIsHttpsAndADnsNameWithNoPath() {
        val two = "/#2.${b64(s)}.${id.hex}"
        for (bad in listOf(
            "http://d1.cloudfront.net$two", "HTTPS://d1.cloudfront.net$two", "https://D1.cloudfront.net$two", "https://1.2.3.4$two", "https://localhost$two", "https://viewer$two",
            "https://d1.cloudfront.net:443$two", "https://u@d1.cloudfront.net$two", "https://d1.cloudfront.net/x$two", "https://d1.cloudfront.net/?a=1#2.${b64(s)}.${id.hex}",
            "https://d1.cloudfront.net#2.${b64(s)}.${id.hex}", "https://d1.cloudfront.net/#", "https://d1.cloudfront.net/", " https://d1.cloudfront.net$two",
        )) assertNull(bad, ShareLink.parse(bad))
        assertNotNull(ShareLink.parse("https://d1.cloudfront.net$two"))
    }

    @Test
    fun aWrongTierOrCountOfPartsIsRefused() {
        val url = b64(manifest.toByteArray())
        for (fragment in listOf(
            "1.${b64(s)}.${id.hex}", "2.${b64(s)}.${id.hex}.$url", "3.${b64(s)}.${id.hex}", "01.${b64(s)}.${id.hex}.$url", "+1.${b64(s)}.${id.hex}.$url",
            "2.${b64(s)}.${id.hex}.", "2.${b64(s)}", "2..${id.hex}", ".2.${b64(s)}.${id.hex}", "x.${b64(s)}.${id.hex}",
        )) assertNull(fragment, ShareLink.parse("$viewer/#$fragment"))
    }

    @Test
    fun badCharactersInSOrTheIdAreRefused() {
        val goodS = b64(s)
        val nonCanonical = goodS.dropLast(1) + (goodS.last() + 1)
        for (badS in listOf(goodS + "=", goodS.dropLast(1), goodS + "A", goodS.replace(goodS[3], '+'), goodS.replace(goodS[3], '/'), nonCanonical, b64(ByteArray(31)), b64(ByteArray(33)))) {
            assertNull(badS, ShareLink.parse("$viewer/#2.$badS.${id.hex}"))
        }
        for (badId in listOf(id.hex.uppercase(), id.hex.drop(1), id.hex + "0", id.hex.replace('a', 'g'))) assertNull(badId, ShareLink.parse("$viewer/#2.$goodS.$badId"))
    }

    @Test
    fun aManifestAddressThatIsNotHttpsOrNotThisManifestsIsRefused() {
        fun link(url: String) = "$viewer/#1.${b64(s)}.${id.hex}.${b64(url.toByteArray())}"
        assertNotNull(ShareLink.parse(link(manifest)))
        for ((what, url) in mapOf(
            "http" to manifest.replace("https://", "http://"),
            "another share's" to manifest.replace(id.hex, "f".repeat(32)),
            "a name that only ends the same" to manifest.replace("/s/${id.hex}", "/xs/${id.hex}"),
            "an object, not the manifest" to manifest.replace("/s/", "/o/"),
            "the id in the query only" to "https://h.example/bkt/phone/s/x?n=/s/${id.hex}",
            "no host" to "https:///bkt/s/${id.hex}",
            "a user" to manifest.replace("https://", "https://u@"),
            "a fragment" to "$manifest#x",
            "not an address" to "s/${id.hex}",
        )) assertNull(what, ShareLink.parse(link(url)))
        assertNull("not base64url", ShareLink.parse("$viewer/#1.${b64(s)}.${id.hex}.${b64(manifest.toByteArray())}="))
        assertNull("not UTF-8", ShareLink.parse("$viewer/#1.${b64(s)}.${id.hex}.${b64(byteArrayOf(0xC0.toByte(), 0x80.toByte()))}"))
    }

    @Test
    fun theBuildersRefuseWhatTheReaderWould() {
        for ((what, block) in mapOf<String, () -> Unit>(
            "a viewer with a path" to { ShareLink.service("$viewer/x", s, id) },
            "an http viewer" to { ShareLink.service(viewer.replace("https", "http"), s, id) },
            "an S of 31 bytes" to { ShareLink.service(viewer, s.copyOf(31), id) },
            "another manifest's address" to { ShareLink.presigned(viewer, s, id, manifest.replace(id.hex, "f".repeat(32))) },
        )) {
            try {
                block()
                fail("$what made a link")
            } catch (_: IllegalArgumentException) {
            }
        }
        val link = ShareLink.service(viewer, s, id)
        s.fill(0)
        assertTrue("the link keeps its own copy of S", link.s().any { it != 0.toByte() })
    }
}
