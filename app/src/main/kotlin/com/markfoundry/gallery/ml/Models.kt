package com.markfoundry.gallery.ml

import java.security.MessageDigest

enum class ModelStatus { READY, MISSING, BROKEN }

/** The two model files People needs, in `assets/models/` (approved by the owner 25 Dec 2026): docs/models.md says where they come from. */
object ModelFiles {
    const val DIR = "models"
    const val DETECTOR = "face_detection_yunet.onnx"
    const val RECOGNIZER = "face_recognition_sface.onnx"

    /**
     * SHA-256 of the approved files (the owner approved fetching them on 25 Dec 2026): YuNet `face_detection_yunet_2023mar`
     * and SFace `face_recognition_sface_2021dec_int8`, both from the OpenCV Zoo. A file with another checksum is BROKEN, a
     * null pin would mean "not approved": no file is trusted then (review 25 Dec, P1 12).
     */
    val DETECTOR_SHA256: String? = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"
    val RECOGNIZER_SHA256: String? = "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a"

    /** Both files pinned. Until then People never runs a model (docs/models.md, section 9 lists what to verify first). */
    val approved: Boolean get() = DETECTOR_SHA256 != null && RECOGNIZER_SHA256 != null

    /** Each file with its approved checksum. */
    fun pins(): Map<String, String?> = linkedMapOf(DETECTOR to DETECTOR_SHA256, RECOGNIZER to RECOGNIZER_SHA256)

    /** Smaller than this cannot be either model (YuNet is about 230 KB). */
    const val MIN_BYTES = 16 * 1024

    private val LFS_POINTER = "version https://git-lfs".toByteArray(Charsets.US_ASCII)

    /**
     * READY only for a file whose checksum matches its approved one. BROKEN for a file that cannot be a model (too
     * small, a Git LFS pointer saved by mistake: the OpenCV Zoo keeps weights in LFS) or the wrong checksum. MISSING
     * when no checksum is approved: an unapproved file is treated as no file.
     */
    fun inspect(head: ByteArray, size: Long, expectedSha256: String?, sha256: () -> String): ModelStatus = when {
        head.size >= LFS_POINTER.size && head.copyOf(LFS_POINTER.size).contentEquals(LFS_POINTER) -> ModelStatus.BROKEN
        size < MIN_BYTES -> ModelStatus.BROKEN
        expectedSha256 == null -> ModelStatus.MISSING
        !expectedSha256.equals(sha256(), ignoreCase = true) -> ModelStatus.BROKEN
        else -> ModelStatus.READY
    }

    /**
     * The models' status from the files [present] in the assets folder. MISSING, without reading anything, while any
     * file has no approved checksum in [pins] or is absent; otherwise the first problem [inspect] finds, else READY.
     */
    fun status(present: Set<String>, pins: Map<String, String?>, read: (String) -> ByteArray): ModelStatus {
        if (pins.values.any { it == null } || !present.containsAll(pins.keys)) return ModelStatus.MISSING
        return pins.entries.map { (name, sha) ->
            val bytes = read(name)
            inspect(bytes.copyOf(minOf(64, bytes.size)), bytes.size.toLong(), sha) { sha256Hex(bytes) }
        }.firstOrNull { it != ModelStatus.READY } ?: ModelStatus.READY
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // Live Text (text in photos). PP-OCRv4 detector and Chinese + English recognizer, ONNX by RapidOCR (Apache-2.0), approved
    // by the owner 25 Dec 2026 (docs/LIVE-TEXT.md). Kept out of [pins]: People's status check hashes every file in it.
    const val OCR_DETECTOR = "ocr_detector.onnx"
    const val OCR_RECOGNIZER = "ocr_recognizer.onnx"
    const val OCR_DETECTOR_SHA256 = "d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9"
    const val OCR_RECOGNIZER_SHA256 = "48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b"
    const val OCR_DETECTOR_BYTES = 4_745_517L
    const val OCR_RECOGNIZER_BYTES = 10_857_958L

    /** The two OCR files with their checksums. */
    fun ocrPins(): Map<String, String> = linkedMapOf(OCR_DETECTOR to OCR_DETECTOR_SHA256, OCR_RECOGNIZER to OCR_RECOGNIZER_SHA256)

    /**
     * "Cut out subject" (docs/CUTOUT.md): U-2-Net small, `u2netp.onnx` from rembg's release, approved by the owner on
     * 25 Dec 2026. Bundled in the same folder but NOT in [pins]: People's status must not depend on a file it never
     * reads. `CutoutModelFile.matches` checks size and checksum at every load.
     */
    const val CUTOUT = "cutout_u2netp.onnx"
    const val CUTOUT_BYTES = 4_574_861L
    const val CUTOUT_SHA256 = "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8"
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
