package com.markfoundry.sealedbucket.net

import com.markfoundry.sealedbucket.backup.cloud.rust.RustReaders
import java.net.URI
import java.net.URISyntaxException

/**
 * The web addresses of a share link (spec/WEB_SHARING.md section 3), made and checked here and nowhere else, without opening anything: the viewer's
 * origin (https, a DNS name with a dot, no port, path or user: the rules of a bucket's endpoint, [BucketEndpoint.host]), the link itself
 * (`<origin>/#<fragment>`), and a presigned object address (https, with a host, and a path that ends with `/` and the object's own name, checked
 * by the Rust core).
 */
object ShareAddress {
    private const val SCHEME = "https"

    /** The viewer's origin, `https://<host>`, from what the owner typed (`https://` optional, one `/` at the end allowed), or null. */
    fun viewer(typed: String): String? = (BucketEndpoint.host(typed) as? BucketEndpoint.Host.Ok)?.let { "$SCHEME://${it.host}" }

    /** The host of a viewer [origin] as [viewer] makes it (the share service answers on the same host), or null. */
    fun host(origin: String): String? = origin.takeIf { viewer(it) == it }?.removePrefix("$SCHEME://")

    /** The link: [origin] (as [viewer] makes it), `/#`, then [fragment]. */
    fun link(origin: String, fragment: String): String {
        require(viewer(origin) == origin) { "not a viewer origin" }
        return "$origin/#$fragment"
    }

    /** The origin and the fragment of a link that is exactly `https://<host>/#<fragment>` (no port, user, other path or query, a fragment that is not empty), or null. */
    fun splitLink(text: String): Pair<String, String>? {
        val uri = parse(text) ?: return null
        val origin = "$SCHEME://${uri.rawAuthority}"
        if (viewer(origin) != origin || uri.rawPath != "/" || uri.rawQuery != null) return null
        val fragment = uri.rawFragment?.takeIf { it.isNotEmpty() } ?: return null
        return origin to fragment
    }

    /**
     * Whether [url] is an https address of a server (a DNS name or a dotted IPv4 address, an optional port), no user and no fragment, only RFC 3986
     * characters with well-formed escapes, whose path ends with `/` + [name] (the object's name as the bucket has it). Read by the Rust core
     * ([RustReaders.isObjectUrl]), which judges as java.net.URI did every address a presigner writes; it is stricter on a bracketed IPv6 host, a
     * character outside ASCII and a bracket in the query, which none writes.
     */
    fun isObjectUrl(url: String, name: String): Boolean = RustReaders.isObjectUrl(url, name)

    private fun parse(text: String): URI? = try {
        URI(text).takeIf { it.scheme == SCHEME && it.rawAuthority != null }
    } catch (_: URISyntaxException) {
        null
    }
}
