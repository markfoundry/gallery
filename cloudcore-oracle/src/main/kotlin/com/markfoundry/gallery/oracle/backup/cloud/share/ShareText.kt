package com.markfoundry.gallery.oracle.backup.cloud.share

import java.util.Base64

/** Base64url without padding, read strictly (docs/WEB_SHARING.md section 3): only `A-Z a-z 0-9 - _`, and only the one spelling that encodes the bytes back the same. */
internal object ShareText {
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    fun b64(bytes: ByteArray): String = encoder.encodeToString(bytes)

    /** The bytes of [text], or null when it is not canonical base64url without padding. */
    fun bytes(text: String): ByteArray? {
        if (!text.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            return null
        }
        // A last character with bits set past the bytes decodes the same as the one without: only the spelling the encoder makes is accepted.
        return bytes.takeIf { b64(it) == text }
    }

    /** A 32-byte key (`S`, `K_o`, `K_t`), or null. */
    fun key(text: String): ByteArray? = bytes(text)?.takeIf { it.size == KEY_BYTES }

    const val KEY_BYTES = 32
}
