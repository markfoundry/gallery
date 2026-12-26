package com.markfoundry.gallery.edit

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which photos "Replace original" may write over, and in what format (owner request 12-25). */
class ReplaceRulesTest {
    private val plain = MediaFeatures()

    @Test
    fun jpegPngAndWebpCanBeReplacedInTheirOwnFormat() {
        for (mime in listOf("image/jpeg", "image/jpg", "image/png", "image/webp", "IMAGE/JPEG")) {
            assertNull(mime, ReplaceRules.block(mime, plain, hasAlpha = false, canReadLocation = true, backupKept = false))
        }
        assertEquals(ReplaceFormat.JPEG, ReplaceRules.format("image/jpeg"))
        assertEquals(ReplaceFormat.PNG, ReplaceRules.format("image/png"))
        assertEquals(ReplaceFormat.WEBP_LOSSY, ReplaceRules.format("image/webp", webp("VP8 ")))
        assertEquals(ReplaceFormat.WEBP_LOSSLESS, ReplaceRules.format("image/webp", webp("VP8L")))
        // Extended WebP: the picture chunk comes after VP8X (and ICCP).
        assertEquals(ReplaceFormat.WEBP_LOSSLESS, ReplaceRules.format("image/webp", webp("VP8X", 10, "ICCP", 5, "VP8L")))
        assertEquals(ReplaceFormat.WEBP_LOSSY, ReplaceRules.format("image/webp", webp("VP8X", 10, "VP8 ")))
        assertNull(ReplaceRules.format("image/heic"))
    }

    @Test
    fun formatsThatCannotBeWrittenBackFaithfullyAreCopyOnlyWithTheirReason() {
        assertEquals(ReplaceBlock.HEIC, ReplaceRules.block("image/heic", plain, false, true, backupKept = false))
        assertEquals(ReplaceBlock.HEIC, ReplaceRules.block("image/heif", plain, false, true, backupKept = false))
        assertEquals(ReplaceBlock.AVIF, ReplaceRules.block("image/avif", plain, false, true, backupKept = false))
        assertEquals(ReplaceBlock.GIF, ReplaceRules.block("image/gif", plain, false, true, backupKept = false))
        assertEquals(ReplaceBlock.OTHER_FORMAT, ReplaceRules.block("image/x-adobe-dng", plain, false, true, backupKept = false))
        assertEquals(ReplaceBlock.MOTION_PHOTO, ReplaceRules.block("image/jpeg", MediaFeatures(motionPhoto = true), false, true, backupKept = false))
        assertEquals(ReplaceBlock.ULTRA_HDR, ReplaceRules.block("image/jpeg", MediaFeatures(ultraHdr = true), false, true, backupKept = false))
        assertEquals(ReplaceBlock.TRANSPARENCY, ReplaceRules.block("image/png", plain, hasAlpha = true, canReadLocation = true, backupKept = false))
        assertEquals(ReplaceBlock.LOCATION_HIDDEN, ReplaceRules.block("image/jpeg", plain, hasAlpha = false, canReadLocation = false, backupKept = false))
        // Each reason is one honest sentence pair that says what happens instead.
        for (b in ReplaceBlock.entries) assertTrue(b.name, b.text.endsWith(".") && b.text.length < 110)
    }

    @Test
    fun whatOnlyTheOpenedFileShowsAlsoBlocksAReplace() {
        // The extra facts block in the order of what is lost.
        assertEquals(ReplaceBlock.ANIMATED, ReplaceRules.block("image/webp", plain, false, true, animated = true, backupKept = false))
        assertEquals(ReplaceBlock.ANIMATED, ReplaceRules.block("image/png", MediaFeatures(motionPhoto = true), false, true, animated = true, backupKept = false))
        assertEquals(ReplaceBlock.ULTRA_HDR, ReplaceRules.block("image/jpeg", plain, false, true, hasGainmap = true, backupKept = false))
        assertEquals(ReplaceBlock.SAMSUNG_DATA, ReplaceRules.block("image/jpeg", plain, false, true, samsungData = true, backupKept = false))
        assertEquals(ReplaceBlock.UNDO_PENDING, ReplaceRules.block("image/jpeg", plain, false, true, backupKept = true))
        // A location Photos cannot read is still said last of the blocks.
        assertEquals(ReplaceBlock.UNDO_PENDING, ReplaceRules.block("image/jpeg", plain, false, false, backupKept = true))
        assertNull(ReplaceRules.block("image/jpeg", plain, false, true, animated = false, hasGainmap = false, samsungData = false, backupKept = false))
    }

    @Test
    fun onlyTheHourOfUndoIsATemporaryReason() {
        assertTrue(ReplaceBlock.UNDO_PENDING.temporary)
        for (b in ReplaceBlock.entries - ReplaceBlock.UNDO_PENDING) assertFalse(b.name, b.temporary)
        // It names any change in place, not only a replace: Remove location and Compress make the same backup.
        assertFalse(ReplaceBlock.UNDO_PENDING.text.contains("Replaced"))
    }

    @Test
    fun onlyADateFromTheFilesLastChangeIsKeptInPhotosAfterAReplace() {
        val modified = testItem(1).copy(dateSource = DateSource.MODIFIED)
        assertEquals(modified.takenMs, ReplaceRules.keepDate(modified))
        for (s in DateSource.entries - DateSource.MODIFIED) assertNull(s.name, ReplaceRules.keepDate(testItem(1).copy(dateSource = s)))
        assertNull(ReplaceRules.keepDate(testItem(1, takenMs = 0).copy(dateSource = DateSource.MODIFIED)))
    }

    @Test
    fun aDamagedWebpHeaderIsNotTakenForLossless() {
        assertFalse(ReplaceRules.isLosslessWebp(ByteArray(0)))
        assertFalse(ReplaceRules.isLosslessWebp("RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(ReplaceRules.isLosslessWebp(webp("VP8X", -8)))
    }

    /** RIFF....WEBP then chunks: a type, then (for all but the last) its payload length. */
    private fun webp(vararg chunks: Any): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write("RIFF".toByteArray()); out.write(byteArrayOf(0, 0, 0, 0)); out.write("WEBP".toByteArray())
        var i = 0
        while (i < chunks.size) {
            out.write((chunks[i] as String).toByteArray(Charsets.ISO_8859_1))
            val len = (chunks.getOrNull(i + 1) as? Int) ?: 4
            out.write(byteArrayOf(len.toByte(), (len shr 8).toByte(), (len shr 16).toByte(), (len shr 24).toByte()))
            repeat(maxOf(0, len) + (len and 1)) { out.write(0) }
            i += if (chunks.getOrNull(i + 1) is Int) 2 else 1
        }
        return out.toByteArray()
    }
}
