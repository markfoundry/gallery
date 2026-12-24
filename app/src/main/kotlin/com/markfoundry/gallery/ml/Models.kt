package com.markfoundry.gallery.ml

import java.security.MessageDigest

enum class ModelStatus { READY, MISSING, BROKEN }

/** The two model files People needs. Not bundled yet: docs/models.md says where they come from. */
object ModelFiles {
    const val DIR = "models"
    const val DETECTOR = "face_detection_yunet.onnx"
    const val RECOGNIZER = "face_recognition_sface.onnx"

    /** SHA-256 of the approved files, to fill in when the owner approves fetching them. Null = not checked. */
    val DETECTOR_SHA256: String? = null
    val RECOGNIZER_SHA256: String? = null

    /** Smaller than this cannot be either model (YuNet is about 230 KB). */
    const val MIN_BYTES = 16 * 1024

    private val LFS_POINTER = "version https://git-lfs".toByteArray(Charsets.US_ASCII)

    /**
     * READY, or BROKEN for a file that cannot be a model: too small, a Git LFS pointer saved by mistake
     * (the OpenCV Zoo keeps weights in LFS), or a checksum that does not match the approved one.
     */
    fun inspect(head: ByteArray, size: Long, expectedSha256: String?, sha256: () -> String): ModelStatus = when {
        head.size >= LFS_POINTER.size && head.copyOf(LFS_POINTER.size).contentEquals(LFS_POINTER) -> ModelStatus.BROKEN
        size < MIN_BYTES -> ModelStatus.BROKEN
        expectedSha256 != null && !expectedSha256.equals(sha256(), ignoreCase = true) -> ModelStatus.BROKEN
        else -> ModelStatus.READY
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** Where the scanner gets its models. Android: [AssetModelProvider]. Tests: fakes. */
interface ModelProvider {
    /** Cheap: presence and sanity of the files, no model code runs. */
    fun status(): ModelStatus

    /** Identifies the embedding model; stored with the vectors. */
    fun fingerprint(): String

    /** Loads both models. Throws [ModelLoadException] when they cannot be used. */
    fun open(): FacePipeline
}
