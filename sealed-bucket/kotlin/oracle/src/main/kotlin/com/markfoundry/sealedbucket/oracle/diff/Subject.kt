package com.markfoundry.sealedbucket.oracle.diff

/**
 * The code under test as the differential drives it: the Rust format layer through one bridge (the gcb host process, the UniFFI
 * bindings, or the package's own wrappers once they call Rust). A subject implements the parts it has; any exception it throws is a
 * refusal. [Unsupported] means "this bridge cannot take that input" (a host that reads JSON cannot carry bytes that are not UTF-8):
 * the runner counts it as skipped, never as agreement.
 */
interface Subject {
    val name: String

    /** Only the raw UniFFI bindings: text crosses UniFFI with no Kotlin wrapper in front, so classes C2 and C3 ([Known.code]) apply. */
    val rawBindings: Boolean get() = false
}

class Unsupported(why: String) : Exception(why)

/** An opened object: its metadata block's bytes (originals only) and its content. */
class Opened(val meta: ByteArray?, val plain: ByteArray)

/** One object to seal. [ikm] is M, the code's 16 bytes for the key object, or a link's S for a manifest; [writes] how the content is pushed. */
class SealCase(val kind: Int, val ikm: ByteArray, val id: ByteArray, val plain: ByteArray, val meta: ByteArray?, val salt: ByteArray, val writes: IntArray, val label: String, val promised: Long = plain.size.toLong())

interface Containers : Subject {
    /** [salt] null: a fresh salt (the shipped library has no other way). A subject that cannot take a given salt throws [Unsupported]. */
    fun seal(c: SealCase, salt: ByteArray?): ByteArray

    /** A whole object; an original through its block (which must be an entry for this id, of the object's length). */
    fun open(kind: Int, ikm: ByteArray, id: ByteArray, sealed: ByteArray): Opened
}

/** The metadata block alone, from an original's first 2088 bytes. */
interface MetaBlocks : Subject {
    fun openMeta(master: ByteArray, id: ByteArray, headAndMeta: ByteArray): ByteArray
}

/** Ranged reads of an original: the request a window needs, and the window's bytes from the answer. */
interface Ranges : Subject {
    /** The object bytes `[from, toInclusive]` to ask for, for content bytes `a..b` of an original of [size] bytes. */
    fun plan(size: Long, a: Long, b: Long): LongArray

    fun decrypt(master: ByteArray, header: ByteArray, id: ByteArray, size: Long, a: Long, b: Long, answer: ByteArray): ByteArray

    /** Chunk [index] of an original of [size] bytes, opened alone (its counter, the last flag on the object's last chunk only). */
    fun openChunk(master: ByteArray, header: ByteArray, id: ByteArray, size: Long, index: Long, sealedChunk: ByteArray): ByteArray
}

/** The keys made from M, and the code-derived ones. Text that feeds a MAC is given as the app holds it (a String). */
interface KeyMaker : Subject {
    fun id(master: ByteArray, sourceKey: String, size: Long, modifiedMs: Long): ByteArray
    fun tag(master: ByteArray, id: ByteArray, size: Long, modifiedMs: Long): String
    fun stamp(master: ByteArray, targetId: String): String
    fun journalKey(master: ByteArray): ByteArray
    fun sharesKey(master: ByteArray): ByteArray

    /** An object's key from its header: a share item's K_o or K_t. */
    fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, header: ByteArray): ByteArray

    /** A share item's K_o and K_t (null without a thumbnail) from the headers of `o/<id>` and `t/<id>`. */
    fun itemKeys(master: ByteArray, id: ByteArray, original: ByteArray, thumb: ByteArray?): List<ByteArray?>
    fun repoCheck(code: ByteArray): String

    /** M from the key object; the oracle and the core refuse 33 bytes that do not start 0x01. */
    fun openKeyObject(code: ByteArray, sealed: ByteArray): ByteArray
}

/** The recovery code: [parse] answers a verdict word ([Verdict]), [format] the code's text. */
interface Codes : Subject {
    fun parse(typed: String): String
    fun format(code: ByteArray): String
}

/** SigV4, header form and presigned. */
interface Signer : Subject {
    fun sign(c: SignCase): Signed
    fun presign(c: PresignCase): Presigned

    /** Many at once, for a bridge where each call is costly (a process); each answer or its refusal. */
    fun signAll(cases: List<SignCase>): List<Result<Signed>> = cases.map { runCatching { sign(it) } }
    fun presignAll(cases: List<PresignCase>): List<Result<Presigned>> = cases.map { runCatching { presign(it) } }
}

class SignCase(
    val keyId: String,
    val sk: String,
    val region: String,
    val method: String,
    val path: String,
    val query: List<Pair<String, String>>,
    val headers: List<Pair<String, String>>,
    val payload: String,
    val date: String,
    val label: String,
)

class PresignCase(val keyId: String, val sk: String, val region: String, val host: String, val path: String, val date: String, val expires: Long, val label: String)

/** What a signer answers: the signature and the Authorization header's value. */
data class Signed(val signature: String, val authorization: String)

data class Presigned(val url: String, val signature: String)

/** A code verdict as one word, the same for every subject. */
object Verdict {
    fun ok(code: ByteArray) = "ok:" + hex(code)
    fun length(n: Int) = "length:$n"
    fun character(c: String) = "char:" + c.codePoints().toArray().joinToString(",") { "U+%04X".format(it) }
    const val CHECKSUM = "checksum"
    const val VAULT = "vault"
}

fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
