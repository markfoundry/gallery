package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelFiles

/**
 * The U-2-Net small file (`u2netp.onnx`, 4.5 MB, Apache-2.0) that "Cut out subject" reads. It is not in the app: the user
 * downloads it after saying yes (`ModelCatalog.CUTOUT`, docs/CUTOUT.md says where it comes from). The owner approved exactly
 * this file on 25 Dec 2026; the app refuses any other. The name, size and SHA-256 are the catalogue's, so there is one pin.
 */
object CutoutModelFile {
    private val pin = ModelCatalog.CUTOUT.files.single()

    val NAME: String = pin.name
    val BYTES: Long = pin.bytes
    val SHA256: String = pin.sha256

    /** [bytes] have the expected size and checksum (the pinned ones unless a test passes others). */
    fun matches(bytes: ByteArray, expectedBytes: Long = BYTES, expectedSha256: String = SHA256): Boolean =
        bytes.size.toLong() == expectedBytes && ModelFiles.sha256Hex(bytes).equals(expectedSha256, ignoreCase = true)
}
