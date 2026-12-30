package com.markfoundry.sealedbucket.oracle.vault

import com.markfoundry.sealedbucket.oracle.backup.cloud.Rng
import com.markfoundry.sealedbucket.oracle.backup.cloud.hkdfSha256
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The recovery code: 128 random bits and a 32-bit checksum, written as 32 Crockford base32 characters in
 * 8 groups of 4 (no I, L, O or U, so nothing reads as another character). The checksum catches typos
 * before any key work runs. The code is never stored: it is shown once, at setup or when the user
 * makes a new one.
 */
class RecoveryCode private constructor(internal val secret: ByteArray) {
    /** The code with dashes, for display: `K7QM-2XTD-...`. */
    val text: String get() = groups.joinToString("-")

    val groups: List<String> get() = encode(secret + checksum(secret)).chunked(GROUP_SIZE)

    /** The 4 characters the user types to confirm they saved the code. */
    val lastFour: String get() = groups.last()

    fun matchesLastFour(input: String): Boolean = normalize(input) == lastFour

    /** Each group spelled out for TalkBack: "K, 7, Q, M". */
    fun forSpeech(): List<String> = groups.map { it.toList().joinToString(", ") }

    /** A key of [length] bytes from the code's 128 bits: HKDF-SHA256 with [salt] and the label [info]. The bits themselves never leave this class. */
    fun deriveKey(salt: ByteArray, info: ByteArray, length: Int): ByteArray = hkdfSha256(secret, salt, info, length)

    /** Never print the code by accident. */
    override fun toString(): String = "RecoveryCode(hidden)"

    sealed interface Parsed {
        data class Ok(val code: RecoveryCode) : Parsed
        data class WrongLength(val characters: Int) : Parsed
        data class BadCharacter(val char: Char) : Parsed
        /** All characters are valid but one or more is mistyped. */
        data object BadChecksum : Parsed
    }

    companion object {
        const val SECRET_BYTES = 16
        const val CHECK_BYTES = 4
        const val LENGTH = 32
        const val GROUP_SIZE = 4
        const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        fun generate(random: SecureRandom = Rng.secure): RecoveryCode =
            RecoveryCode(ByteArray(SECRET_BYTES).also(random::nextBytes))

        /** Accepts lower case, spaces and dashes, and reads O as 0 and I or L as 1. */
        fun parse(input: String): Parsed {
            val clean = normalize(input)
            clean.firstOrNull { it !in ALPHABET }?.let { return Parsed.BadCharacter(it) }
            if (clean.length != LENGTH) return Parsed.WrongLength(clean.length)
            val bytes = decode(clean)
            val secret = bytes.copyOfRange(0, SECRET_BYTES)
            val check = bytes.copyOfRange(SECRET_BYTES, bytes.size)
            return if (check.contentEquals(checksum(secret))) Parsed.Ok(RecoveryCode(secret)) else Parsed.BadChecksum
        }

        /** Upper case, no separators, look-alikes mapped. Used for the auto-dash field too. */
        fun normalize(input: String): String = buildString {
            for (c in input.uppercase()) {
                when (c) {
                    ' ', '-', '\t', '\n' -> Unit
                    'O' -> append('0')
                    'I', 'L' -> append('1')
                    else -> append(c)
                }
            }
        }

        /** What the entry field shows while typing: normalised and dashed every 4 characters. */
        fun formatPartial(input: String): String = normalize(input).take(LENGTH).chunked(GROUP_SIZE).joinToString("-")

        private fun checksum(secret: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").apply { update("pv1/recovery-check".toByteArray()); update(secret) }.digest().copyOf(CHECK_BYTES)

        private fun encode(bytes: ByteArray): String = buildString {
            var buffer = 0
            var bits = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bits += 8
                while (bits >= 5) {
                    append(ALPHABET[(buffer shr (bits - 5)) and 31])
                    bits -= 5
                }
            }
            check(bits == 0) // 20 bytes = 160 bits = 32 characters exactly
        }

        private fun decode(text: String): ByteArray {
            val out = ByteArray(text.length * 5 / 8)
            var buffer = 0
            var bits = 0
            var i = 0
            for (c in text) {
                buffer = (buffer shl 5) or ALPHABET.indexOf(c)
                bits += 5
                if (bits >= 8) {
                    out[i++] = (buffer shr (bits - 8)).toByte()
                    bits -= 8
                }
            }
            return out
        }
    }
}
