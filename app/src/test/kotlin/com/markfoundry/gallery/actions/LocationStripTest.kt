package com.markfoundry.gallery.actions

import com.markfoundry.gallery.actions.MetadataFixtures.ISO6709
import com.markfoundry.gallery.actions.MetadataFixtures.LAT
import com.markfoundry.gallery.actions.MetadataFixtures.LON
import com.markfoundry.gallery.actions.MetadataFixtures.SCAN
import com.markfoundry.gallery.actions.MetadataFixtures.XMP_PLAIN
import com.markfoundry.gallery.actions.MetadataFixtures.XMP_WITH_GPS
import com.markfoundry.gallery.actions.MetadataFixtures.apply
import com.markfoundry.gallery.actions.MetadataFixtures.contains
import com.markfoundry.gallery.actions.MetadataFixtures.rationalBytes
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P1 #5: "Remove location when sharing" must strip every still format the app can, not only JPEG EXIF. */
class LocationStripTest {
    private fun plan(bytes: ByteArray) = LocationStrip.plan(ArraySource(bytes))

    /** Strips [bytes], checks the result is clean, the same length, and has none of the location bytes. */
    private fun stripped(bytes: ByteArray, little: Boolean = false): ByteArray {
        val p = plan(bytes)
        assertTrue("expected Strip, got $p", p is StripPlan.Strip)
        val out = apply(bytes, p)
        assertEquals(bytes.size, out.size)
        assertEquals(StripPlan.Clean, plan(out))
        assertFalse("latitude still there", out.contains(rationalBytes(LAT, little)))
        assertFalse("longitude still there", out.contains(rationalBytes(LON, little)))
        val text = String(out, Charsets.ISO_8859_1)
        for (gone in listOf("GPSLatitude", "GPSLongitude", "GPSAltitude", "GPSVersionID", "San Francisco", "United States", ISO6709, "37.7749")) {
            assertFalse("$gone still there", text.contains(gone))
        }
        return out
    }

    private fun assertPixelsUntouched(before: ByteArray, after: ByteArray) {
        val at = String(before, Charsets.ISO_8859_1).indexOf(String(SCAN, Charsets.ISO_8859_1))
        assertTrue(at > 0)
        assertTrue(after.copyOfRange(at, before.size).contentEquals(before.copyOfRange(at, before.size)))
    }

    @Test
    fun jpegLosesExifGpsAndXmpLocationButKeepsOrientationDateAndPixels() {
        for (little in listOf(false, true)) {
            val before = MetadataFixtures.jpeg(exif = MetadataFixtures.tiff(little, orientation = 6))
            val after = stripped(before, little)
            assertPixelsUntouched(before, after)
            val text = String(after, Charsets.ISO_8859_1)
            assertTrue(text.contains("xmp:CreateDate=\"2026-12-24T10:00:00\""))
            assertTrue(text.contains("<x:xmpmeta") && text.contains("</x:xmpmeta>"))
            assertEquals(6, JpegOrientation.find(ArraySource(after))?.value)
        }
    }

    @Test
    fun jpegExtendedXmpIsScrubbedAcrossItsParts() {
        // The latitude attribute is split across the two extended parts.
        val ext = """<x:xmpmeta><rdf:Description exif:GPSLatitude="37,46.494N" exif:GPSLongitude="122,25.164W" xmp:Label="ok"/></x:xmpmeta>"""
        val cut = ext.indexOf("46.494")
        val before = MetadataFixtures.jpeg(xmp = XMP_PLAIN, extended = listOf(ext.substring(0, cut), ext.substring(cut)))
        val after = stripped(before)
        assertTrue(String(after, Charsets.ISO_8859_1).contains("xmp:Label=\"ok\""))
    }

    @Test
    fun aJpegWithoutLocationIsCleanAndNeedsNoCopy() {
        assertEquals(StripPlan.Clean, plan(MetadataFixtures.jpeg(exif = MetadataFixtures.tiff(little = false, gps = false), xmp = XMP_PLAIN)))
        assertEquals(StripPlan.Clean, plan(MetadataFixtures.jpeg(exif = null, xmp = null)))
    }

    @Test
    fun motionPhotoVideoLosesItsLocationToo() {
        val before = MetadataFixtures.motionPhoto()
        val after = stripped(before)
        assertTrue(String(after, Charsets.ISO_8859_1).contains("Google"))
    }

    @Test
    fun pngLosesExifAndXmpLocationWithValidCrcs() {
        val before = MetadataFixtures.png()
        assertTrue(MetadataFixtures.pngCrcsValid(before))
        val after = stripped(before)
        assertTrue(MetadataFixtures.pngCrcsValid(after))
    }

    @Test
    fun aCompressedPngXmpWithLocationBecomesAChunkReadersSkip() {
        val before = MetadataFixtures.png(exif = null, compressedXmp = true)
        val p = plan(before)
        assertTrue(p is StripPlan.Strip)
        val after = apply(before, p)
        assertTrue(MetadataFixtures.pngCrcsValid(after))
        assertTrue(String(after, Charsets.ISO_8859_1).contains("nuLl"))
        assertEquals(StripPlan.Clean, plan(after))
        // Without a location the compressed packet is left alone.
        assertEquals(StripPlan.Clean, plan(MetadataFixtures.png(exif = null, xmp = XMP_PLAIN, compressedXmp = true)))
    }

    @Test
    fun webpLosesExifAndXmpLocation() {
        val before = MetadataFixtures.webp()
        val after = stripped(before, little = true)
        assertTrue(after.contains(SCAN))
    }

    @Test
    fun heicLosesTheExifItemGpsAndTheXmpItemLocation() {
        val before = MetadataFixtures.heic()
        val after = stripped(before)
        assertTrue(after.contains(SCAN))
    }

    @Test
    fun tiffAndDngFilesLoseTheirGpsIfdAndXmpTag() {
        val before = MetadataFixtures.tiff(little = true, xmp = XMP_WITH_GPS)
        stripped(before, little = true)
    }

    @Test
    fun mp4LosesXyzAndQuickTimeLocationKeepingOtherMetadata() {
        val before = MetadataFixtures.mp4()
        val after = stripped(before)
        val text = String(after, Charsets.ISO_8859_1)
        assertFalse(text.contains("©xyz"))
        assertTrue(text.contains("Google"))
        assertTrue(text.contains("free"))
        assertTrue(after.contains(SCAN))
    }

    @Test
    fun gifXmpLocationCannotBeRemovedInPlaceSoItIsReportedNotHidden() {
        assertTrue(plan(MetadataFixtures.gif(XMP_WITH_GPS)) is StripPlan.Unsupported)
        assertEquals(StripPlan.Clean, plan(MetadataFixtures.gif(XMP_PLAIN)))
        assertEquals(StripPlan.Clean, plan(MetadataFixtures.gif(null)))
    }

    @Test
    fun unknownAndDamagedFilesAreUnsupportedNeverACrash() {
        assertTrue(plan("just some text file".toByteArray()) is StripPlan.Unsupported)
        val jpeg = MetadataFixtures.jpeg()
        // Cut short anywhere in the header, or with random bytes after the markers: an answer, not an exception.
        for (cut in listOf(3, 10, 40, 120, 400)) assertTrue("cut $cut", plan(jpeg.copyOf(cut)) is StripPlan.Unsupported)
        val random = Random(7)
        for (seed in 0 until 200) {
            val base = listOf(MetadataFixtures.jpeg(), MetadataFixtures.png(), MetadataFixtures.heic(), MetadataFixtures.mp4(), MetadataFixtures.webp())[seed % 5]
            val bad = base.copyOf()
            repeat(4) { bad[random.nextInt(8, bad.size)] = random.nextInt().toByte() }
            plan(bad)
        }
    }

    @Test
    fun xmpScrubKeepsTheXmlShapeAndOnlyBlanksLocation() {
        val ranges = LocationStrip.Xmp.locationRanges(XMP_WITH_GPS)
        val chars = XMP_WITH_GPS.toCharArray()
        for (r in ranges) for (i in r) chars[i] = ' '
        val out = String(chars)
        assertEquals(XMP_WITH_GPS.length, out.length)
        assertFalse(LocationStrip.Xmp.hasLocation(out))
        for (kept in listOf("<rdf:Description", "xmp:CreateDate=\"2026-12-24T10:00:00\"", "</rdf:Description>", "</x:xmpmeta>")) assertTrue(kept, out.contains(kept))
        assertFalse(LocationStrip.Xmp.hasLocation(XMP_PLAIN))
        assertTrue(LocationStrip.Xmp.hasLocation("""<a drone-dji:GpsLatitude="1"/>"""))
    }
}
