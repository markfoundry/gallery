package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.RecoveryCode
import com.markfoundry.gallery.vault.Rng
import java.security.MessageDigest

/**
 * The recovery code of a cloud backup: the same shape as the Vault's ([RecoveryCode]: 128 random bits and a 32-bit checksum, 32
 * Crockford base32 characters in 8 groups of 4, the same alphabet and the same forgiving typing) but **its own checksum label**,
 * so a Vault code typed here is told apart ([Parsed.VaultCode]: "that is your Vault code") instead of being taken for a mistyped
 * one, and the reverse. The code is never stored by the format; the app keeps it sealed on the phone for "show the code again".
 */
class CloudCode private constructor(internal val secret: ByteArray) {
    val groups: List<String> get() = encode(secret + checksum(secret)).chunked(RecoveryCode.GROUP_SIZE)

    /** The code with dashes, for display. */
    val text: String get() = groups.joinToString("-")

    /** The 4 characters the user types to confirm they saved the code. */
    val lastFour: String get() = groups.last()

    fun matchesLastFour(input: String): Boolean = RecoveryCode.normalize(input) == lastFour

    /** Each group spelled out for TalkBack: "K, 7, Q, M". */
    fun forSpeech(): List<String> = groups.map { it.toList().joinToString(", ") }

    /** Another [CloudCode] of the same bytes, for a step that must not be zeroed under by the one it was copied from. */
    fun copy(): CloudCode = CloudCode(secret.copyOf())

    /** Zeroes the code's bytes: the caller is done with it (a wiped code opens nothing). The text it was shown as is a String, which cannot be wiped. */
    fun wipe() {
        secret.fill(0)
    }

    /** Never print the code by accident. */
    override fun toString(): String = "CloudCode(hidden)"

    sealed interface Parsed {
        data class Ok(val code: CloudCode) : Parsed
        data class WrongLength(val characters: Int) : Parsed
        data class BadCharacter(val char: Char) : Parsed

        /** All characters are valid but one or more is mistyped. */
        data object BadChecksum : Parsed

        /** A correct code of the Vault: not the code of a cloud backup. */
        data object VaultCode : Parsed
    }

    companion object {
        const val SECRET_BYTES = 16
        private const val CHECK_BYTES = 4
        private const val LENGTH = 32
        private val LABEL = "gcb1/recovery-check".toByteArray()

        fun generate(): CloudCode = CloudCode(Rng.bytes(SECRET_BYTES))

        fun parse(input: String): Parsed {
            val clean = RecoveryCode.normalize(input)
            clean.firstOrNull { it !in RecoveryCode.ALPHABET }?.let { return Parsed.BadCharacter(it) }
            if (clean.length != LENGTH) return Parsed.WrongLength(clean.length)
            val bytes = decode(clean)
            val secret = bytes.copyOfRange(0, SECRET_BYTES)
            if (bytes.copyOfRange(SECRET_BYTES, bytes.size).contentEquals(checksum(secret))) return Parsed.Ok(CloudCode(secret))
            return if (RecoveryCode.parse(input) is RecoveryCode.Parsed.Ok) Parsed.VaultCode else Parsed.BadChecksum
        }

        /** What the entry field shows while typing. */
        fun formatPartial(input: String): String = RecoveryCode.formatPartial(input)

        /** What was typed in the last-four box, as the code spells it (upper case, look-alikes mapped, no dashes). */
        fun normalizeTyped(input: String): String = RecoveryCode.normalize(input)

        private fun checksum(secret: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").apply { update(LABEL); update(secret) }.digest().copyOf(CHECK_BYTES)

        private fun encode(bytes: ByteArray): String = buildString {
            var buffer = 0
            var bits = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bits += 8
                while (bits >= 5) {
                    append(RecoveryCode.ALPHABET[(buffer shr (bits - 5)) and 31])
                    bits -= 5
                }
            }
            check(bits == 0)
        }

        private fun decode(text: String): ByteArray {
            val out = ByteArray(text.length * 5 / 8)
            var buffer = 0
            var bits = 0
            var i = 0
            for (c in text) {
                buffer = (buffer shl 5) or RecoveryCode.ALPHABET.indexOf(c)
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
