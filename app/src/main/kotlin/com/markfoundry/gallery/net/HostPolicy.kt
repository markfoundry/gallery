package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.NetError
import com.markfoundry.sealedbucket.net.TestOnlyNetworkHook
import java.net.URI
import java.net.URISyntaxException

/**
 * Where Photos may connect: https only, the default port only, no user name in the address, and a host that is one of
 * the sources of the model catalogue or a documented CDN host of one. Matched by whole labels (a host is allowed when
 * it is the entry or ends with ".entry" for a wildcard), so `evilhuggingface.co` and `huggingface.co.evil.example` are
 * not. Pure, so every rule is unit tested. The gateway checks it before each request and again for every redirect.
 *
 * A policy other than [production] exists only for the tests (a local server on 127.0.0.1) and is built by [forTests],
 * which is internal and which the build's source check keeps out of the app's own code.
 */
class HostPolicy private constructor(val schemes: Set<String>, private val rules: List<Rule>, private val ports: Set<Int>?) {
    /** [apex]: the host itself is allowed. [subdomains]: any host under it is. */
    private class Rule(val host: String, val apex: Boolean, val subdomains: Boolean)

    /** The address as a URI when it may be used; otherwise the reason, as an error. */
    @Throws(NetError::class)
    fun check(url: String): URI {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            throw NetError.BadUrl()
        }
        val scheme = uri.scheme?.lowercase() ?: throw NetError.BadUrl()
        if (scheme !in schemes) throw NetError.InsecureUrl(scheme)
        val host = uri.host?.lowercase() ?: throw NetError.BadUrl()
        if (!hostAllowed(host)) throw NetError.HostNotAllowed(host)
        // Production: the scheme's default port only. A test policy names the exact ports it may reach.
        val portOk = if (ports == null) uri.port == -1 || uri.port == DEFAULT_HTTPS_PORT else uri.port in ports
        if (!portOk) throw NetError.HostNotAllowed(host)
        if (uri.userInfo != null) throw NetError.BadUrl()
        return uri
    }

    fun allows(url: String): Boolean = try {
        check(url)
        true
    } catch (_: NetError) {
        false
    }

    private fun hostAllowed(host: String): Boolean = rules.any { r ->
        (r.apex && host == r.host) || (r.subdomains && host.length > r.host.length + 1 && host.endsWith("." + r.host))
    }

    /** The allowed hosts as they read on the consent sheet and in the docs: `huggingface.co`, `*.huggingface.co`, ... */
    fun describe(): List<String> = rules.flatMap { r -> listOfNotNull(r.host.takeIf { r.apex }, "*.${r.host}".takeIf { r.subdomains }) }

    companion object {
        private const val DEFAULT_HTTPS_PORT = 443

        /** The only policy the app uses: the sources of the catalogue (docs/models.md) and their documented CDN hosts. */
        fun production(): HostPolicy = HostPolicy(
            setOf("https"),
            listOf(
                Rule("huggingface.co", apex = true, subdomains = true),
                Rule("hf.co", apex = false, subdomains = true),
                Rule("github.com", apex = true, subdomains = false),
                Rule("objects.githubusercontent.com", apex = true, subdomains = false),
                Rule("release-assets.githubusercontent.com", apex = true, subdomains = false),
            ),
            ports = null,
        )

        /** For tests and the debug harness only: exactly the [exact] hosts, over [schemes], on exactly the [ports] (an address without a port is refused). */
        @TestOnlyNetworkHook
        internal fun forTests(schemes: Set<String>, exact: Set<String>, ports: Set<Int>): HostPolicy =
            HostPolicy(schemes, exact.map { Rule(it, apex = true, subdomains = false) }, ports)

        /** [location] (a redirect's `Location`, possibly relative) as an address resolved against [base], or null when it is not one. */
        fun resolve(base: String, location: String): String? = try {
            URI(base).resolve(location).toString()
        } catch (_: URISyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        /** The lower-cased host of [url], or null. */
        fun hostOf(url: String): String? = try {
            URI(url).host?.lowercase()
        } catch (_: URISyntaxException) {
            null
        }
    }
}
