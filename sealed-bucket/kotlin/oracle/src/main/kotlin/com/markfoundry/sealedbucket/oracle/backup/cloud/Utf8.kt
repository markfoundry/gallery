package com.markfoundry.sealedbucket.oracle.backup.cloud

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Text from the bucket is decoded with a decoder that **reports** an invalid byte: `String(bytes, UTF_8)` puts U+FFFD in its place, so two different byte strings read as one
 * text (and a damaged line could read as a good one). An invalid sequence (a lone continuation byte, an overlong form, a surrogate, a byte that never starts a character) is
 * damage on every platform (docs/CLOUD_BACKUP.md section 5).
 */
@SealedBucketInternal
object Utf8 {
    /** The text of [bytes] (from [offset], [length] bytes) when it is valid UTF-8, or null. */
    fun strict(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
