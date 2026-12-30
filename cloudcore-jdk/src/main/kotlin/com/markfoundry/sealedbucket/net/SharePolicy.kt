package com.markfoundry.sealedbucket.net

import java.net.URI
import java.net.URISyntaxException

/**
 * Where the share service gateway may connect (docs/WEB_SHARING.md section 6): https only, port 443 only, no user name, **exactly** the host saved with
 * the share site (a DNS name with a dot, never an address, never a subdomain or another host), and only the owner's paths under `/api/owner/`. A request
 * that fails [check] is never sent. It is separate from [BucketPolicy] and [HostPolicy], which are not touched.
 *
 * A policy other than the one [forSite] makes exists only for the tests (a local server on 127.0.0.1): [forLocalService] is internal, marked, and kept
 * out of the app's own code by the build's source check.
 */
class SharePolicy private constructor(val host: String, private val scheme: String, private val port: Int?) {
    /** The `Host` header value a request carries (the host, and the port when it is not the default). */
    val hostHeader: String get() = if (port == null) host else "$host:$port"

    /** The address of [path] on this host. */
    fun url(path: String): String = "$scheme://$hostHeader$path"

    @Throws(NetError::class)
    fun check(url: String): URI {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            throw NetError.BadUrl()
        }
        val s = uri.scheme?.lowercase() ?: throw NetError.BadUrl()
        if (s != scheme) throw NetError.InsecureUrl(s)
        val h = uri.host?.lowercase() ?: throw NetError.BadUrl()
        if (h != host) throw NetError.HostNotAllowed(h)
        val portOk = if (port == null) uri.port == -1 || uri.port == DEFAULT_HTTPS_PORT else uri.port == port
        if (!portOk) throw NetError.HostNotAllowed(h)
        if (uri.rawUserInfo != null || uri.rawFragment != null || uri.rawQuery != null) throw NetError.BadUrl()
        if (uri.rawPath?.startsWith(OWNER_PATHS) != true) throw NetError.BadUrl()
        return uri
    }

    companion object {
        private const val DEFAULT_HTTPS_PORT = 443
        private const val OWNER_PATHS = "/api/owner/"

        /** The policy of a saved share site's [host] (as [ShareAddress.host] gives it), or null when it is not a DNS name the app may connect to. */
        fun forSite(host: String): SharePolicy? {
            val ok = (BucketEndpoint.host(host) as? BucketEndpoint.Host.Ok)?.host ?: return null
            return if (ok == host) SharePolicy(ok, "https", null) else null
        }

        /** For tests only: plain http to [host] on exactly [port]. */
        @TestOnlyNetworkHook
        internal fun forLocalService(host: String, port: Int): SharePolicy = SharePolicy(host, "http", port)
    }
}
