package com.markfoundry.gallery.oracle.backup.cloud.share

/**
 * The two kinds of link (docs/WEB_SHARING.md section 2). [PRESIGNED] (tier 1, `#1.`): no service, the manifest carries presigned addresses that end
 * together, 1 minute to 7 days, never cancelled early. [SERVICE] (tier 2, `#2.`): the owner's share service hands out short-lived addresses, ends when
 * it says (or never) and can be cancelled.
 */
enum class ShareTier(val number: Int) {
    PRESIGNED(1),
    SERVICE(2),
    ;

    companion object {
        fun of(number: Int): ShareTier? = entries.firstOrNull { it.number == number }
    }
}
