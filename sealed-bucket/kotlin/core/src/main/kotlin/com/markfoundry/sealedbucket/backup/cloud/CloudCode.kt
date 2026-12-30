package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.RustCode
import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.security.MessageDigest

/**
 * The recovery code of a cloud backup: the same shape as the Vault's ([RecoveryCode]: 128 random bits and a 32-bit checksum, 32
 * Crockford base32 characters in 8 groups of 4, the same alphabet and the same forgiving typing) but **its own checksum label**,
 * so a Vault code typed here is told apart ([Parsed.VaultCode]: "that is your Vault code") instead of being taken for a mistyped
 * one, and the reverse. The code is never stored by the format; the app keeps it sealed on the phone for "show the code again". The
 * verdict on a typed code and the fresh secret are the Rust core's ([RustCode]); the code as shown ([text], [groups]) and the typing
 * rules ([normalize]) stay here, so a page that shows a code never loads the native library on the main thread.
 */
class CloudCode private constructor(internal val secret: ByteArray) {
    val groups: List<String> get() = encode(secret + checksum(secret)).chunked(RecoveryCode.GROUP_SIZE)

    /** The code with dashes, for display. */
    val text: String get() = groups.joinToString("-")

    /** The 4 characters the user types to confirm they saved the code. */
    val lastFour: String get() = groups.last()

    fun matchesLastFour(input: String): Boolean = normalize(input) == lastFour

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

        /** A new code. A host gets one only with its master key, through `SetupAttempt.newKeys`. */
        @SealedBucketInternal
        fun generate(): CloudCode = CloudCode(RustCode.random())

        /**
         * What was typed or pasted, as the code spells it: **ASCII only**. Upper case is made letter by letter for a to z (the language's own `uppercase()` turns a dotless i into an I
         * and so into a 1, a long s into an S, a ligature into two letters), the separators a paste brings are dropped (space, dash, tab, `\n` **and `\r`**: a paste from a
         * Windows document ends its lines with `\r\n`), and the look-alikes O, I and L are the code's 0 and 1. Any other character stays and is refused as it is.
         */
        fun normalize(input: String): String = buildString {
            for (c in input) {
                when (c) {
                    ' ', '-', '\t', '\n', '\r' -> Unit
                    in 'a'..'z' -> append(normalizeUpper(c - 32))
                    else -> append(normalizeUpper(c))
                }
            }
        }

        private fun normalizeUpper(c: Char): Char = when (c) {
            'O' -> '0'
            'I', 'L' -> '1'
            else -> c
        }

        fun parse(input: String): Parsed {
            // The characters are checked here, as typed: a bad one is named by its first UTF-16 unit (as Kotlin always did), and what crosses
            // is then ASCII only, which UniFFI can take (it cannot a lone surrogate). The core tidies the same way and answers the rest.
            normalize(input).firstOrNull { it !in RecoveryCode.ALPHABET }?.let { return Parsed.BadCharacter(it) }
            return when (val r = RustCode.parse(input)) {
                is RustCode.Read.Ok -> Parsed.Ok(CloudCode(r.raw))
                is RustCode.Read.WrongLength -> Parsed.WrongLength(r.characters)
                is RustCode.Read.BadCharacter -> Parsed.BadCharacter(r.character.first())
                RustCode.Read.BadChecksum -> Parsed.BadChecksum
                RustCode.Read.VaultCode -> Parsed.VaultCode
            }
        }

        /** What the entry field shows while typing. */
        fun formatPartial(input: String): String = normalize(input).take(LENGTH).chunked(RecoveryCode.GROUP_SIZE).joinToString("-")

        /** What was typed in the last-four box, as the code spells it (upper case, look-alikes mapped, no dashes). */
        fun normalizeTyped(input: String): String = normalize(input)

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
    }
}
