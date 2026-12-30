package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.HttpTransport
import com.markfoundry.sealedbucket.net.NetError
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A transport that answers from a script and counts every request: zero requests means no socket was opened. */
private class ScriptedTransport(private val answers: (String) -> Pair<Int, Map<String, String>>) : HttpTransport {
    val urls = ArrayList<String>()
    val headers = ArrayList<Map<String, String>>()
    var closed = 0

    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        urls += url
        this.headers += headers
        val (code, h) = answers(url)
        return HttpResponse(code, h, ByteArrayInputStream(ByteArray(0))) { closed++ }
    }
}

class ModelGatewayTest {
    private val ok = 200 to emptyMap<String, String>()

    private fun gateway(t: HttpTransport, allowed: Boolean = true, policy: HostPolicy = HostPolicy.production(), check: ConsentCheck? = null) =
        ModelGateway(policy, t, check ?: ConsentCheck { allowed })

    private fun failure(block: () -> Unit): NetError = try {
        block()
        fail("expected a NetError")
        error("unreachable")
    } catch (e: NetError) {
        e
    }

    @Test
    fun withoutConsentNoSocketIsOpened() {
        val t = ScriptedTransport { ok }
        val e = failure { gateway(t, allowed = false).get("clip", "https://huggingface.co/x") }
        assertEquals("clip", (e as NetError.ConsentRequired).modelId)
        assertEquals(0, t.urls.size)
    }

    @Test
    fun consentIsAskedForTheModelBeingFetched() {
        val t = ScriptedTransport { ok }
        val asked = ArrayList<String>()
        gateway(t, check = ConsentCheck { asked += it; it == "clip" }).get("clip", "https://huggingface.co/x").close()
        assertEquals(listOf("clip"), asked)
        failure { gateway(t, check = ConsentCheck { it == "clip" }).get("ocr", "https://huggingface.co/x") }
        assertEquals(1, t.urls.size)
    }

    @Test
    fun anAddressOffTheListOrNotHttpsOpensNoSocket() {
        val t = ScriptedTransport { ok }
        assertTrue(failure { gateway(t).get("clip", "https://evil.example/x") } is NetError.HostNotAllowed)
        assertTrue(failure { gateway(t).get("clip", "http://huggingface.co/x") } is NetError.InsecureUrl)
        assertTrue(failure { gateway(t).get("clip", "https://huggingface.co@evil.example/x") } is NetError.HostNotAllowed)
        assertEquals(0, t.urls.size)
    }

    @Test
    fun aRedirectToAnotherHostIsCheckedBeforeItIsFollowed() {
        val t = ScriptedTransport { url ->
            if (url.startsWith("https://huggingface.co")) 302 to mapOf("location" to "https://evil.example/steal") else ok
        }
        val e = failure { gateway(t).get("clip", "https://huggingface.co/a") }
        assertTrue(e.toString(), e is NetError.HostNotAllowed)
        assertEquals(listOf("https://huggingface.co/a"), t.urls)
        // The redirect response was closed, not left open.
        assertEquals(1, t.closed)
    }

    @Test
    fun aRedirectDowngradeToHttpIsRefused() {
        val t = ScriptedTransport { 302 to mapOf("location" to "http://cdn.hf.co/x") }
        assertTrue(failure { gateway(t).get("clip", "https://huggingface.co/a") } is NetError.InsecureUrl)
        assertEquals(1, t.urls.size)
    }

    @Test
    fun aRelativeRedirectStaysOnTheSameHost() {
        val t = ScriptedTransport { url ->
            if (url.endsWith("/start")) 307 to mapOf("Location" to "/api/resolve-cache/a") else ok
        }
        val r = gateway(t).get("clip", "https://huggingface.co/start")
        assertEquals(listOf("https://huggingface.co/start", "https://huggingface.co/api/resolve-cache/a"), t.urls)
        assertEquals("https://huggingface.co/api/resolve-cache/a", r.finalUrl)
        r.close()
    }

    @Test
    fun theHuggingFaceChainToItsCdnIsFollowed() {
        val t = ScriptedTransport { url ->
            when {
                url.startsWith("https://huggingface.co") -> 302 to mapOf("location" to "https://us.aws.cdn.hf.co/xet-bridge-us/abc?sig=1")
                else -> ok
            }
        }
        gateway(t).get("ocr", "https://huggingface.co/SWHL/RapidOCR/resolve/main/x.onnx").close()
        assertEquals(2, t.urls.size)
    }

    @Test
    fun atMostFiveRedirectsAreFollowed() {
        var n = 0
        val five = ScriptedTransport { if (n++ < 5) 302 to mapOf("location" to "https://huggingface.co/hop$n") else ok }
        gateway(five).get("clip", "https://huggingface.co/start").close()
        assertEquals(6, five.urls.size)
        var m = 0
        val six = ScriptedTransport { if (m++ < 6) 302 to mapOf("location" to "https://huggingface.co/hop$m") else ok }
        assertTrue(failure { gateway(six).get("clip", "https://huggingface.co/start") } is NetError.TooManyRedirects)
        assertEquals(6, six.urls.size)
    }

    @Test
    fun aRedirectWithoutALocationIsABadResponse() {
        val t = ScriptedTransport { 302 to emptyMap() }
        val e = failure { gateway(t).get("clip", "https://huggingface.co/a") }
        assertEquals(302, (e as NetError.HttpStatus).code)
    }

    @Test
    fun consentWithdrawnBetweenHopsStopsTheChain() {
        var on = true
        val t = ScriptedTransport { 302 to mapOf("location" to "https://huggingface.co/next") }
        val e = failure { gateway(t, check = ConsentCheck { on.also { on = false } }).get("clip", "https://huggingface.co/a") }
        assertTrue(e is NetError.ConsentRequired)
        assertEquals(1, t.urls.size)
    }

    @Test
    fun theRequestCarriesNothingThatIdentifiesTheUserOrThePhone() {
        val t = ScriptedTransport { ok }
        gateway(t).get("clip", "https://huggingface.co/a").close()
        assertEquals(
            mapOf("User-Agent" to "Photos-model-download", "Accept" to "application/octet-stream", "Accept-Encoding" to "identity"),
            t.headers.single(),
        )
        gateway(t).get("clip", "https://huggingface.co/a", mapOf("Range" to "bytes=10-", "If-Range" to "\"v1\"")).close()
        assertEquals(setOf("User-Agent", "Accept", "Accept-Encoding", "Range", "If-Range"), t.headers.last().keys)
    }

    @Test
    fun onlyRangeHeadersCanBeAdded() {
        val t = ScriptedTransport { ok }
        for (name in listOf("Cookie", "Referer", "Authorization", "X-Device-Id", "User-Agent")) {
            try {
                gateway(t).get("clip", "https://huggingface.co/a", mapOf(name to "x"))
                fail("$name was accepted")
            } catch (_: IllegalArgumentException) {
                // refused
            }
        }
        assertEquals(0, t.urls.size)
    }

    @Test
    fun theSameHeadersGoToEveryHop() {
        val t = ScriptedTransport { url -> if (url.endsWith("/a")) 302 to mapOf("location" to "https://cdn.hf.co/b") else ok }
        gateway(t).get("clip", "https://huggingface.co/a", mapOf("Range" to "bytes=5-")).close()
        assertEquals(2, t.headers.size)
        assertEquals(t.headers[0], t.headers[1])
    }
}
