package com.markfoundry.gallery.vault

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/**
 * Argon2id cost. Stored next to each wrapper, so the defaults can rise later without breaking old vaults.
 *
 * Parallelism is 1 on purpose: BouncyCastle computes lanes one after another, so more lanes would cost
 * the phone the same time while handing an attacker free parallelism.
 */
data class Argon2Params(val memoryKiB: Int, val iterations: Int, val parallelism: Int = 1) {
    init {
        require(memoryKiB >= 8 * parallelism && iterations >= 1 && parallelism >= 1)
    }

    companion object {
        /** 64 MiB, 3 passes (RFC 9106's second recommendation, with one lane). */
        val DEFAULT = Argon2Params(memoryKiB = 64 * 1024, iterations = 3)

        /** For small heaps: half the memory, one more pass. */
        val LOW_MEMORY = Argon2Params(memoryKiB = 32 * 1024, iterations = 4)

        /** The app's heap limit decides: Argon2's memory lives on the Java heap, next to the image caches. */
        fun forHeap(maxHeapBytes: Long): Argon2Params = if (maxHeapBytes >= 256L * 1024 * 1024) DEFAULT else LOW_MEMORY

        /**
         * The most a stored or received cost may ask for (twice [DEFAULT]'s memory). Costs are read from files an
         * attacker can craft (an export file): without a ceiling, one header could ask for gigabytes or hours.
         */
        const val MAX_MEMORY_KIB = 128 * 1024
        const val MAX_ITERATIONS = 10
        const val MAX_PARALLELISM = 4

        /** The cost read from a file, or null when it is out of range (malformed, or more than this app ever asks for). */
        fun bounded(memoryKiB: Int, iterations: Int, parallelism: Int): Argon2Params? =
            if (parallelism in 1..MAX_PARALLELISM && iterations in 1..MAX_ITERATIONS && memoryKiB in 8 * parallelism..MAX_MEMORY_KIB) {
                Argon2Params(memoryKiB, iterations, parallelism)
            } else {
                null
            }
    }
}

/** Turns a PIN or passphrase into a 32-byte key. Tests inject cheap parameters; the app uses [Argon2id]. */
fun interface PasswordKdf {
    fun derive(password: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray
}

object Argon2id : PasswordKdf {
    override fun derive(password: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray {
        require(salt.size >= 16)
        val gen = Argon2BytesGenerator()
        gen.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(params.memoryKiB)
                .withIterations(params.iterations)
                .withParallelism(params.parallelism)
                .build(),
        )
        return ByteArray(32).also { gen.generateBytes(password, it) }
    }
}

/** The app PIN: exactly 6 digits, separate from the phone's own PIN. */
object PinRules {
    const val LENGTH = 6

    enum class Problem { WRONG_LENGTH, NOT_DIGITS, TOO_SIMPLE }

    /** Null when the PIN can be used. Refuses one repeated digit and straight runs (123456, 654321, 012345...). */
    fun check(pin: String): Problem? = when {
        pin.length != LENGTH -> Problem.WRONG_LENGTH
        !pin.all { it in '0'..'9' } -> Problem.NOT_DIGITS
        isTooSimple(pin) -> Problem.TOO_SIMPLE
        else -> null
    }

    private fun isTooSimple(pin: String): Boolean {
        val steps = pin.zipWithNext { a, b -> b - a }.toSet()
        return steps == setOf(0) || steps == setOf(1) || steps == setOf(-1)
    }
}

/**
 * An export passphrase: the file leaves the phone, so there is no attempt limit to lean on. At least 12
 * characters, not only digits, at least 6 different characters. A floor, not a strength meter.
 */
object PassphraseRules {
    const val MIN_LENGTH = 12

    fun isAcceptable(passphrase: CharArray): Boolean =
        passphrase.size >= MIN_LENGTH && !passphrase.all(Char::isDigit) && passphrase.toSet().size >= 6
}
