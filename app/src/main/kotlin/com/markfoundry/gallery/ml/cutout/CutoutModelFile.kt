package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.ModelFiles

/**
 * The U-2-Net small file (`u2netp.onnx`, 4.5 MB, Apache-2.0) bundled in `assets/models/`. The owner approved exactly this
 * file on 25 Dec 2026; the app refuses any other (docs/CUTOUT.md says where it comes from).
 */
object CutoutModelFile {
    // The pin lives in ModelFiles with the other models' (not in its list of People's files).
    const val NAME = ModelFiles.CUTOUT
    const val BYTES = ModelFiles.CUTOUT_BYTES
    const val SHA256 = ModelFiles.CUTOUT_SHA256

    /** [bytes] have the expected size and checksum (the pinned ones unless a test passes others). */
    fun matches(bytes: ByteArray, expectedBytes: Long = BYTES, expectedSha256: String = SHA256): Boolean =
        bytes.size.toLong() == expectedBytes && ModelFiles.sha256Hex(bytes).equals(expectedSha256, ignoreCase = true)
}
