package com.markfoundry.gallery.domain

/**
 * Which addresses the app hands to a platform reader (a player, `MediaMetadataRetriever`, `MediaExtractor`). Those readers
 * fetch `http` and `https` addresses on their own, with the app's internet permission, so every call that takes an address
 * from outside first asks here. Exactly `file` and `content` (or none, a plain path): anything else, in any case, is not local.
 */
object LocalUris {
    fun isLocal(scheme: String?): Boolean = scheme == null || scheme == "file" || scheme == "content"
}
