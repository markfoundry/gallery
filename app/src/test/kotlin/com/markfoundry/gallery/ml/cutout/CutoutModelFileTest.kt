package com.markfoundry.gallery.ml.cutout

import com.markfoundry.gallery.ml.ModelFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The U-2-Net small file bundled in the app is exactly the one the owner approved (its size and SHA-256). */
class CutoutModelFileTest {
    @Test
    fun theBundledFileIsThePinnedOne() {
        val file = File("src/main/assets/${ModelFiles.DIR}/${CutoutModelFile.NAME}")
        assertTrue("${CutoutModelFile.NAME} is missing from assets/models", file.isFile)
        assertEquals(CutoutModelFile.BYTES, file.length())
        assertEquals(CutoutModelFile.SHA256, ModelFiles.sha256Hex(file.readBytes()))
    }

    @Test
    fun thePinsAreWhatTheOwnerApproved() {
        assertEquals("cutout_u2netp.onnx", CutoutModelFile.NAME)
        assertEquals(4_574_861L, CutoutModelFile.BYTES)
        assertEquals("309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8", CutoutModelFile.SHA256)
    }

    @Test
    fun aFileIsTrustedOnlyWithTheRightSizeAndChecksum() {
        val good = ByteArray(10) { it.toByte() }
        val sha = ModelFiles.sha256Hex(good)
        assertTrue(CutoutModelFile.matches(good, 10L, sha))
        assertFalse(CutoutModelFile.matches(good, 11L, sha))
        assertFalse(CutoutModelFile.matches(good, 10L, "00".repeat(32)))
        assertFalse(CutoutModelFile.matches(ByteArray(0), 0L, ModelFiles.sha256Hex(ByteArray(0)).replace('e', '0')))
    }

    @Test
    fun peopleStillNeedsOnlyItsOwnTwoFiles() {
        // The cut-out model sits in the same folder but is not one of People's pins.
        assertFalse(ModelFiles.pins().containsKey(CutoutModelFile.NAME))
    }

    @Test
    fun theModelIsListedWithItsLicence() {
        val notice = File("../NOTICE").readText()
        assertTrue(notice.contains("U-2-Net"))
        assertTrue(notice.contains(CutoutModelFile.SHA256))
        assertTrue(notice.contains("rembg"))
    }
}
