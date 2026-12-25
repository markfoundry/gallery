package com.markfoundry.gallery.edit

import java.io.ByteArrayOutputStream
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveRulesTest {
    @Test
    fun copyNamesCountUpAndNeverCollide() {
        assertEquals("IMG_1_edit.jpg", SaveRules.copyName("IMG_1.jpg", emptyList()))
        assertEquals("IMG_1_edit2.jpg", SaveRules.copyName("IMG_1.jpg", listOf("IMG_1_edit.jpg")))
        assertEquals("IMG_1_edit3.jpg", SaveRules.copyName("IMG_1.jpg", listOf("img_1_EDIT.jpg", "IMG_1_edit2.jpg")))
    }

    @Test
    fun editingACopyContinuesItsNumber() {
        assertEquals("IMG_1_edit2.jpg", SaveRules.copyName("IMG_1_edit.jpg", listOf("IMG_1_edit.jpg")))
        assertEquals("IMG_1_edit.jpg", SaveRules.copyName("IMG_1_edit4.jpg", emptyList()))
    }

    @Test
    fun anyFormatBecomesJpgAndOddNamesStillWork() {
        assertEquals("PXL_2026_edit.jpg", SaveRules.copyName("PXL_2026.heic", emptyList()))
        assertEquals("shot.v2_edit.jpg", SaveRules.copyName("shot.v2.png", emptyList()))
        assertEquals("noext_edit.jpg", SaveRules.copyName("noext", emptyList()))
        assertEquals(".hidden_edit.jpg", SaveRules.copyName(".hidden", emptyList()))
        assertEquals("photo_edit.jpg", SaveRules.copyName("_edit.jpg", emptyList()))
    }

    @Test
    fun copiesStayInTheOriginalsFolderWhenImagesMayLiveThere() {
        assertEquals("DCIM/Camera/", SaveRules.targetFolder("DCIM/Camera/"))
        assertEquals("Pictures/Screenshots/", SaveRules.targetFolder("Pictures/Screenshots"))
        assertEquals("dcim/x/", SaveRules.targetFolder("/dcim/x/"))
        assertEquals(SaveRules.FALLBACK_FOLDER, SaveRules.targetFolder("Download/"))
        assertEquals(SaveRules.FALLBACK_FOLDER, SaveRules.targetFolder("Android/media/com.whatsapp/WhatsApp/Media/"))
        assertEquals(SaveRules.FALLBACK_FOLDER, SaveRules.targetFolder(""))
    }

    private val edited = EditState().apply(EditOp.Rotate(1))

    @Test
    fun notesSayWhatIsTrueAboutTheCopy() {
        val none = MediaFeatures()
        assertEquals(emptyList<SaveNote>(), SaveRules.notes("image/jpeg", none, edited, hasAlpha = false, canReadLocation = true))
        assertEquals(listOf(SaveNote.SAVED_AS_JPEG), SaveRules.notes("image/heic", none, edited, false, true))
        assertEquals(listOf(SaveNote.SAVED_AS_JPEG, SaveNote.TRANSPARENCY_FLATTENED), SaveRules.notes("image/png", none, edited, true, true))
        assertEquals(listOf(SaveNote.SAVED_AS_JPEG, SaveNote.FIRST_FRAME_ONLY), SaveRules.notes("image/gif", none, edited, false, true))
        assertEquals(listOf(SaveNote.LOCATION_NOT_READABLE), SaveRules.notes("image/jpeg", none, edited, false, false))
    }

    @Test
    fun hdrAndMotionWarningsNeedAnEdit() {
        val both = MediaFeatures(ultraHdr = true, motionPhoto = true)
        assertEquals(listOf(SaveNote.HDR_DROPPED, SaveNote.MOTION_DROPPED), SaveRules.notes("image/jpeg", both, edited, false, true))
        assertEquals(emptyList<SaveNote>(), SaveRules.notes("image/jpeg", both, EditState(), false, true))
    }

    private val tags = mapOf(
        "DateTimeOriginal" to "2026:08:11 19:02:10", "OffsetTimeOriginal" to "+05:30", "Make" to "Google",
        "GPSLatitude" to "12/1,58/1,0/1", "GPSLatitudeRef" to "N", "Orientation" to "6", "MakerNote" to "xx",
    )

    @Test
    fun exifKeepsDateAndGpsAndResetsOrientation() {
        val p = ExifCarry.plan(tags, stripLocation = false, takenMs = 0, zone = ZoneId.of("UTC"), width = 300, height = 400)
        assertEquals("2026:08:11 19:02:10", p["DateTimeOriginal"])
        assertEquals("+05:30", p["OffsetTimeOriginal"])
        assertEquals("12/1,58/1,0/1", p["GPSLatitude"])
        assertEquals("1", p["Orientation"])
        assertEquals("300", p["PixelXDimension"])
        assertEquals("400", p["PixelYDimension"])
        assertFalse("MakerNote" in p)
    }

    @Test
    fun exifCanStripLocation() {
        val p = ExifCarry.plan(tags, stripLocation = true, takenMs = 0, zone = ZoneId.of("UTC"), width = 1, height = 1)
        assertTrue(p.keys.none { it.startsWith("GPS") })
        assertEquals("Google", p["Make"])
    }

    @Test
    fun aMissingCaptureTimeComesFromTheLibraryDate() {
        val p = ExifCarry.plan(emptyMap(), false, takenMs = 1_786_458_000_000L, zone = ZoneId.of("Asia/Kolkata"), width = 1, height = 1)
        assertEquals("2026:08:11 19:50:00", p["DateTimeOriginal"])
        assertEquals("+05:30", p["OffsetTimeOriginal"])
        assertFalse("DateTimeOriginal" in ExifCarry.plan(emptyMap(), false, 0, ZoneId.of("UTC"), 1, 1))
    }

    @Test
    fun aDateSetInPhotosNeverMakesUpAnOffsetForTheCamerasOwnDate() {
        // The original says 19:02:10 with no offset; the user set the photo to 3 hours earlier in Photos. The copy keeps
        // the camera's DateTimeOriginal, placed in the zone, not shifted by the set date (review 1225b, P2 4).
        val set = java.time.Instant.parse("2026-08-11T16:02:10Z").toEpochMilli()
        val source = mapOf("DateTimeOriginal" to "2026:08:11 19:02:10")
        val p = ExifCarry.plan(source, false, takenMs = set, zone = ZoneId.of("UTC"), width = 1, height = 1, offsetFromMs = 0)
        assertEquals("2026:08:11 19:02:10", p["DateTimeOriginal"])
        assertEquals("+00:00", p["OffsetTimeOriginal"])
    }

    @Test
    fun aDateWithoutOffsetGetsTheOneThatMatchesTheLibrary() {
        // 19:02:10 wall clock that the library shows as 13:32:10 UTC: the photo was taken at +05:30.
        val taken = java.time.Instant.parse("2026-08-11T13:32:10Z").toEpochMilli()
        val source = mapOf("DateTimeOriginal" to "2026:08:11 19:02:10")
        assertEquals("+05:30", ExifCarry.plan(source, false, taken, ZoneId.of("UTC"), 1, 1)["OffsetTimeOriginal"])
        // Unknown library time: the phone's zone at that date.
        assertEquals("+05:30", ExifCarry.plan(source, false, 0, ZoneId.of("Asia/Kolkata"), 1, 1)["OffsetTimeOriginal"])
        assertEquals("+00:00", ExifCarry.offsetFor("2026:08:11 19:02:10", 0, ZoneId.of("UTC")))
        assertEquals("-07:00", ExifCarry.offsetFor("2026:08:11 19:02:10", 0, ZoneId.of("America/Los_Angeles")))
    }

    @Test
    fun anExistingOffsetIsKeptAndBadDatesAreLeftAlone() {
        val p = ExifCarry.plan(mapOf("DateTimeOriginal" to "2026:08:11 19:02:10", "OffsetTimeOriginal" to "-03:00"), false, 0, ZoneId.of("UTC"), 1, 1)
        assertEquals("-03:00", p["OffsetTimeOriginal"])
        assertEquals(null, ExifCarry.offsetFor("not a date", 0, ZoneId.of("UTC")))
        assertFalse("OffsetTimeOriginal" in ExifCarry.plan(mapOf("DateTimeOriginal" to "0000:00:00 00:00:00"), false, 0, ZoneId.of("UTC"), 1, 1))
    }

    @Test
    fun everyReadTagIsWrittenUnderTheSameName() {
        // A tag read but never written would be silently lost.
        val all = ExifCarry.READ.associateWith { "1" }
        val p = ExifCarry.plan(all, false, 0, ZoneId.of("UTC"), 1, 1)
        assertTrue(p.keys.containsAll(ExifCarry.READ))
    }
}

/** Builds tiny JPEG-shaped byte arrays: SOI, segments, SOS, a few data bytes, EOI, optional trailer. */
internal object JpegFixture {
    fun build(xmp: String? = null, mpf: Boolean = false, trailer: String? = null, extraAppBefore: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (extraAppBefore) segment(out, 0xE0, "JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        if (xmp != null) segment(out, 0xE1, ("http://ns.adobe.com/xap/1.0/\u0000" + xmp).toByteArray(Charsets.ISO_8859_1))
        if (mpf) segment(out, 0xE2, "MPF\u0000II*\u0000".toByteArray(Charsets.ISO_8859_1))
        segment(out, 0xDA, ByteArray(10))
        out.write(byteArrayOf(0x12, 0x34, 0x56, 0xFF.toByte(), 0xD9.toByte()))
        if (trailer != null) out.write(trailer.toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    private fun segment(out: ByteArrayOutputStream, marker: Int, payload: ByteArray) {
        out.write(0xFF)
        out.write(marker)
        val len = payload.size + 2
        out.write(len shr 8)
        out.write(len and 0xFF)
        out.write(payload)
    }
}

class FeatureDetectorTest {
    private fun xmp(body: String) = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF><rdf:Description $body/></rdf:RDF></x:xmpmeta>"""

    @Test
    fun aPlainJpegHasNothingToLose() {
        assertEquals(MediaFeatures(), FeatureDetector.detect(JpegFixture.build()))
        assertEquals(MediaFeatures(), FeatureDetector.detect(JpegFixture.build(xmp = xmp("""xmp:CreatorTool="Camera""""))))
    }

    @Test
    fun ultraHdrIsFoundFromTheGainMapNamespace() {
        val f = FeatureDetector.detect(JpegFixture.build(xmp = xmp("""xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0""""), mpf = true))
        assertTrue(f.ultraHdr)
        assertFalse(f.motionPhoto)
    }

    @Test
    fun ultraHdrIsFoundFromAContainerItem() {
        val body = """<Container:Directory><rdf:Seq><rdf:li><Container:Item Item:Semantic="Primary"/></rdf:li><rdf:li><Container:Item Item:Semantic="GainMap" Item:Length="1234"/></rdf:li></rdf:Seq></Container:Directory>"""
        assertTrue(FeatureDetector.detect(JpegFixture.build(xmp = body)).ultraHdr)
    }

    @Test
    fun motionPhotoAttributeAndElementFormsAreFound() {
        assertTrue(FeatureDetector.detect(JpegFixture.build(xmp = xmp("""GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1""""))).motionPhoto)
        assertTrue(FeatureDetector.detect(JpegFixture.build(xmp = "<GCamera:MotionPhoto>1</GCamera:MotionPhoto>")).motionPhoto)
        assertTrue(FeatureDetector.detect(JpegFixture.build(xmp = xmp("""GCamera:MicroVideo="1" GCamera:MicroVideoOffset="3000""""))).motionPhoto)
        assertTrue(FeatureDetector.detect(JpegFixture.build(xmp = """<Container:Item Item:Semantic="MotionPhoto" Item:Mime="video/mp4"/>""")).motionPhoto)
    }

    @Test
    fun motionPhotoSwitchedOffIsNotMotion() {
        assertFalse(FeatureDetector.detect(JpegFixture.build(xmp = xmp("""GCamera:MotionPhoto="0""""))).motionPhoto)
    }

    @Test
    fun samsungMotionPhotoIsFoundFromTheTrailer() {
        val file = JpegFixture.build(trailer = "....video bytes....MotionPhoto_Data")
        assertTrue(FeatureDetector.detect(file.copyOfRange(0, 8), file.copyOfRange(file.size - 40, file.size)).motionPhoto)
    }

    @Test
    fun xmpAfterTheImageDataIsNotThePrimarysMetadata() {
        // A string in the compressed data must not count: only segments before SOS are read.
        val file = JpegFixture.build(trailer = "hdrgm:Version GCamera:MotionPhoto=\"1\"")
        assertEquals(MediaFeatures(), FeatureDetector.detect(file))
    }

    @Test
    fun garbageAndTruncatedFilesNeverCrash() {
        assertEquals(MediaFeatures(), FeatureDetector.detect(ByteArray(0)))
        assertEquals(MediaFeatures(), FeatureDetector.detect(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x7F)))
        val full = JpegFixture.build(xmp = xmp("""hdrgm:Version="1.0""""))
        for (cut in 3 until full.size step 7) FeatureDetector.detect(full.copyOfRange(0, cut))
        assertEquals(MediaFeatures(), FeatureDetector.detect(ByteArray(300) { (it * 37).toByte() }))
    }

    @Test
    fun otherFormatsAreSearchedAsRawBytes() {
        val heic = ("....ftypheic....mime application/rdf+xml " + """GCamera:MotionPhoto="1"""").toByteArray(Charsets.ISO_8859_1)
        assertTrue(FeatureDetector.detect(heic).motionPhoto)
    }
}
