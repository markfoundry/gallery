package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.NetError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HostPolicyTest {
    private val policy = HostPolicy.production()

    private fun refused(url: String): NetError = try {
        policy.check(url)
        fail("expected $url to be refused")
        error("unreachable")
    } catch (e: NetError) {
        e
    }

    @Test
    fun theCatalogueHostsAndTheirDocumentedCdnHostsAreAllowed() {
        for (url in listOf(
            "https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/main/vocab.json",
            "https://cdn-lfs.huggingface.co/repos/ab/cd/file",
            "https://us.aws.cdn.hf.co/xet-bridge-us/abc/def?sig=1",
            "https://cas-bridge.xethub.hf.co/xet-bridge-us/abc",
            "https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx",
            "https://objects.githubusercontent.com/github-production-release-asset/1",
            "https://release-assets.githubusercontent.com/github-production-release-asset/1",
            "https://huggingface.co:443/x",
            "HTTPS://HuggingFace.CO/x",
        )) {
            assertTrue(url, policy.allows(url))
        }
    }

    @Test
    fun everythingElseIsRefusedWithTheHostNamed() {
        for (url in listOf(
            "https://evil.example/x",
            "https://huggingface.co.evil.example/x",
            "https://evilhuggingface.co/x",
            "https://nothuggingface.co/x",
            "https://hf.co.evil.example/x",
            "https://evilhf.co/x",
            "https://api.github.com/x",
            "https://www.github.com/x",
            "https://raw.githubusercontent.com/x",
            "https://gist.githubusercontent.com/x",
            "https://githubusercontent.com/x",
            "https://huggingface.co./x",
            "https://127.0.0.1/x",
            "https://[::1]/x",
            "https://192.168.1.5/x",
            "https://localhost/x",
        )) {
            assertTrue(url, refused(url) is NetError.HostNotAllowed)
            assertFalse(url, policy.allows(url))
        }
        assertEquals("evil.example", (refused("https://evil.example/x") as NetError.HostNotAllowed).host)
    }

    @Test
    fun theApexOfHfCoIsNotListedOnlyItsSubdomains() {
        assertFalse(policy.allows("https://hf.co/x"))
        assertTrue(policy.allows("https://cdn.hf.co/x"))
    }

    @Test
    fun onlyHttpsIsAllowed() {
        for (url in listOf("http://huggingface.co/x", "ftp://huggingface.co/x", "file:///data/x", "//huggingface.co/x", "javascript:alert(1)")) {
            val e = refused(url)
            assertTrue("$url: $e", e is NetError.InsecureUrl || e is NetError.BadUrl)
        }
        assertTrue(refused("http://huggingface.co/x") is NetError.InsecureUrl)
    }

    @Test
    fun credentialsInTheAddressAndOtherPortsAreRefused() {
        // The host before the @ is only a user name: the connection would go to the other host.
        assertTrue(refused("https://huggingface.co@evil.example/x") is NetError.HostNotAllowed)
        // A user name and a password in front of the host (built from parts: it is a made-up address, not a secret).
        val withLogin = listOf("https://", "someone", ":", "word", "@huggingface.co/x").joinToString("")
        assertTrue(refused(withLogin) is NetError.BadUrl)
        assertTrue(refused("https://huggingface.co:8443/x") is NetError.HostNotAllowed)
        assertTrue(refused("https://huggingface.co:80/x") is NetError.HostNotAllowed)
    }

    @Test
    fun brokenAddressesAreRefusedNotThrownRaw() {
        for (url in listOf("", " ", "not a url", "https://", "https:///x", "https://hugging face.co/x", "https://huggingface.co/a b")) {
            assertTrue("[$url]", refused(url) is NetError.BadUrl || refused(url) is NetError.InsecureUrl || refused(url) is NetError.HostNotAllowed)
        }
    }

    @Test
    fun aRelativeRedirectIsResolvedAgainstTheCurrentAddress() {
        assertEquals("https://huggingface.co/api/resolve-cache/a.json", HostPolicy.resolve("https://huggingface.co/Xenova/x/resolve/main/a.json", "/api/resolve-cache/a.json"))
        assertEquals("https://cdn.hf.co/x?y=1", HostPolicy.resolve("https://huggingface.co/a", "https://cdn.hf.co/x?y=1"))
        assertNull(HostPolicy.resolve("https://huggingface.co/a", "http://[bad"))
    }

    @Test
    fun theHostOfAnAddressIsLowerCased() {
        assertEquals("huggingface.co", HostPolicy.hostOf("https://HuggingFace.co/x"))
        assertNull(HostPolicy.hostOf("nonsense"))
    }

    @Test
    fun theProductionPolicyListsExactlyTheHostsTheDocsName() {
        assertEquals(
            listOf("huggingface.co", "*.huggingface.co", "*.hf.co", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"),
            policy.describe(),
        )
        assertEquals(setOf("https"), policy.schemes)
    }

    @Test
    fun aTestPolicyIsNotTheProductionOne() {
        val local = HostPolicy.forTests(setOf("http"), exact = setOf("127.0.0.1"), ports = setOf(8080))
        assertTrue(local.allows("http://127.0.0.1:8080/x"))
        assertFalse(local.allows("https://huggingface.co/x"))
        assertFalse(policy.allows("http://127.0.0.1:8080/x"))
    }

    @Test
    fun aTestPolicyNamesTheHostAndThePortsItMayReachAndNothingElse() {
        // Review 25 Dec, P2 3: any port on 10.0.2.2 was a LAN host on a real phone. Now host and port are both pinned.
        val local = HostPolicy.forTests(setOf("http"), exact = setOf("10.0.2.2"), ports = setOf(18765))
        assertTrue(local.allows("http://10.0.2.2:18765/blob.bin"))
        assertFalse("another port", local.allows("http://10.0.2.2:80/blob.bin"))
        assertFalse("no port means the scheme's default", local.allows("http://10.0.2.2/blob.bin"))
        assertFalse("another host", local.allows("http://192.168.1.5:18765/blob.bin"))
        assertFalse("a subdomain", local.allows("http://a.10.0.2.2:18765/blob.bin"))
    }
}
