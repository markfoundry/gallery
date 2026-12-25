package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelFiles
import com.markfoundry.gallery.ml.ModelLoadException

/**
 * The two Live Text files by their catalogue names (docs/models.md section 10). The copy inside the app is stored under the
 * names the models shipped with ([ModelFiles.OCR_DETECTOR], [ModelFiles.OCR_RECOGNIZER]).
 */
object OcrFiles {
    const val DETECTOR = "ocr_det.onnx"
    const val RECOGNIZER = "ocr_rec.onnx"

    /** The asset the bundled copy of catalogue file [name] is stored as; null for a name that is not a Live Text file. */
    fun assetName(name: String): String? = when (name) {
        DETECTOR -> ModelFiles.OCR_DETECTOR
        RECOGNIZER -> ModelFiles.OCR_RECOGNIZER
        else -> null
    }
}

/**
 * Where Live Text gets its two files: a copy the user downloaded wins, else the one inside the app ([BundledOrDownloaded]).
 * Whichever it is, the bytes are checked against the catalogue's SHA-256 before they are handed to ONNX Runtime. To ship the
 * models by download only, drop the two assets and the bundled lambda in `OcrService`: nothing here changes.
 */
class OcrModelSource(
    private val model: CatalogModel,
    private val source: BundledOrDownloaded,
) {
    @Volatile private var verified = false

    /** The bytes of the Live Text file [name], checked against its pin. A [ModelLoadException] when it is missing or is not the pinned file. */
    fun bytes(name: String): ByteArray {
        val pin = model.file(name) ?: throw ModelLoadException("OCR: $name is not a Live Text file")
        val bytes = source.bytes(model, name) ?: throw ModelLoadException("OCR: $name is missing from the app and has not been downloaded")
        if (!pin.sha256.equals(ModelFiles.sha256Hex(bytes), ignoreCase = true)) throw ModelLoadException("OCR: $name is not the approved file")
        return bytes
    }

    /** Whether both files can be read and are the pinned ones. Checked once per process when it is true. */
    fun available(): Boolean {
        if (verified) return true
        val ok = try {
            for (f in model.files) bytes(f.name)
            true
        } catch (e: ModelLoadException) {
            false
        }
        verified = ok
        return ok
    }
}
