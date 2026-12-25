package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The U-2-Net small file the app reads is exactly the one the owner approved (its size and SHA-256), and it is downloaded, not shipped. */
class CutoutModelFileTest {
    @Test
    fun thePinsAreWhatTheOwnerApproved() {
        assertEquals("u2netp.onnx", CutoutModelFile.NAME)
        assertEquals(4_574_861L, CutoutModelFile.BYTES)
        assertEquals("309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8", CutoutModelFile.SHA256)
    }

    @Test
    fun thereIsOnePinAndItIsTheCataloguesOne() {
        val pin = ModelCatalog.CUTOUT.files.single()
        assertEquals(pin.name, CutoutModelFile.NAME)
        assertEquals(pin.bytes, CutoutModelFile.BYTES)
        assertEquals(pin.sha256, CutoutModelFile.SHA256)
    }

    @Test
    fun aFileIsTrustedOnlyWithTheRightSizeAndChecksum() {
        val good = ByteArray(10) { it.toByte() }
        val sha = ModelFiles.sha256Hex(good)
        assertTrue(CutoutModelFile.matches(good, 10L, sha))
        assertFalse(CutoutModelFile.matches(good, 11L, sha))
        assertFalse(CutoutModelFile.matches(good, 10L, "00".repeat(32)))
        assertFalse(CutoutModelFile.matches(ByteArray(0), 0L, ModelFiles.sha256Hex(ByteArray(0)).replace('e', '0')))
        // Without the expected values it is the real pin that is asked for: some other bytes are refused.
        assertFalse(CutoutModelFile.matches(good))
    }

    @Test
    fun peopleStillNeedsOnlyItsOwnTwoFiles() {
        // The cut-out model is not in the app any more, and was never one of People's pins.
        assertFalse(ModelFiles.pins().containsKey(CutoutModelFile.NAME))
        assertEquals(setOf(ModelFiles.DETECTOR, ModelFiles.RECOGNIZER), ModelFiles.pins().keys)
    }

    /** The model is downloaded, never shipped: nothing of the cut-out may sit in the APK's assets (owner decision 25 Dec 2026). */
    @Test
    fun noCutoutFileIsInTheApp() {
        val assets = File("src/main/assets")
        assertTrue("the assets folder is missing: ${assets.absolutePath}", assets.isDirectory)
        val found = assets.walkTopDown().filter { it.isFile && (it.name.contains("u2net", ignoreCase = true) || it.name.contains("cutout", ignoreCase = true)) }.toList()
        assertTrue("cut-out files in the assets: $found", found.isEmpty())
        // A renamed copy counts too: nothing with the pinned size and the pinned SHA-256, whatever it is called.
        val copies = assets.walkTopDown().filter { it.isFile && it.length() == CutoutModelFile.BYTES && ModelFiles.sha256Hex(it.readBytes()) == CutoutModelFile.SHA256 }.toList()
        assertTrue("the pinned model file under another name in the assets: $copies", copies.isEmpty())
    }

    @Test
    fun theModelIsListedWithItsLicence() {
        val notice = File("../NOTICE").readText()
        assertTrue(notice.contains("U-2-Net"))
        assertTrue(notice.contains(CutoutModelFile.SHA256))
        assertTrue(notice.contains("rembg"))
        // Downloaded on request, not stored in the app.
        assertFalse(notice.contains("assets/models/cutout"))
    }
}
