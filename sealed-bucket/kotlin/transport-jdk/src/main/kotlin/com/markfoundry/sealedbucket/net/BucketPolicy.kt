package com.markfoundry.sealedbucket.net

import java.net.URI
import java.net.URISyntaxException

/**
 * Where a bucket destination may connect: https only, port 443 only, no user name, and **exactly** the host saved with the
 * destination (never a subdomain, never another host), with a path that starts at the saved bucket. It is separate from
 * [HostPolicy], which is the model downloads' and is not touched. A request that fails [check] is never sent.
 *
 * A policy other than the one [forDestination] makes exists only for the tests (a local server on 127.0.0.1): [forLocalTests] is
 * internal, marked, and kept out of the app's own code by the build's source check.
 */
class BucketPolicy private constructor(val host: String, val bucket: String, private val schemes: Set<String>, private val port: Int?) {
    /** The `Host` header value a request to this destination carries (the host, and the port when it is not the default). */
    val hostHeader: String get() = if (port == null) host else "$host:$port"

    val scheme: String get() = schemes.single()

    @Throws(NetError::class)
    fun check(url: String): URI {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            throw NetError.BadUrl()
        }
        val s = uri.scheme?.lowercase() ?: throw NetError.BadUrl()
        if (s !in schemes) throw NetError.InsecureUrl(s)
        val h = uri.host?.lowercase() ?: throw NetError.BadUrl()
        if (h != host) throw NetError.HostNotAllowed(h)
        val portOk = if (port == null) uri.port == -1 || uri.port == DEFAULT_HTTPS_PORT else uri.port == port
        if (!portOk) throw NetError.HostNotAllowed(h)
        if (uri.userInfo != null || uri.rawFragment != null) throw NetError.BadUrl()
        val path = uri.rawPath ?: ""
        if (path != "/$bucket" && !path.startsWith("/$bucket/")) throw NetError.BadUrl()
        return uri
    }

    companion object {
        private const val DEFAULT_HTTPS_PORT = 443

        /** The policy of a saved destination, or null when its host or bucket is not valid (nothing is then ever sent). */
        fun forDestination(host: String, bucket: String): BucketPolicy? {
            val ok = (BucketEndpoint.host(host) as? BucketEndpoint.Host.Ok)?.host ?: return null
            if (ok != host) return null
            val b = BucketEndpoint.bucket(bucket) ?: return null
            return BucketPolicy(ok, b, setOf("https"), null)
        }

        /** For tests and the debug harness only: plain http to [host] on exactly [port]. */
        @TestOnlyNetworkHook
        internal fun forLocalTests(host: String, bucket: String, port: Int): BucketPolicy = BucketPolicy(host, bucket, setOf("http"), port)
    }
}
