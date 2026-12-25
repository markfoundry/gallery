package com.markfoundry.gallery.ml.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CutoutSupportTest {
    private fun can(mime: String, name: String = "x", video: Boolean = false, trash: Boolean = false, sdk: Int = 36) =
        CutoutSupport.canCutOut(mime, name, isVideo = video, inTrash = trash, sdk = sdk)

    @Test
    fun stillPhotosOfTheCommonFormatsCanBeCutOut() {
        for (mime in listOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/bmp")) assertTrue(mime, can(mime))
        assertTrue(can("image/avif", sdk = 31))
    }

    @Test
    fun avifNeedsAndroid12() {
        assertFalse(can("image/avif", sdk = 30))
    }

    @Test
    fun videosGifsAndVectorsAreLeftOut() {
        assertFalse(can("video/mp4", video = true))
        assertFalse(can("image/gif"))
        assertFalse(can("image/svg+xml"))
        assertFalse(can("image/x-icon"))
    }

    @Test
    fun formatsThePhoneCannotDecodeAreLeftOut() {
        assertFalse(can("image/tiff"))
        assertFalse(can("image/jxl"))
        assertFalse(can("image/vnd.adobe.photoshop"))
        assertFalse(can("application/pdf"))
    }

    @Test
    fun rawFilesAndTrashAreLeftOut() {
        assertFalse(can("image/x-adobe-dng", "a.dng"))
        assertFalse(can("image/x-canon-cr2", "a.cr2"))
        assertFalse(can("image/jpeg", trash = true))
    }

    @Test
    fun aVagueTypeFallsBackToTheFileName() {
        assertTrue(can("application/octet-stream", "photo.jpg"))
        assertFalse(can("application/octet-stream", "anim.gif"))
        assertEquals(false, can("", ""))
    }

    @Test
    fun theSavedNameIsTheOriginalsWithACutoutSuffixAndPngExtension() {
        assertEquals("IMG_001_cutout.png", CutoutSupport.savedName("IMG_001.jpg", sticker = false))
        assertEquals("IMG_001_sticker.png", CutoutSupport.savedName("IMG_001.jpg", sticker = true))
        assertEquals("a.b_cutout.png", CutoutSupport.savedName("a.b.heic", sticker = false))
        assertEquals("cutout.png", CutoutSupport.savedName("", sticker = false))
        assertEquals("noext_cutout.png", CutoutSupport.savedName("noext", sticker = false))
    }

    @Test
    fun theShareCopyNameHasNoPathCharacters() {
        assertEquals("a_b_cutout.png", CutoutSupport.savedName("a/b.jpg", sticker = false))
        assertEquals("a_b_cutout.png", CutoutSupport.savedName("a\\b.jpg", sticker = false))
    }
}
