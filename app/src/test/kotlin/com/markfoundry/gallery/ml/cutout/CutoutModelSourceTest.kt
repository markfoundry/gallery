package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ModelStore
import com.markfoundry.gallery.net.RemoteFile
import java.io.File
import java.io.IOException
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
 * How "Cut out subject" asks for its one file (docs/CUTOUT.md): through the model store's seam, with nothing bundled, always
 * checked against the pin. Without the file it is a clean failure and "not available", never a crash.
 */
class CutoutModelSourceTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val bytes = ByteArray(400) { (it * 3).toByte() }

    /** A catalogue entry shaped like the real one, with a tiny file whose pin is the real bytes. */
    private val toy = CatalogModel(
        id = "toy-cutout", title = "Toy", purpose = "A tiny file for the tests of the cut-out source, nothing more.", licenceFile = "licence_apache_2_0",
        licenceName = "Apache License 2.0", dir = "models/toy-cutout",
        files = listOf(RemoteFile(CutoutModelFile.NAME, bytes.size.toLong(), sha(bytes), "https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx")),
        requiredFor = ModelCatalog.CUTOUT.requiredFor,
    )

    private fun source() = CutoutModelSource(toy, BundledOrDownloaded(ModelStore(tmp.root, listOf(toy))) { null })

    private fun dir() = File(tmp.root, toy.dir).also { it.mkdirs() }

    @Test
    fun theCatalogueNamesTheApprovedFile() {
        val file = ModelCatalog.CUTOUT.files.single()
        assertEquals("u2netp.onnx", file.name)
        assertEquals(4_574_861L, file.bytes)
        assertEquals("309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8", file.sha256)
        assertEquals("https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx", file.url)
    }

    @Test
    fun nothingDownloadedIsNotAvailableAndAClearFailure() {
        val s = source()
        assertFalse(s.available())
        try {
            s.bytes()
            fail("expected a load failure")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("has not been downloaded"))
        }
    }

    @Test
    fun theDownloadedFileIsHandedOut() {
        File(dir(), CutoutModelFile.NAME).writeBytes(bytes)
        val s = source()
        assertTrue(s.available())
        assertArrayEquals(bytes, s.bytes())
    }

    @Test
    fun aFileOfTheRightSizeButOtherBytesIsRefused() {
        File(dir(), CutoutModelFile.NAME).writeBytes(ByteArray(bytes.size) { 9 })
        val s = source()
        assertFalse(s.available())
        try {
            s.bytes()
            fail("expected the wrong bytes to be refused")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains(CutoutModelFile.NAME))
        }
    }

    @Test
    fun aHalfDownloadedFileIsNotTheModel() {
        // The downloader writes `.dl` and renames when the hash matches: a leftover part is never read.
        File(dir(), CutoutModelFile.NAME + ".dl").writeBytes(bytes.copyOf(100))
        assertFalse(source().available())
    }

    @Test
    fun deletingTheFileTakesAvailabilityAway() {
        File(dir(), CutoutModelFile.NAME).writeBytes(bytes)
        val s = source()
        assertTrue(s.available())
        File(tmp.root, toy.dir).deleteRecursively()
        assertFalse("Delete under Privacy > Downloaded models must switch Cut out off at once", s.available())
    }

    @Test
    fun anUnreadableFileIsALoadFailureNotAnIoError() {
        // The contract of OrtMatteModel.open: a ModelLoadException and nothing else (the old asset read caught FileNotFoundException).
        val s = CutoutModelSource(toy, BundledOrDownloaded(ModelStore(tmp.root, listOf(toy))) { throw IOException("disk went away") })
        try {
            s.bytes()
            fail("expected a load failure")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("could not be read"))
            assertTrue(e.cause is IOException)
        }
    }

    @Test
    fun bytesThatAreNotThePinnedFileAreRefusedWhereverTheyComeFrom() {
        // The in-memory check in bytes(): whatever the store handed over, ONNX Runtime only gets the pinned bytes.
        val wrong = ByteArray(bytes.size) { 9 }
        val other = CutoutModelSource(toy, BundledOrDownloaded(ModelStore(tmp.root, listOf(toy))) { wrong })
        try {
            other.bytes()
            fail("expected the wrong bytes to be refused")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("is not the approved file"))
        }
        // The same seam with the right bytes passes, so the refusal above is the check and not the seam.
        assertArrayEquals(bytes, CutoutModelSource(toy, BundledOrDownloaded(ModelStore(tmp.root, listOf(toy))) { bytes }).bytes())
        // And a short copy of the right size claim is refused too.
        try {
            CutoutModelSource(toy, BundledOrDownloaded(ModelStore(tmp.root, listOf(toy))) { bytes.copyOf(bytes.size - 1) }).bytes()
            fail("expected the short bytes to be refused")
        } catch (_: ModelLoadException) {
        }
    }

    @Test
    fun aFileSwappedAfterTheStoreTrustedItIsStillRefusedAtLoad() {
        val file = File(dir(), CutoutModelFile.NAME)
        file.writeBytes(bytes)
        val stamp = file.lastModified()
        val s = source()
        assertTrue("the store looks at the file once and trusts it by path, size and time", s.available())
        // Same size, same modification time, other bytes: the store's memory still says "pinned file".
        file.writeBytes(ByteArray(bytes.size) { 7 })
        assertTrue(file.setLastModified(stamp))
        try {
            s.bytes()
            fail("expected the swapped file to be refused")
        } catch (e: ModelLoadException) {
            assertTrue(e.message!!, e.message!!.contains("is not the approved file"))
        }
    }
}
