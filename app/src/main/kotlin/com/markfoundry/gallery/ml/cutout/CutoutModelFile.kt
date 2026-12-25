package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.ModelFiles

/**
 * The U-2-Net small file (`u2netp.onnx`, 4.5 MB, Apache-2.0) bundled in `assets/models/`. The owner approved exactly this
 * file on 25 Dec 2026; the app refuses any other (docs/CUTOUT.md says where it comes from).
 */
object CutoutModelFile {
    const val NAME = "cutout_u2netp.onnx"
    const val BYTES = 4_574_861L
    const val SHA256 = "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8"

    /** [bytes] have the expected size and checksum (the pinned ones unless a test passes others). */
    fun matches(bytes: ByteArray, expectedBytes: Long = BYTES, expectedSha256: String = SHA256): Boolean =
        bytes.size.toLong() == expectedBytes && ModelFiles.sha256Hex(bytes).equals(expectedSha256, ignoreCase = true)
}
