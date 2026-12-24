package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.ui.components.dot.DotFont
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DESIGN-DOT 4, `DotHeader`: what a DOT header shows and what it says. */
class DotHeaderTextTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ms(2026, 12, 24)
    private val text = SectionText(Locale.ENGLISH, zone, now)

    private fun ms(y: Int, mo: Int, d: Int) = LocalDateTime.of(y, mo, d, 12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun item(id: Long, takenMs: Long) = MediaItem(
        id = id, isVideo = false, mime = "image/jpeg", name = "$id.jpg", takenMs = takenMs,
        dateSource = if (takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = 1, width = 1, height = 1,
        durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = false,
    )

    private fun headers(g: Granularity, vararg taken: Long, locale: Locale = Locale.ENGLISH): List<Row.Header> = Grouping
        .rows(taken.mapIndexed { i, t -> item(i + 1L, t) }, g, zone, locale, now)
        .filterIsInstance<Row.Header>()

    @Test
    fun daysShowTheDotDateAndTheWeekdayOrTodayWithTheCount() {
        val taken = LongArray(14) { ms(2026, 12, 24) } + LongArray(31) { ms(2026, 12, 23) } + longArrayOf(ms(2025, 3, 2))
        val (today, wed, old) = headers(Granularity.DAY, *taken).map { text.header(it, HeaderStyle.DOT) }
        assertEquals("24 DEC", today.title)
        assertEquals("TODAY / 14", today.subtitle)
        assertTrue(today.now)
        assertEquals("Today, Thursday, 24 December 2026, 14 items", today.spoken)
        assertEquals("23 DEC", wed.title)
        assertEquals("WED / 31", wed.subtitle)
        assertFalse(wed.now)
        assertEquals("Wednesday, 23 December 2026, 31 items", wed.spoken)
        assertEquals("2 MAR 25", old.title)
        assertEquals("Sunday, 2 March 2025, 1 item", old.spoken)
        // Every title can be drawn in dots.
        for (h in listOf(today, wed, old)) assertTrue(h.title, DotFont.supports(h.title))
    }

    @Test
    fun monthsAndYearsAndUnknownDates() {
        val month = text.header(headers(Granularity.MONTH, ms(2026, 12, 20), ms(2026, 12, 2)).single(), HeaderStyle.DOT)
        assertEquals("DEC 2026", month.title)
        assertEquals("2", month.subtitle)
        assertEquals("December 2026, 2 items", month.spoken)
        assertFalse(month.now)
        val year = text.header(headers(Granularity.YEAR, ms(2026, 1, 2)).single(), HeaderStyle.DOT)
        assertEquals("2026", year.title)
        assertEquals("2026, 1 item", year.spoken)
        val unknown = text.header(headers(Granularity.DAY, 0L).single(), HeaderStyle.DOT)
        assertEquals(Grouping.UNKNOWN_LABEL.uppercase(), unknown.title)
        assertEquals("1", unknown.subtitle)
    }

    @Test
    fun otherStylesSayNothingExtra() {
        val h = headers(Granularity.DAY, ms(2026, 12, 24)).single()
        val standard = text.header(h, HeaderStyle.STANDARD)
        assertNull(standard.spoken)
        assertFalse(standard.now)
    }

    @Test
    fun aMonthNameOutsideTheSheetIsLeftForTheTextFallback() {
        val fr = SectionText(Locale.FRENCH, zone, now)
        val title = fr.header(headers(Granularity.DAY, ms(2026, 2, 3), locale = Locale.FRENCH).single(), HeaderStyle.DOT).title
        assertEquals("3 FÉVR", title)
        assertFalse(DotFont.supports(title))
    }
}
