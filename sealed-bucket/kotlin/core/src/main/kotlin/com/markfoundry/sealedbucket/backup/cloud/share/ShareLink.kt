package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.Utf8
import com.markfoundry.sealedbucket.net.ShareAddress

/**
 * A share link (spec/WEB_SHARING.md section 3). Everything that opens the share is in the **fragment**, which a browser never sends:
 * tier 1 `<viewer>/#1.<base64url S>.<shareId>.<base64url of the presigned address of s/<shareId>>`, tier 2 `<viewer>/#2.<base64url S>.<shareId>`.
 * [viewer] is the origin `https://<host>` ([ShareAddress.viewer]). [toString] says nothing: [text] holds `S`.
 */
class ShareLink private constructor(val viewer: String, val tier: ShareTier, private val s: ByteArray, val id: ShareId, val manifestUrl: String?) {
    /** The link as it is copied and shared. */
    val text: String = ShareAddress.link(viewer, fragment())

    /** A copy of the link's `S`. */
    fun s(): ByteArray = s.copyOf()

    private fun fragment(): String {
        val head = "${tier.number}.${ShareText.b64(s)}.${id.hex}"
        return if (manifestUrl == null) head else "$head.${ShareText.b64(manifestUrl.toByteArray(Charsets.UTF_8))}"
    }

    override fun toString(): String = "ShareLink(tier ${tier.number}, hidden)"

    companion object {
        /** A tier 1 link: [manifestUrl] must be the https address of `s/<id>` (its path ends with it). */
        fun presigned(viewer: String, s: ByteArray, id: ShareId, manifestUrl: String): ShareLink {
            require(ShareAddress.isObjectUrl(manifestUrl, id.objectName)) { "not the address of this manifest" }
            return make(viewer, ShareTier.PRESIGNED, s, id, manifestUrl)
        }

        /** A tier 2 link: the viewer asks the share service for the addresses. */
        fun service(viewer: String, s: ByteArray, id: ShareId): ShareLink = make(viewer, ShareTier.SERVICE, s, id, null)

        private fun make(viewer: String, tier: ShareTier, s: ByteArray, id: ShareId, url: String?): ShareLink {
            require(s.size == ShareText.KEY_BYTES && ShareAddress.viewer(viewer) == viewer)
            return ShareLink(viewer, tier, s.copyOf(), id, url)
        }

        /**
         * The link in [text], or null when it is not exactly one of the two forms: `https://<DNS name>/#` and then, split on `.`, the tier (`1` with four
         * parts, `2` with three), `S` (canonical base64url of 32 bytes), the id (32 lower-case hex), and for tier 1 the manifest's address (canonical
         * base64url of strict UTF-8, an https address whose path ends with `/s/<id>`).
         */
        fun parse(text: String): ShareLink? {
            val (viewer, fragment) = ShareAddress.splitLink(text) ?: return null
            val parts = fragment.split('.')
            val tier = ShareTier.of(parts[0].toIntOrNull() ?: return null)?.takeIf { parts[0] == it.number.toString() } ?: return null
            if (parts.size != if (tier == ShareTier.PRESIGNED) 4 else 3) return null
            val s = ShareText.key(parts[1]) ?: return null
            val id = ShareId.parse(parts[2]) ?: return null
            if (tier == ShareTier.SERVICE) return ShareLink(viewer, tier, s, id, null)
            val url = ShareText.bytes(parts[3])?.let { Utf8.strict(it) } ?: return null
            return if (ShareAddress.isObjectUrl(url, id.objectName)) ShareLink(viewer, tier, s, id, url) else null
        }
    }
}
