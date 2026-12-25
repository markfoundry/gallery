package com.markfoundry.gallery.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two Apache-2.0 licence files of the OCR models (docs/LIVE-TEXT.md). */
class LiveTextLicencesTest {
    @Test
    fun theOcrModelsAreCreditedToPaddleOcrAndRapidOcr() {
        val names = OpenSourceLicences.models.map { it.name }
        assertTrue(names.any { it.contains("PP-OCRv4 text detector") })
        assertTrue(names.any { it.contains("ONNX conversion") })
        val licences = OpenSourceLicences.models.map { it.licence }
        assertTrue(OpenSourceLicences.Licence.APACHE_2_PADDLEOCR in licences)
        assertTrue(OpenSourceLicences.Licence.APACHE_2_RAPIDOCR in licences)
        // The texts are the upstream files, fetched, not typed.
        for (l in listOf(OpenSourceLicences.Licence.APACHE_2_PADDLEOCR, OpenSourceLicences.Licence.APACHE_2_RAPIDOCR)) {
            val text = File("src/main/res/raw/${l.file}.txt").readText()
            assertTrue(l.name, l.marker in text && "END OF TERMS AND CONDITIONS" in text)
        }
        assertEquals(File("src/main/res/raw/licence_apache_2_paddleocr.txt").readText(), File("../licenses/Apache-2.0-PaddleOCR.txt").readText())
        assertEquals(File("src/main/res/raw/licence_apache_2_rapidocr.txt").readText(), File("../licenses/Apache-2.0-RapidOCR.txt").readText())
    }
}
