package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.rust.RustShare

/**
 * Kind 5, the share manifest (docs/WEB_SHARING.md section 3): the container of a segment (chunks of 64 KiB, a fresh salt every write), named by its
 * [ShareId], and sealed with a link's own 32 random bytes `S`, **never with the master key**: `K_s = HKDF(S, salt, "gcb1/obj" || 0x05 || id32)`. Sealed
 * and opened by the Rust core ([RustShare]); the limits are checked here first.
 */
internal object ShareSeal {
    /** The most a manifest's plaintext may be. */
    const val MAX_PLAIN = 8 * 1024 * 1024
    const val S_BYTES = 32

    /** The length of a manifest of [MAX_PLAIN] bytes. */
    val MAX_OBJECT: Long = CloudFormat.objectLength(CloudFormat.KIND_SHARE, MAX_PLAIN.toLong())

    fun seal(s: ByteArray, id: ShareId, plain: ByteArray): ByteArray {
        require(s.size == S_BYTES && plain.size <= MAX_PLAIN)
        return RustShare.seal(s, id.id32(), plain)
    }

    /** [manifest] sealed for [id] with [s]; its keys and its text (which holds them) are wiped once sealed, or once that failed. */
    fun sealManifest(s: ByteArray, id: ShareId, manifest: ShareManifest): ByteArray {
        var plain: ByteArray? = null
        try {
            plain = manifest.toBytes()
            return seal(s, id, plain)
        } finally {
            plain?.fill(0)
            manifest.wipe()
        }
    }

    /**
     * The plaintext of the manifest [id] opened with [s]. [CloudCryptoException] for anything else: another kind or exponent, another name or `S`, a cut,
     * reordered or changed chunk, a wrong flag, or an object longer than the biggest manifest (refused before anything is opened).
     */
    fun open(s: ByteArray, id: ShareId, bytes: ByteArray): ByteArray {
        if (s.size != S_BYTES) throw CloudCryptoException("not a link's key")
        if (bytes.size > MAX_OBJECT) throw CloudCryptoException("longer than a share manifest can be")
        return RustShare.open(s, id.id32(), bytes) ?: throw CloudCryptoException("not this manifest")
    }
}
