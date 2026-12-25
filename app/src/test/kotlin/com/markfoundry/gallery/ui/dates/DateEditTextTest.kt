package com.markfoundry.gallery.ui.dates

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DateEditTextTest {
    @Test
    fun snackbarsCountWhatChangedAndWhatWasLeft() {
        assertEquals("Date changed", DateEditText.changed(1, 0))
        assertEquals("Changed the date of 5 items", DateEditText.changed(5, 0))
        assertEquals("Changed the date of 4 items. 1 item was left as it was", DateEditText.changed(4, 1))
        assertEquals("Nothing changed. 3 items were left as they were", DateEditText.changed(0, 3))
        assertEquals("Back to the original date", DateEditText.reset(1))
        assertEquals("12 items back to their original date", DateEditText.reset(12))
    }

    @Test
    fun thePreviewSaysWhatHappensToTheFirstItem() {
        val zone = ZoneId.of("Asia/Kolkata")
        fun ms(d: Int, h: Int) = LocalDateTime.of(2026, 12, d, h, 42).atZone(zone).toInstant().toEpochMilli()
        assertEquals("24 Dec 2026, 18:42 becomes 26 Dec 2026, 20:42", DateEditText.preview(ms(24, 18), ms(26, 20), zone, Locale.ENGLISH, true))
        assertEquals("24 Dec 2026, 6:42 PM becomes 26 Dec 2026, 8:42 PM", DateEditText.preview(ms(24, 18), ms(26, 20), zone, Locale.ENGLISH, false))
    }

    @Test
    fun aShiftThatCannotRunSaysWhy() {
        assertEquals("These items have no date to shift", DateEditText.shiftBlocked(anyDated = false))
        assertEquals("The new date would be in the future", DateEditText.shiftBlocked(anyDated = true))
        assertEquals("The new date would be before 1970", DateEditText.shiftBlocked(anyDated = true, tooEarly = true))
        assertEquals("Reading dates, 120 of 900", DateEditText.reading(120, 900))
    }

    @Test
    fun shiftFieldsTakeDigitsOnly() {
        assertEquals("12", DateEditText.digits("-1x2", 4))
        assertEquals("1234", DateEditText.digits("123456", 4))
        assertEquals("", DateEditText.digits("-", 4))
    }
}
