package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelLoadException
import java.io.IOException

/**
 * Where "Cut out subject" gets its one file: the one the user downloaded ([BundledOrDownloaded], with nothing bundled). The
 * bytes are checked against the catalogue's size and SHA-256 before they are handed to ONNX Runtime, whatever their origin. A
 * missing file is a clean [ModelLoadException] (the screen then asks for the download); it is never a crash.
 */
class CutoutModelSource(
    private val model: CatalogModel,
    private val source: BundledOrDownloaded,
) {
    /**
     * The model's bytes, checked against its pin. A [ModelLoadException], and nothing else, when the file is missing, cannot be
     * read or is not the pinned one.
     */
    fun bytes(): ByteArray {
        val pin = model.files.single()
        val bytes = try {
            source.bytes(model, pin.name)
        } catch (e: IOException) {
            throw ModelLoadException("Cutout: ${pin.name} could not be read", e)
        } ?: throw ModelLoadException("Cutout: ${pin.name} is missing: the model has not been downloaded")
        if (!CutoutModelFile.matches(bytes, pin.bytes, pin.sha256)) throw ModelLoadException("Cutout: ${pin.name} is not the approved file")
        return bytes
    }

    /** Whether the file is on this phone and is the pinned one. Cheap once the store has looked at it (it remembers by path, size and time). */
    fun available(): Boolean = source.available(model)
}
