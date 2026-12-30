package com.markfoundry.sealedbucket.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.CodeRead
import com.markfoundry.sealedbucket.ffi.FfiException
import com.markfoundry.sealedbucket.ffi.Field
import com.markfoundry.sealedbucket.ffi.HttpRequest
import com.markfoundry.sealedbucket.ffi.InternalException
import com.markfoundry.sealedbucket.ffi.codeParse
import com.markfoundry.sealedbucket.ffi.repoCheck as ffiRepoCheck
import com.markfoundry.sealedbucket.ffi.repoCheckMatches as ffiRepoCheckMatches
import com.markfoundry.sealedbucket.ffi.deriveKey as ffiDeriveKey
import com.markfoundry.sealedbucket.ffi.openKeyObject as ffiOpenKeyObject
import com.markfoundry.sealedbucket.ffi.openMeta as ffiOpenMeta
import com.markfoundry.sealedbucket.ffi.openObject as ffiOpenObject
import com.markfoundry.sealedbucket.ffi.sealKeyObject as ffiSealKeyObject
import com.markfoundry.sealedbucket.ffi.sealObject as ffiSealObject
import com.markfoundry.sealedbucket.ffi.signRequest as ffiSignRequest
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import com.markfoundry.sealedbucket.ffi.Keys as FfiKeys
import com.markfoundry.sealedbucket.ffi.Sealer as FfiSealer

/** Why the format layer refused, in plain terms: never a key, a name or a byte of content. The caller turns it into its own error. */
class FormatRefusal(val why: Why, message: String) : Exception(message) {
    enum class Why {
        /** Bytes no writer of this version makes. */
        DAMAGED,

        /** A tag that does not verify: a wrong key, a changed byte, a chunk out of place or cut. */
        TAG,

        /** Made by a newer version of the format. */
        NEWER,

        /** A caller's mistake: an argument out of range or of the wrong length, a sealer used after it ended. */
        REFUSED,

        /** The system gave no random bytes: nothing was sealed. */
        NO_RANDOM,
    }
}

/**
 * The native format layer cannot be used in this process: it did not load (a build without it, a missing library), its self-test gave another
 * answer than the one known, or it failed inside. Nothing was sealed or opened. An [IOException], so a run that meets it fails as a run does,
 * never as a wrong key or damage.
 */
class FormatUnavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Marks what only a test may call: [RustFormat.failingWith]. */
@RequiresOptIn("for tests only: it changes how the format layer answers for the whole process")
@Retention(AnnotationRetention.BINARY)
annotation class GateForTests

/** Runs [check] once, at the first [pass]; a failure is kept, and every pass after it is [FormatUnavailable] (the library is not tried again). */
internal class Gate(private val check: () -> Unit) {
    @Volatile
    private var outcome: Result<Unit>? = null

    fun pass() {
        val done = outcome ?: synchronized(this) { outcome ?: runCatching(check).also { outcome = it } }
        done.exceptionOrNull()?.let { throw FormatUnavailable("the format layer is not usable", it) }
    }
}

/**
 * The one door from the package into the Rust format layer: the generated bindings stay behind it (the core takes this module with
 * `implementation`, so a host app never sees them). Nothing here loads the library until the first call; that call runs [selfTest] once for the
 * process, and every call after a failed one is [FormatUnavailable]. A refusal of the layer is a [FormatRefusal]. The first call is wherever the
 * package first needs a key, an object, a signature or a recovery code; an app without a cloud backup never makes one.
 */
object RustFormat {
    @Volatile
    private var gate = Gate { selfTest() }

    /** [block] on a checked library, the bindings' failures in this module's terms. */
    internal fun <T> call(block: () -> T): T {
        gate.pass()
        return mapped(block)
    }

    /**
     * Why the library cannot be used in this process, as the kind of failure only ([kindOf]), or null when it can. Never throws; the first call
     * loads the library and runs the self-test, so off the main thread.
     */
    fun unusable(): String? = try {
        gate.pass()
        null
    } catch (e: FormatUnavailable) {
        kindOf(e)
    }

    /**
     * The first cause under the [FormatUnavailable] wrappers, as a word a log line may carry (never a name or a message): `NoClassDefFoundError`
     * (no JNA), `UnsatisfiedLinkError` (no library), `ExceptionInInitializerError`, `panic`, `self-test mismatch` (the only check the gate
     * runs), or `other`.
     */
    internal fun kindOf(e: Throwable): String {
        var cause = e
        while (cause is FormatUnavailable) cause = cause.cause ?: return "other"
        return when (cause) {
            is NoClassDefFoundError -> "NoClassDefFoundError"
            is UnsatisfiedLinkError -> "UnsatisfiedLinkError"
            is ExceptionInInitializerError -> "ExceptionInInitializerError"
            is InternalException -> "panic"
            is IllegalStateException -> "self-test mismatch"
            else -> "other"
        }
    }

    fun usable(): Boolean = unusable() == null

    /** Tests only: [block] with the gate answering as a library that failed with [cause] at its first call would. */
    @GateForTests
    fun <T> failingWith(cause: Throwable, block: () -> T): T {
        val real = gate
        // Through [mapped], as the real gate's self-test is: the same chain of causes production has.
        gate = Gate { mapped { throw cause } }
        try {
            return block()
        } finally {
            gate = real
        }
    }

    internal fun <T> mapped(block: () -> T): T = try {
        block()
    } catch (e: FfiException) {
        throw refusal(e)
    } catch (e: InternalException) {
        throw FormatUnavailable("the format layer failed", e)
    } catch (e: LinkageError) {
        // A symbol or a generated class that did not load after the gate passed: unusable, never a crash or a refusal.
        throw FormatUnavailable("the format layer failed", e)
    }

    private fun refusal(e: FfiException): FormatRefusal = FormatRefusal(
        when (e) {
            is FfiException.Damaged -> FormatRefusal.Why.DAMAGED
            is FfiException.Tag -> FormatRefusal.Why.TAG
            is FfiException.Newer -> FormatRefusal.Why.NEWER
            is FfiException.Refused -> FormatRefusal.Why.REFUSED
            is FfiException.NoRandom -> FormatRefusal.Why.NO_RANDOM
        },
        e.message ?: "refused",
    )

    /**
     * The device self-test: the committed key object of `vectors/repo` opened with its recovery code, the repository check and one file id made
     * from the master key inside it, each compared with the answer the Kotlin format code made; then a seal with a fresh salt opened again. A
     * library that loads but computes another answer (a broken build, another ABI) refuses every call before anything is sealed with it.
     */
    internal fun selfTest(sample: SelfTestSample = SelfTestSample.COMMITTED) {
        mapped {
            val code = (codeParse(sample.code) as? CodeRead.Ok)?.raw ?: throw IllegalStateException("the sample code does not read")
            try {
                check(ffiRepoCheck(code) == sample.check) { "another repository check" }
                val master = ffiOpenKeyObject(code, sample.wrapped)
                try {
                    FfiKeys(master).use { keys ->
                        check(hex(keys.id(sample.source.toByteArray(Charsets.UTF_8), sample.size, sample.modifiedMs)) == sample.id) { "another id" }
                        val id = unhex(sample.id)
                        val probe = "self-test".toByteArray()
                        check(keys.open(KIND_THUMB, id, keys.seal(KIND_THUMB, id, probe)).contentEquals(probe)) { "a seal that does not open" }
                    }
                } finally {
                    master.fill(0)
                }
            } finally {
                code.fill(0)
            }
        }
    }

    /** The inputs and answers of [selfTest]: test-only keys and objects of `vectors/repo` (README: every key there is test-only). */
    internal class SelfTestSample(
        val code: String,
        val check: String,
        val wrapped: ByteArray,
        val source: String,
        val size: Long,
        val modifiedMs: Long,
        val id: String,
    ) {
        companion object {
            val COMMITTED = SelfTestSample(
                code = "EFQJ-Y2EA-03HZ-ZQEV-8WQN-HQ54-3K7E-W3MP",
                check = "iyCe4DNbccQBnKQ5j_hYW5R6EGQ_hkK8qk_fzMmQkm4",
                wrapped = unhex(
                    "47434201041000007a0003ac6b481340aa90bde093173dabfc85a102faa33e3dbea8ae3f1d6dc83f25a72214d1899fc7c0c58829415cdcac80bd432499e9411e615bd187a368aa4c70",
                ),
                source = "DCIM/Camera/VID_0001.mp4",
                size = 2_411_724,
                modifiedMs = 1_735_000_000_000,
                id = "f9b53e2926bec58005f248b57343d51b33f1b83acf324ffee7a318ea6cd088aa",
            )
        }
    }

    private const val KIND_THUMB: UByte = 2u

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun kindOf(kind: Int): UByte = kind.also { require(it in 0..255) { "no such kind" } }.toUByte()

    /** M and its keys, held in Rust (see [Keys]). */
    fun keys(master: ByteArray): Keys = call { Keys(FfiKeys(master)) }

    /** A streamed seal under [ikm] with a fresh salt (see [Sealer]). */
    fun sealer(ikm: ByteArray, kind: Int, id: ByteArray, metaJson: ByteArray?, expected: Long?): Sealer =
        call { Sealer(FfiSealer(ikm, kindOf(kind), id, metaJson, expected)) }

    /** A whole object of [kind] under [ikm] with a fresh salt; [metaJson] for an original only. */
    fun sealObject(ikm: ByteArray, kind: Int, id: ByteArray, plain: ByteArray, metaJson: ByteArray?): ByteArray =
        call { ffiSealObject(ikm, kindOf(kind), id, plain, metaJson) }

    /** A whole object's content under [ikm]; an original through its block, which must be an entry for this id. */
    fun openObject(ikm: ByteArray, kind: Int, id: ByteArray, sealed: ByteArray): ByteArray = call { ffiOpenObject(ikm, kindOf(kind), id, sealed) }

    /** The JSON of an original's metadata block under [ikm], from its first 2,088 bytes. */
    fun openMeta(ikm: ByteArray, id: ByteArray, headAndMeta: ByteArray): ByteArray = call { ffiOpenMeta(ikm, id, headAndMeta) }

    /** The key of one object from its checked 24-byte header. The caller wipes it. */
    fun deriveKey(ikm: ByteArray, kind: Int, id: ByteArray, header: ByteArray): ByteArray = call { ffiDeriveKey(ikm, kindOf(kind), id, header) }

    /** The key object `k`: [master] wrapped under a key from a recovery code's 16-byte secret, with a fresh salt. */
    fun sealKeyObject(codeSecret: ByteArray, master: ByteArray): ByteArray = call { ffiSealKeyObject(codeSecret, master) }

    /** M from `k` (a copy the caller wipes); a key of zeros comes back as it is, for the caller to refuse. */
    fun openKeyObject(codeSecret: ByteArray, sealed: ByteArray): ByteArray = call { ffiOpenKeyObject(codeSecret, sealed) }

    /** `repo.json`'s `check` for a recovery code's secret, base64url. */
    fun repoCheck(codeSecret: ByteArray): String = call { ffiRepoCheck(codeSecret) }

    /** Whether `repo.json`'s [check] is this code's, compared in constant time. */
    fun repoCheckMatches(codeSecret: ByteArray, check: String): Boolean = call { ffiRepoCheckMatches(codeSecret, check) }

    /** The fields SigV4 adds to a request: `x-amz-date`, `x-amz-content-sha256` and `Authorization`. */
    fun signRequest(
        keyId: String,
        applicationKey: String,
        region: String,
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        headers: List<Pair<String, String>>,
        payloadSha256: String,
        unixMs: Long,
    ): List<Pair<String, String>> {
        val request = HttpRequest(method, path, query.map { Field(it.first, it.second) }, headers.map { Field(it.first, it.second) }, payloadSha256)
        return call { ffiSignRequest(keyId, applicationKey, region, request, unixMs) }.map { it.name to it.value }
    }

    /**
     * M and the keys made from it, held in Rust: the id, tag and stamp keys never leave it; a copy of M stays with the caller only where it
     * holds one today. Readers run side by side. [close] wipes them all, and every later call is refused.
     */
    class Keys internal constructor(private val keys: FfiKeys) : AutoCloseable {
        /** A file's id from its source key as the UTF-8 the caller encoded, its size and its modified time. */
        fun id(sourceKey: ByteArray, size: Long, modifiedMs: Long): ByteArray = call { keys.id(sourceKey, size, modifiedMs) }

        fun tag(id: ByteArray, size: Long, modifiedMs: Long): String = call { keys.tag(id, size, modifiedMs) }

        /** The stamp of one destination, from its target id as the UTF-8 the caller encoded. */
        fun stamp(targetId: ByteArray): String = call { keys.stamp(targetId) }

        /** Copies the caller wipes. */
        fun journalKey(): ByteArray = call { keys.journalKey() }

        fun sharesKey(): ByteArray = call { keys.sharesKey() }

        /** A copy of one object's key, the salt read from its checked 24-byte header. The caller wipes it. */
        fun objectKey(kind: Int, id: ByteArray, header: ByteArray): ByteArray = call { keys.objectKey(kindOf(kind), id, header) }

        /** A share item's K_o and, with a thumbnail's header, K_t. Copies the caller wipes. */
        fun itemKeys(id: ByteArray, originalHeader: ByteArray, thumbHeader: ByteArray?): Pair<ByteArray, ByteArray?> =
            call { keys.itemKeys(id, originalHeader, thumbHeader) }.let { it.original to it.thumb }

        fun openMeta(id: ByteArray, headAndMeta: ByteArray): ByteArray = call { keys.openMeta(id, headAndMeta) }

        /**
         * Chunk [index] of an object of [kind] holding [plain] content bytes, its key made in Rust: the counter and the last flag come from
         * [index] and [plain], and [sealed] must be exactly that chunk.
         */
        fun openChunk(kind: Int, id: ByteArray, header: ByteArray, plain: Long, index: Long, sealed: ByteArray): ByteArray =
            call { keys.openChunk(kindOf(kind), id, header, plain, index, sealed) }

        /** A streamed seal under M with a fresh salt. */
        fun sealer(kind: Int, id: ByteArray, metaJson: ByteArray?, expected: Long?): Sealer = call { Sealer(keys.sealer(kindOf(kind), id, metaJson, expected)) }

        private val closed = AtomicBoolean(false)

        /** Wipes M and every key made from it and frees the object; once only, so a second call does nothing. */
        override fun close() {
            if (closed.compareAndSet(false, true)) {
                keys.wipe()
                keys.close()
            }
        }
    }

    /**
     * One object being sealed, by one writer: [push] at most [MAX_PUSH] bytes and get the sealed bytes that are ready (the header and block
     * come with the first push, a chunk is held back), [finish] for the rest. Rust alone decides the framing, the counter and the last flag.
     * After a finish, a refused call or [close], it is gone (its key wiped in Rust) and every call is refused.
     */
    class Sealer internal constructor(private val sealer: FfiSealer) : AutoCloseable {
        fun push(data: ByteArray): ByteArray = call { sealer.push(data) }

        fun finish(): ByteArray = call { sealer.finish() }

        override fun close() = sealer.close()

        companion object {
            /** The most one [push] takes: one chunk of an original. */
            const val MAX_PUSH = 1 shl 20
        }
    }
}
