package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ModelStore
import com.markfoundry.gallery.net.RemoteFile
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * How Live Text asks for its two files (docs/LIVE-TEXT.md): through the model store's seam, with nothing bundled, always
 * checked against the pin. Without the files it is a clean failure and "not available", never a crash.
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

    private fun source() = OcrModelSource(toy, BundledOrDownloaded(ModelStore(tmp.root, listOf(toy))) { null })

    private fun dir() = File(tmp.root, toy.dir).also { it.mkdirs() }

    /** The sizes and SHA-256 the owner approved on 25 Dec 2026 (docs/models.md section 10.2): the catalogue must carry exactly these. */
    @Test
    fun theCatalogueNamesTheApprovedFiles() {
        val files = ModelCatalog.OCR.files
        assertEquals(listOf(OcrFiles.DETECTOR, OcrFiles.RECOGNIZER), files.map { it.name })
        assertEquals(4_745_517L, files[0].bytes)
        assertEquals("d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9", files[0].sha256)
        assertEquals(10_857_958L, files[1].bytes)
        assertEquals("48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b", files[1].sha256)
        assertEquals(15_603_475L, ModelCatalog.OCR.totalBytes)
        // The dictionary is not a third file: it is read from the recogniser's own metadata.
        assertEquals(2, files.size)
    }

    /** The two models are downloaded, never shipped: nothing of Live Text may sit in the APK's assets (owner decision 25 Dec 2026). */
    @Test
    fun noOcrFileIsInTheApp() {
        val assets = File("src/main/assets")
        val found = assets.walkTopDown().filter { it.isFile && (it.name.startsWith("ocr_") || it.name.contains("ppocr", ignoreCase = true)) }.toList()
        assertTrue("OCR files in the assets: $found", found.isEmpty())
    }

    @Test
    fun nothingDownloadedIsNotAvailableAndAClearFailure() {
        val s = source()
        assertFalse(s.available())
        try {
            s.bytes(OcrFiles.DETECTOR)
            fail("expected a load failure")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("have not been downloaded"))
        }
    }

    @Test
    fun oneFileIsNotEnough() {
        File(dir(), OcrFiles.DETECTOR).writeBytes(det)
        val s = source()
        assertFalse(s.available())
        assertArrayEquals(det, s.bytes(OcrFiles.DETECTOR))
        try {
            s.bytes(OcrFiles.RECOGNIZER)
            fail("expected a load failure")
        } catch (_: ModelLoadException) {
        }
    }

    @Test
    fun bothDownloadedFilesAreHandedOut() {
        File(dir(), OcrFiles.DETECTOR).writeBytes(det)
        File(dir(), OcrFiles.RECOGNIZER).writeBytes(rec)
        val s = source()
        assertTrue(s.available())
        assertArrayEquals(det, s.bytes(OcrFiles.DETECTOR))
        assertArrayEquals(rec, s.bytes(OcrFiles.RECOGNIZER))
    }

    @Test
    fun aFileOfTheRightSizeButOtherBytesIsRefused() {
        File(dir(), OcrFiles.DETECTOR).writeBytes(ByteArray(det.size) { 9 })
        File(dir(), OcrFiles.RECOGNIZER).writeBytes(rec)
        val s = source()
        assertFalse(s.available())
        try {
            s.bytes(OcrFiles.DETECTOR)
            fail("expected the wrong bytes to be refused")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains(OcrFiles.DETECTOR))
        }
    }

    @Test
    fun aNameThatIsNotALiveTextFileIsRefused() {
        try {
            source().bytes("not-a-live-text-file.onnx")
            fail("expected a load failure")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("not-a-live-text-file.onnx"))
        }
    }

    @Test
    fun deletingTheFilesTakesAvailabilityAway() {
        File(dir(), OcrFiles.DETECTOR).writeBytes(det)
        File(dir(), OcrFiles.RECOGNIZER).writeBytes(rec)
        val s = source()
        assertTrue(s.available())
        File(tmp.root, toy.dir).deleteRecursively()
        assertFalse("Delete under Privacy > Downloaded models must switch Live Text off at once", s.available())
    }
}
