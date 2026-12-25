package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelFiles
import com.markfoundry.gallery.ml.ModelLoadException

/** The two Live Text files by their catalogue names (docs/models.md section 10). There is no separate dictionary file: see [OnnxMetadata]. */
object OcrFiles {
    const val DETECTOR = "ocr_det.onnx"
    const val RECOGNIZER = "ocr_rec.onnx"
}

/**
 * Where Live Text gets its two files: the ones the user downloaded ([BundledOrDownloaded], with nothing bundled). The bytes
 * are checked against the catalogue's SHA-256 before they are handed to ONNX Runtime, whatever their origin. Missing files are
 * a clean [ModelLoadException] (the viewer and the index pass then do nothing); they are never a crash.
 */
class OcrModelSource(
    private val model: CatalogModel,
    private val source: BundledOrDownloaded,
) {
    /** The bytes of the Live Text file [name], checked against its pin. A [ModelLoadException] when it is missing or is not the pinned file. */
    fun bytes(name: String): ByteArray {
        val pin = model.file(name) ?: throw ModelLoadException("OCR: $name is not a Live Text file")
        val bytes = source.bytes(model, name) ?: throw ModelLoadException("OCR: $name is missing: the model files have not been downloaded")
        if (!pin.sha256.equals(ModelFiles.sha256Hex(bytes), ignoreCase = true)) throw ModelLoadException("OCR: $name is not the approved file")
        return bytes
    }

    /** Whether both files are on this phone and are the pinned ones. Cheap once the store has looked at them (it remembers by path, size and time). */
    fun available(): Boolean = source.available(model)
}
