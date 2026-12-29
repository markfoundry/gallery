package com.markfoundry.gallery.backup.cloud.rust

import com.markfoundry.sealedbucket.ffi.Field
import com.markfoundry.sealedbucket.ffi.HttpRequest
import com.markfoundry.sealedbucket.ffi.deriveKey as ffiDeriveKey
import com.markfoundry.sealedbucket.ffi.openObject as ffiOpenObject
import com.markfoundry.sealedbucket.ffi.sealObject as ffiSealObject
import com.markfoundry.sealedbucket.ffi.signRequest as ffiSignRequest

/**
 * The one door from the package into the Rust format layer: the generated bindings stay behind it (the core takes this module with
 * `implementation`, so a host app never sees them). A stub for now, the four calls the pipeline is proved with, in plain Kotlin types;
 * the swap gives it the device self-test and the mapping of `FfiException` to the core's own errors. The first call loads the native
 * library and checks its contract version and each function's checksum: a bindings file that is stale fails there.
 */
object RustFormat {
    fun openObject(ikm: ByteArray, kind: Int, id: ByteArray, sealed: ByteArray): ByteArray = ffiOpenObject(ikm, kind.toUByte(), id, sealed)

    fun sealObject(ikm: ByteArray, kind: Int, id: ByteArray, plain: ByteArray, metaJson: ByteArray?): ByteArray =
        ffiSealObject(ikm, kind.toUByte(), id, plain, metaJson)

    fun deriveKey(ikm: ByteArray, kind: Int, id: ByteArray, header: ByteArray): ByteArray = ffiDeriveKey(ikm, kind.toUByte(), id, header)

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
        return ffiSignRequest(keyId, applicationKey, region, request, unixMs).map { it.name to it.value }
    }
}
