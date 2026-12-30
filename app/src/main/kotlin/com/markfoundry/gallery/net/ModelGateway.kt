package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.HttpTransport
import com.markfoundry.sealedbucket.net.NetError

/** Whether the user allowed downloads for a model. Asked before every request, so withdrawing consent stops a download at its next hop. */
fun interface ConsentCheck {
    fun allows(modelId: String): Boolean
}

/**
 * The gateway: every model download request goes through here, and here is where the rules are enforced, before any
 * socket is opened.
 *
 *  1. No consent for the model, no request ([NetError.ConsentRequired]).
 *  2. The address must pass the [HostPolicy]: https, a catalogue host, no credentials.
 *  3. Redirects are followed by hand, at most [MAX_REDIRECTS], and every hop goes through steps 1 and 2 again (a relative
 *     `Location` is resolved against the current address, so it stays on the same host).
 *  4. The request is a plain GET with fixed headers: a generic user agent, `Accept`, `Accept-Encoding: identity`, and for a
 *     resume `Range` and `If-Range`. Nothing else can be added: no cookie, no referer, no identifier of the user or the phone.
 */
class ModelGateway(
    private val policy: HostPolicy,
    private val transport: HttpTransport,
    private val consent: ConsentCheck,
) {
    /** The answer to a GET of [url] for [modelId], after redirects. The caller closes it. [extra] may hold `Range` and `If-Range` only. */
    @Throws(NetError::class)
    fun get(modelId: String, url: String, extra: Map<String, String> = emptyMap()): HttpResponse {
        require(extra.keys.all { it in RESUME_HEADERS }) { "Only ${RESUME_HEADERS.joinToString()} may be added" }
        val headers = FIXED_HEADERS + extra
        var current = url
        var redirects = 0
        while (true) {
            if (!consent.allows(modelId)) throw NetError.ConsentRequired(modelId)
            val address = policy.check(current).toString()
            val response = transport.get(address, headers)
            response.finalUrl = address
            if (response.code !in REDIRECT_CODES) return response
            val location = response.header("Location")
            response.close()
            if (location == null) throw NetError.HttpStatus(response.code)
            if (++redirects > MAX_REDIRECTS) throw NetError.TooManyRedirects()
            current = HostPolicy.resolve(address, location) ?: throw NetError.BadUrl()
        }
    }

    companion object {
        const val MAX_REDIRECTS = 5
        const val USER_AGENT = "Photos-model-download"
        private val RESUME_HEADERS = setOf("Range", "If-Range")
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        /** The headers of every request. A test pins this list. */
        val FIXED_HEADERS: Map<String, String> = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "application/octet-stream",
            "Accept-Encoding" to "identity",
        )
    }
}
