package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelFiles
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ModelStore
import com.markfoundry.gallery.net.RemoteFile
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * How Live Text asks for its two files (docs/LIVE-TEXT.md): through the model store's seam, a downloaded copy first and the
 * one inside the app second, always checked against the pin. The catalogue and the bundled pins must name the same bytes.
 */
class OcrModelSourceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val det = ByteArray(300) { it.toByte() }
    private val rec = ByteArray(200) { (it * 7).toByte() }

    /** A catalogue entry shaped like the real one, with tiny files whose pins are the real bytes. */
    private val toy = CatalogModel(
        id = "toy-ocr", title = "Toy", purpose = "Tiny files for the tests of the Live Text source, nothing more.", licenceFile = "licence_apache_2_0",
        licenceName = "Apache License 2.0", dir = "models/toy-ocr",
        files = listOf(
            RemoteFile(OcrFiles.DETECTOR, det.size.toLong(), sha(det), "https://huggingface.co/d"),
            RemoteFile(OcrFiles.RECOGNIZER, rec.size.toLong(), sha(rec), "https://huggingface.co/r"),
        ),
        requiredFor = ModelCatalog.OCR.requiredFor,
    )

    private fun source(bundled: (String) -> ByteArray?) = OcrModelSource(toy, BundledOrDownloaded(ModelStore(tmp.root, listOf(toy))) { bundled(it) })

    private fun dir() = File(tmp.root, toy.dir).also { it.mkdirs() }

    @Test
    fun theCatalogueAndTheBundledPinsNameTheSameBytes() {
        val pins = ModelFiles.ocrPins()
        assertEquals(setOf(OcrFiles.DETECTOR, OcrFiles.RECOGNIZER), ModelCatalog.OCR.files.map { it.name }.toSet())
        for (f in ModelCatalog.OCR.files) {
            val asset = OcrFiles.assetName(f.name)
            assertNotNull("${f.name} has no bundled name", asset)
            assertEquals("${f.name}: the catalogue and the bundled pin differ in SHA-256", pins[asset], f.sha256)
        }
        assertEquals(ModelFiles.OCR_DETECTOR_BYTES, ModelCatalog.OCR.file(OcrFiles.DETECTOR)!!.bytes)
        assertEquals(ModelFiles.OCR_RECOGNIZER_BYTES, ModelCatalog.OCR.file(OcrFiles.RECOGNIZER)!!.bytes)
        assertNull(OcrFiles.assetName("something.onnx"))
    }

    @Test
    fun theBundledCopyIsUsedWhenNothingWasDownloaded() {
        val s = source { if (it == OcrFiles.DETECTOR) det else if (it == OcrFiles.RECOGNIZER) rec else null }
        assertTrue(s.available())
        assertArrayEquals(det, s.bytes(OcrFiles.DETECTOR))
        assertArrayEquals(rec, s.bytes(OcrFiles.RECOGNIZER))
    }

    @Test
    fun aDownloadedCopyWinsOverTheBundledOne() {
        // The bundled lambda would hand out wrong bytes: the downloaded file is the one that is read.
        File(dir(), OcrFiles.DETECTOR).writeBytes(det)
        File(dir(), OcrFiles.RECOGNIZER).writeBytes(rec)
        val s = source { ByteArray(3) }
        assertTrue(s.available())
        assertArrayEquals(det, s.bytes(OcrFiles.DETECTOR))
        assertArrayEquals(rec, s.bytes(OcrFiles.RECOGNIZER))
    }

    @Test
    fun aBundledFileThatIsNotThePinnedOneIsRefused() {
        val s = source { ByteArray(it.length) }
        assertFalse(s.available())
        try {
            s.bytes(OcrFiles.DETECTOR)
            fail("expected the wrong bytes to be refused")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains(OcrFiles.DETECTOR))
        }
    }

    @Test
    fun aFileThatIsNowhereIsAClearFailureNotACrash() {
        val s = source { null }
        assertFalse(s.available())
        try {
            s.bytes(OcrFiles.RECOGNIZER)
            fail("expected a load failure")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("missing"))
        }
        try {
            s.bytes("not-a-live-text-file.onnx")
            fail("expected a load failure")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("not-a-live-text-file.onnx"))
        }
    }

    @Test
    fun theAnswerIsRememberedSoTheFilesAreHashedOnce() {
        var reads = 0
        val s = source { reads++; if (it == OcrFiles.DETECTOR) det else rec }
        assertTrue(s.available())
        assertTrue(s.available())
        assertEquals("the two bundled files are read once for the check", 2, reads)
    }
}
