package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFormatTest {
    @Test
    fun fileSizeUsesDecimalUnitsAndRollsOver() {
        assertEquals("0 B", MediaFormat.fileSize(0))
        assertEquals("999 B", MediaFormat.fileSize(999))
        assertEquals("1.0 KB", MediaFormat.fileSize(1000))
        assertEquals("980 KB", MediaFormat.fileSize(980_000))
        assertEquals("2.4 MB", MediaFormat.fileSize(2_400_000))
        assertEquals("24 MB", MediaFormat.fileSize(24_000_000))
        // Would round to "1000 KB": shown in the next unit instead.
        assertEquals("1.0 MB", MediaFormat.fileSize(999_700))
        assertEquals("1.2 GB", MediaFormat.fileSize(1_200_000_000))
        assertEquals("0 B", MediaFormat.fileSize(-5))
    }

    @Test
    fun megapixelsAndResolution() {
        assertEquals("12.0 MP", MediaFormat.megapixels(4000, 3000))
        assertEquals("12.2 MP", MediaFormat.megapixels(4032, 3024))
        assertEquals("49.9 MP", MediaFormat.megapixels(8160, 6120))
        assertNull(MediaFormat.megapixels(0, 3000))
        assertEquals("4032 × 3024", MediaFormat.resolution(4032, 3024))
        assertNull(MediaFormat.resolution(4032, 0))
    }

    @Test
    fun exposureAsFractionOrSeconds() {
        assertEquals("1/125 s", MediaFormat.exposure(0.008))
        assertEquals("1/30 s", MediaFormat.exposure(0.0333))
        assertEquals("1/2 s", MediaFormat.exposure(0.5))
        assertEquals("1/8000 s", MediaFormat.exposure(1.0 / 8000))
        assertEquals("2.5 s", MediaFormat.exposure(2.5))
        assertEquals("1 s", MediaFormat.exposure(1.0))
        // Not close to any 1/n: printed as a decimal.
        assertEquals("0.4 s", MediaFormat.exposure(0.4))
        assertNull(MediaFormat.exposure(0.0))
    }

    @Test
    fun apertureFocalIsoFlash() {
        assertEquals("f/1.8", MediaFormat.aperture(1.8))
        assertEquals("f/2", MediaFormat.aperture(2.0))
        assertEquals("f/16", MediaFormat.aperture(16.0))
        assertEquals("f/1.7", MediaFormat.aperture(1.69))
        assertEquals(2.0, MediaFormat.apertureFromApex(2.0), 1e-9)
        assertEquals("24 mm", MediaFormat.focalLength(24.0))
        assertEquals("4.3 mm", MediaFormat.focalLength(4.25))
        assertNull(MediaFormat.focalLength(0.0))
        assertEquals("ISO 100", MediaFormat.iso(100))
        assertNull(MediaFormat.iso(0))
        assertEquals("Flash fired", MediaFormat.flash(0x19))
        assertEquals("No flash", MediaFormat.flash(0x10))
        assertNull(MediaFormat.flash(0x20))
        assertNull(MediaFormat.flash(null))
    }

    @Test
    fun cameraNameDoesNotRepeatTheMaker() {
        assertEquals("Google Pixel 8", MediaFormat.camera("Google", "Pixel 8"))
        assertEquals("Canon EOS R5", MediaFormat.camera("Canon", "Canon EOS R5"))
        assertEquals("samsung", MediaFormat.camera(" samsung ", ""))
        assertEquals("SM-S921B", MediaFormat.camera(null, "SM-S921B"))
        assertNull(MediaFormat.camera("", null))
    }

    @Test
    fun numbersFromExifStrings() {
        assertEquals(0.008, MediaFormat.number("1/125")!!, 1e-9)
        assertEquals(0.008, MediaFormat.number("0.008")!!, 1e-9)
        assertEquals(4.5, MediaFormat.number("4500/1000")!!, 1e-9)
        assertNull(MediaFormat.number("1/0"))
        assertNull(MediaFormat.number("abc"))
        assertNull(MediaFormat.number(""))
        assertNull(MediaFormat.number(null))
    }

    @Test
    fun gpsFromDegreesMinutesSeconds() {
        val lat = MediaFormat.gpsDegrees("37/1,25/1,1920/100", "N")!!
        assertEquals(37.0 + 25 / 60.0 + 19.2 / 3600, lat, 1e-9)
        val lon = MediaFormat.gpsDegrees("122/1,5/1,0/1", "W")!!
        assertEquals(-(122.0 + 5 / 60.0), lon, 1e-9)
        assertEquals(-33.5, MediaFormat.gpsDegrees("33/1,30/1,0/1", "S")!!, 1e-9)
        assertNull(MediaFormat.gpsDegrees("x,y,z", "N"))
        assertNull(MediaFormat.gpsDegrees(null, "N"))
    }

    @Test
    fun videoLocationIso6709() {
        assertEquals(37.4219 to -122.084, MediaFormat.iso6709("+37.4219-122.0840/"))
        assertEquals(-33.86 to 151.21, MediaFormat.iso6709("-33.8600+151.2100+012.300/"))
        assertNull(MediaFormat.iso6709("+00.0000+000.0000/"))
        assertNull(MediaFormat.iso6709("garbage"))
        assertNull(MediaFormat.iso6709(null))
    }

    @Test
    fun coordinatesAndMapsLink() {
        assertEquals("37.42199° N, 122.08405° W", MediaFormat.coordinates(37.42199, -122.08405))
        assertEquals("33.86000° S, 151.21000° E", MediaFormat.coordinates(-33.86, 151.21))
        assertEquals("geo:37.421990,-122.084050?q=37.421990,-122.084050", MediaFormat.geoUri(37.42199, -122.08405))
        assertTrue(MediaFormat.validLocation(1.0, 2.0))
        assertFalse(MediaFormat.validLocation(0.0, 0.0))
        assertFalse(MediaFormat.validLocation(91.0, 2.0))
    }

    @Test
    fun trashCountdownRoundsUp() {
        val now = 1_000_000_000_000L
        val day = 86_400L
        assertEquals("Deletes in 30 days", MediaFormat.deletesIn(now / 1000 + 30 * day, now))
        assertEquals("Deletes in 30 days", MediaFormat.deletesIn(now / 1000 + 29 * day + 1, now))
        assertEquals("Deletes in 1 day", MediaFormat.deletesIn(now / 1000 + 3600, now))
        assertEquals("Deletes in 2 days", MediaFormat.deletesIn(now / 1000 + day + 1, now))
        assertEquals("Deletes soon", MediaFormat.deletesIn(now / 1000, now))
        assertEquals("Deletes soon", MediaFormat.deletesIn(now / 1000 - 10, now))
    }

    @Test
    fun titleShowsEstimatedForGuessedDates() {
        val zone = ZoneId.of("Asia/Kolkata")
        val ms = LocalDateTime.of(2026, 12, 24, 14, 5).atZone(zone).toInstant().toEpochMilli()
        assertEquals("24 Dec 2026, 14:05", MediaFormat.title(ms, DateSource.TAKEN, zone, Locale.UK, is24Hour = true))
        assertEquals("24 dec 2026, 2:05 pm", MediaFormat.title(ms, DateSource.TAKEN, zone, Locale.UK, is24Hour = false).lowercase(Locale.UK))
        assertEquals("24 Dec 2026, 14:05 · estimated", MediaFormat.title(ms, DateSource.FILENAME, zone, Locale.UK, is24Hour = true))
        assertEquals("24 Dec 2026, 14:05 · estimated", MediaFormat.title(ms, DateSource.MODIFIED, zone, Locale.UK, is24Hour = true))
        assertEquals("24 Dec 2026, 14:05", MediaFormat.title(ms, DateSource.SET, zone, Locale.UK, is24Hour = true))
        assertEquals("shifted from an estimate", "24 Dec 2026, 14:05 · estimated", MediaFormat.title(ms, DateSource.SET_ESTIMATE, zone, Locale.UK, is24Hour = true))
        assertEquals("Date unknown", MediaFormat.title(0, DateSource.UNKNOWN, zone, Locale.UK, is24Hour = true))
        assertEquals("Thursday, 24 December 2026 · 14:05", MediaFormat.longDate(ms, zone, Locale.UK, is24Hour = true))
        assertNull(MediaFormat.longDate(0, zone, Locale.UK, is24Hour = true))
    }

    @Test
    fun typeFromMime() {
        assertEquals("JPEG image", MediaFormat.type("image/jpeg", isVideo = false))
        // formats: HEIF is named as such (it was "HEIC" before), and RAW types by their camera format.
        assertEquals("HEIF image", MediaFormat.type("image/heif", isVideo = false))
        assertEquals("HEIC image", MediaFormat.type("image/heic", isVideo = false))
        assertEquals("DNG image", MediaFormat.type("image/x-adobe-dng", isVideo = false))
        assertEquals("MKV video", MediaFormat.type("video/x-matroska", isVideo = true))
        assertEquals("PNG image", MediaFormat.type("image/png", isVideo = false))
        assertEquals("MP4 video", MediaFormat.type("video/mp4", isVideo = true))
        assertEquals("MOV video", MediaFormat.type("video/quicktime", isVideo = true))
        assertEquals("Video", MediaFormat.type("", isVideo = true))
    }
}
