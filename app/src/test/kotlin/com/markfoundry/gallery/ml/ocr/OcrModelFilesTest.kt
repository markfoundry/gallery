package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ModelFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two Live Text OCR models in `assets/models/`: pinned by size and SHA-256, and really there (docs/LIVE-TEXT.md). */
class OcrModelFilesTest {
    private val assets = File("src/main/assets/${ModelFiles.DIR}")

    @Test
    fun theTwoFilesArePinnedByChecksum() {
        assertEquals("ocr_detector.onnx", ModelFiles.OCR_DETECTOR)
        assertEquals("ocr_recognizer.onnx", ModelFiles.OCR_RECOGNIZER)
        assertEquals("d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9", ModelFiles.OCR_DETECTOR_SHA256)
        assertEquals("48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b", ModelFiles.OCR_RECOGNIZER_SHA256)
        assertEquals(4_745_517L, ModelFiles.OCR_DETECTOR_BYTES)
        assertEquals(10_857_958L, ModelFiles.OCR_RECOGNIZER_BYTES)
        assertEquals(setOf(ModelFiles.OCR_DETECTOR, ModelFiles.OCR_RECOGNIZER), ModelFiles.ocrPins().keys)
    }

    /** A swapped or damaged file fails the build, not Live Text at run time. */
    @Test
    fun theBundledFilesMatchTheirPins() {
        for ((name, pin) in ModelFiles.ocrPins()) {
            val file = File(assets, name)
            assertTrue("$name is missing from assets/models", file.isFile)
            assertEquals("$name does not match its pin", pin, ModelFiles.sha256Hex(file.readBytes()))
        }
        assertEquals(ModelFiles.OCR_DETECTOR_BYTES, File(assets, ModelFiles.OCR_DETECTOR).length())
        assertEquals(ModelFiles.OCR_RECOGNIZER_BYTES, File(assets, ModelFiles.OCR_RECOGNIZER).length())
    }

    /** People's status check reads every file in [ModelFiles.pins]: the OCR files stay out of it so People never hashes them. */
    @Test
    fun peoplesPinsDoNotIncludeTheOcrFiles() {
        assertTrue(ModelFiles.pins().keys.none { it.startsWith("ocr_") })
    }
}
