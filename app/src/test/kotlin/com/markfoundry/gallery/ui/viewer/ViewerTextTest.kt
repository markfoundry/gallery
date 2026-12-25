package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.domain.PhotoDetails
import com.markfoundry.gallery.ui.components.dot.DotFont
import com.markfoundry.gallery.ui.components.dot.DotType
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerTextTest {
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val locale = Locale.UK
    private val shot = ZonedDateTime.of(2026, 12, 24, 18, 42, 10, 0, kolkata).toInstant().toEpochMilli()
    private val sameYear = ZonedDateTime.of(2026, 12, 25, 9, 0, 0, 0, kolkata).toInstant().toEpochMilli()
    private val nextYear = ZonedDateTime.of(2027, 3, 1, 9, 0, 0, 0, kolkata).toInstant().toEpochMilli()

    @Test
    fun titleDropsTheYearOnlyInTheCurrentYear() {
        assertEquals("24 Dec", ViewerText.titleDate(shot, DateSource.TAKEN, kolkata, locale, sameYear))
        assertEquals("24 Dec 2026", ViewerText.titleDate(shot, DateSource.TAKEN, kolkata, locale, nextYear))
        assertEquals("Date unknown", ViewerText.titleDate(0, DateSource.UNKNOWN, kolkata, locale, sameYear))
    }

    @Test
    fun secondLineIsTheTimeAndThePlaceWhenKnown() {
        assertEquals("18:42", ViewerText.titleTime(shot, DateSource.TAKEN, kolkata, locale, is24Hour = true))
        assertEquals("18:42, Coorg", ViewerText.titleTime(shot, DateSource.TAKEN, kolkata, locale, true, place = "Coorg"))
        assertEquals("6:42 pm", ViewerText.titleTime(shot, DateSource.TAKEN, kolkata, locale, is24Hour = false).lowercase(Locale.UK))
        assertEquals("", ViewerText.titleTime(0, DateSource.UNKNOWN, kolkata, locale, true))
    }

    @Test
    fun infoSheetDateLines() {
        assertEquals("Thursday, 24 December 2026", ViewerText.longDate(shot, kolkata, locale))
        assertEquals("18:42, GMT+5:30", ViewerText.timeAndZone(shot, kolkata, locale, true))
        assertNull(ViewerText.longDate(0, kolkata, locale))
        val utc = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneId.of("UTC"))
        assertEquals("GMT", ViewerText.gmt(utc))
        assertEquals("GMT-8", ViewerText.gmt(utc.withZoneSameInstant(ZoneId.of("America/Los_Angeles"))))
        assertEquals("GMT+5:45", ViewerText.gmt(utc.withZoneSameInstant(ZoneId.of("Asia/Kathmandu"))))
    }

    @Test
    fun infoSheetDateLinesInTheDotStyle() {
        // DESIGN-DOT 5: the date in dot type (on the dot sheet, short enough), the rest in mono capitals.
        val date = ViewerText.dotDate(shot, kolkata, locale)!!
        assertEquals("24 DEC 2026", date)
        assertTrue(DotFont.supports(date) && date.length <= DotType.MAX_CHARS)
        assertEquals("THU / 18:42 / GMT+5:30", ViewerText.dotTime(shot, kolkata, locale, true))
        assertNull(ViewerText.dotDate(0, kolkata, locale))
        assertNull(ViewerText.dotTime(0, kolkata, locale, true))
        // A month name the sheet does not have stays as written; DotText then draws it in mono instead of dots.
        assertFalse(DotFont.supports(ViewerText.dotDate(shot, kolkata, Locale.forLanguageTag("hi-IN"))!!))
    }

    @Test
    fun theDateFallbackIsHonest() {
        assertNull(ViewerText.dateFallback(DateSource.TAKEN))
        assertEquals("Date from file name", ViewerText.dateFallback(DateSource.FILENAME))
        assertEquals("Date from last change", ViewerText.dateFallback(DateSource.MODIFIED))
    }

    @Test
    fun fileLineHasMegapixelsDimensionsSizeAndFormat() {
        assertEquals("12.5 MP, 4080 x 3060, 3.4 MB, JPEG", ViewerText.fileLine(4080, 3060, 3_400_000, "image/jpeg", isVideo = false))
        assertEquals("1920 x 1080, 42 MB, MP4", ViewerText.fileLine(1920, 1080, 42_000_000, "video/mp4", isVideo = true))
        assertEquals("", ViewerText.fileLine(0, 0, 0, "", isVideo = false))
    }

    @Test
    fun cameraLineFollowsTheDesignOrder() {
        val d = PhotoDetails(aperture = "f/1.8", exposure = "1/120 s", iso = "ISO 50", focalLength = "24 mm")
        assertEquals("f/1.8, 1/120 s, 24 mm, ISO 50", ViewerText.cameraLine(d))
        assertNull(ViewerText.cameraLine(PhotoDetails(camera = "Galaxy S24")))
    }

    @Test
    fun smallFormats() {
        assertEquals("12.4244, 75.7382", ViewerText.coordinates(12.42441, 75.73819))
        assertEquals("H.264", ViewerText.codec("video/avc"))
        assertEquals("HEVC (H.265)", ViewerText.codec("video/hevc"))
        assertNull(ViewerText.codec(null))
        assertEquals("0:42, 30 fps", ViewerText.videoLine("0:42", 30f))
        assertEquals("0:42, 29.97 fps", ViewerText.videoLine("0:42", 29.97f))
        assertEquals("0:42", ViewerText.videoLine("0:42", null))
        assertEquals("Seek, 12 seconds of 42 seconds", ViewerText.seekDescription(12_400, 42_000))
        assertEquals("1x", ViewerText.speed(1f))
        assertEquals("0.5x", ViewerText.speed(0.5f))
        assertEquals("1.5x", ViewerText.speed(1.5f))
    }

    @Test
    fun daysLeftInTheTrash() {
        val now = 1_000_000_000_000L
        assertEquals("1 day left", ViewerText.daysLeft(now / 1000 + 3600, now))
        assertEquals("12 days left", ViewerText.daysLeft(now / 1000 + 12 * 86_400 - 60, now))
        assertEquals("Deletes soon", ViewerText.daysLeft(now / 1000 - 1, now))
    }

    @Test
    fun imageIsAnnouncedWithItsDate() {
        assertEquals("Photo, 24 December 2026, 18:42", ViewerText.imageDescription(false, shot, DateSource.TAKEN, kolkata, locale, true))
        assertEquals("Video", ViewerText.imageDescription(true, 0, DateSource.UNKNOWN, kolkata, locale, true))
    }
}
