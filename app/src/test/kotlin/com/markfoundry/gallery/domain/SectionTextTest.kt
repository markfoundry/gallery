package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.HeaderStyle
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class SectionTextTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = ms(2026, 12, 24)
    private val text = SectionText(Locale.ENGLISH, zone, now)

    private fun ms(y: Int, mo: Int, d: Int) = LocalDateTime.of(y, mo, d, 12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun item(id: Long, takenMs: Long) = MediaItem(
        id = id, isVideo = false, mime = "image/jpeg", name = "$id.jpg", takenMs = takenMs,
        dateSource = if (takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = 1, width = 1, height = 1,
        durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = false,
    )

    private fun headers(g: Granularity, vararg taken: Long): List<Row.Header> = Grouping
        .rows(taken.mapIndexed { i, t -> item(i + 1L, t) }, g, zone, Locale.ENGLISH, now)
        .filterIsInstance<Row.Header>()

    @Test
    fun headersCarryTheirFirstDayAndGranularity() {
        val (dec, jan) = headers(Granularity.MONTH, ms(2026, 12, 20), ms(2026, 12, 2), ms(2025, 1, 5))
        assertEquals(LocalDate.of(2026, 12, 20).toEpochDay(), dec.day)
        assertEquals(Granularity.MONTH, dec.granularity)
        assertEquals(2, dec.count)
        assertEquals(LocalDate.of(2025, 1, 5).toEpochDay(), jan.day)
        assertEquals(Row.UNKNOWN_DAY, headers(Granularity.DAY, 0L).single().day)
    }

    @Test
    fun standardAddsTheDateOnlyUnderTodayAndYesterday() {
        val (today, yesterday, older) = headers(Granularity.DAY, ms(2026, 12, 24), ms(2026, 12, 23), ms(2026, 12, 20))
        assertEquals(HeaderText("Today", "Thu, 24 Dec"), text.header(today, HeaderStyle.STANDARD))
        assertEquals(HeaderText("Yesterday", "Wed, 23 Dec"), text.header(yesterday, HeaderStyle.STANDARD))
        assertEquals(HeaderText("Sun, 20 Dec", null), text.header(older, HeaderStyle.STANDARD))
    }

    @Test
    fun compactSpellsOutTheDateWithTheCount() {
        val day = headers(Granularity.DAY, ms(2026, 12, 24), ms(2026, 12, 24)).single()
        assertEquals(HeaderText("24 Dec 2026", "2"), text.header(day, HeaderStyle.COMPACT))
        val month = headers(Granularity.MONTH, ms(2026, 12, 1)).single()
        assertEquals(HeaderText("December 2026", "1"), text.header(month, HeaderStyle.COMPACT))
        val year = headers(Granularity.YEAR, ms(2025, 3, 1)).single()
        assertEquals(HeaderText("2025", "1"), text.header(year, HeaderStyle.COMPACT))
    }

    @Test
    fun largeNamesTheMonthAndSummarisesTheSection() {
        val (dec, jan) = headers(Granularity.MONTH, ms(2026, 12, 20), ms(2026, 12, 2), ms(2025, 1, 5))
        assertEquals(HeaderText("December", "1 photo, 1 video"), text.header(dec, HeaderStyle.LARGE, videos = 1))
        assertEquals(HeaderText("January 2025", "1 photo"), text.header(jan, HeaderStyle.LARGE))
        val today = headers(Granularity.DAY, ms(2026, 12, 24)).single()
        assertEquals("Today", text.header(today, HeaderStyle.LARGE).title)
    }

    @Test
    fun overlineIsTheStandardTitleInCapitals() {
        val today = headers(Granularity.DAY, ms(2026, 12, 24)).single()
        assertEquals(HeaderText("TODAY", null), text.header(today, HeaderStyle.OVERLINE))
    }

    @Test
    fun theUndatedSectionKeepsItsLabelInEveryStyle() {
        val unknown = headers(Granularity.DAY, 0L, 0L).single()
        assertEquals(HeaderText(Grouping.UNKNOWN_LABEL, null), text.header(unknown, HeaderStyle.STANDARD))
        assertEquals(HeaderText(Grouping.UNKNOWN_LABEL, "2"), text.header(unknown, HeaderStyle.COMPACT))
        assertEquals(HeaderText(Grouping.UNKNOWN_LABEL, "2 photos"), text.header(unknown, HeaderStyle.LARGE))
        assertEquals(Grouping.UNKNOWN_LABEL.uppercase(Locale.ENGLISH), text.header(unknown, HeaderStyle.OVERLINE).title)
    }

    @Test
    fun leadPhotoDateAndSummary() {
        assertEquals("Thursday, 24 December", text.lead(ms(2026, 12, 24)))
        assertEquals("Saturday, 20 December 2025", text.lead(ms(2025, 12, 20)))
        assertEquals(Grouping.UNKNOWN_LABEL, text.lead(0))
        assertEquals("1,212 photos, 9 videos", text.summary(1212, 9))
        assertEquals("3 videos", text.summary(0, 3))
        assertEquals("1 photo", text.summary(1, 0))
    }
}
