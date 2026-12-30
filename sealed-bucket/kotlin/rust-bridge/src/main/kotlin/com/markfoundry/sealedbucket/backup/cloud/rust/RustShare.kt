package com.markfoundry.sealedbucket.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.openObject
import com.markfoundry.sealedbucket.ffi.sealObject

/**
 * What a share link is sealed with through the Rust core, in plain Kotlin types: the manifest (kind 5) under the link's own S, and the list key.
 * Every call passes [RustFormat]'s gate: a library that is not usable is [FormatUnavailable], never a manifest that does not open.
 */
object RustShare {
    private const val KIND_SHARE: UByte = 5u

    /** [plain] sealed as a manifest under the link's own [s] for the 32-byte name field [id32], with a fresh salt. */
    fun seal(s: ByteArray, id32: ByteArray, plain: ByteArray): ByteArray = try {
        RustFormat.call { sealObject(s, KIND_SHARE, id32, plain, null) }
    } catch (e: FormatRefusal) {
        throw if (e.why == FormatRefusal.Why.REFUSED) IllegalArgumentException(e.message, e) else e
    }

    /** The plaintext of the manifest [id32] opened with [s], or null for anything the core refuses (another kind, name or S, any damage). */
    fun open(s: ByteArray, id32: ByteArray, sealed: ByteArray): ByteArray? = try {
        RustFormat.call { openObject(s, KIND_SHARE, id32, sealed) }
    } catch (_: FormatRefusal) {
        null
    }

    /** The key of the phone's list of share links from [master] (M, which the caller still wipes): a copy the caller wipes. */
    fun sharesKey(master: ByteArray): ByteArray = RustFormat.keys(master).use { it.sharesKey() }
}
