package com.markfoundry.gallery.domain

import com.markfoundry.gallery.domain.OrganizeFixtures.item
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrashTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400L

    @Test
    fun daysLeftRoundsUpAndClampsAtZero() {
        assertEquals(30, Trash.daysLeft(now / 1000 + 30 * day, now))
        assertEquals(30, Trash.daysLeft(now / 1000 + 29 * day + 1, now))
        assertEquals(1, Trash.daysLeft(now / 1000 + 60, now))
        assertEquals(0, Trash.daysLeft(now / 1000, now))
        assertEquals(0, Trash.daysLeft(now / 1000 - day, now))
        assertNull(Trash.daysLeft(0, now))
    }

    @Test
    fun labels() {
        assertEquals("Today", Trash.label(0))
        assertEquals("1 day", Trash.label(1))
        assertEquals("12 days", Trash.label(12))
        assertNull(Trash.label(null))
    }

    @Test
    fun mostRecentlyTrashedFirst() {
        val items = listOf(item(1, expiresSec = 100), item(2, expiresSec = 300), item(3, expiresSec = 200))
        assertEquals(listOf(2L, 3L, 1L), Trash.order(items).map { it.id })
    }

    @Test
    fun sizesUseDecimalUnits() {
        val l = Locale.US
        assertEquals("0 B", SizeFormat.bytes(0, l))
        assertEquals("999 B", SizeFormat.bytes(999, l))
        assertEquals("1.0 KB", SizeFormat.bytes(1000, l))
        assertEquals("4.2 MB", SizeFormat.bytes(4_200_000, l))
        assertEquals("420 MB", SizeFormat.bytes(420_000_000, l))
        // 999.96 MB would print as "1000 MB": it moves up a unit instead.
        assertEquals("1.0 GB", SizeFormat.bytes(999_960_000, l))
        assertEquals("1.4 GB", SizeFormat.bytes(1_400_000_000, l))
        assertEquals("2.5 TB", SizeFormat.bytes(2_500_000_000_000, l))
    }

    @Test
    fun itemCounts() {
        assertEquals("1 item", SizeFormat.items(1))
        assertEquals("0 items", SizeFormat.items(0))
        assertEquals("24 items", SizeFormat.items(24))
    }

    @Test
    fun groupingSeparatorsInCounts() {
        assertEquals("9,412 items", SizeFormat.items(9412, Locale.US))
        assertEquals("1,904", SizeFormat.count(1904, Locale.US))
    }

    @Test
    fun theLastThreeDaysAreUrgent() {
        assertEquals(false, Trash.urgent(4))
        assertEquals(true, Trash.urgent(3))
        assertEquals(true, Trash.urgent(0))
        assertEquals(false, Trash.urgent(null))
    }

    @Test
    fun tileDescriptionsSayWhenItWasDeletedAndWhatIsLeft() {
        val zone = java.time.ZoneOffset.UTC
        // Trashed on 21 Dec 2026 00:00 UTC: it expires 30 days later.
        val deleted = java.time.LocalDate.of(2026, 12, 21).atStartOfDay(zone).toEpochSecond()
        val expires = deleted + Trash.RETENTION_DAYS * day
        val nowMs = (deleted + 3 * day) * 1000
        assertEquals("Photo, deleted 21 December, 27 days left", Trash.describe(item(1, expiresSec = expires), nowMs, zone, Locale.UK))
        assertEquals("Video, deleted 21 December, 1 day left", Trash.describe(item(2, video = true, expiresSec = expires), (expires - 60) * 1000, zone, Locale.UK))
        assertEquals("Photo", Trash.describe(item(3), nowMs, zone, Locale.UK))
    }

    @Test
    fun dialogAndSnackbarCopy() {
        assertEquals("Delete 12 items permanently?", Trash.deleteTitle(12, Locale.US))
        assertEquals("Delete 1 item permanently?", Trash.deleteTitle(1, Locale.US))
        assertEquals("They will be removed from this phone. This cannot be undone.", Trash.deleteBody(12))
        assertEquals("It will be removed from this phone. This cannot be undone.", Trash.deleteBody(1))
        assertEquals("Restored 3 items", Trash.restoredMessage(3, Locale.US))
        assertEquals("Deleted 1,200 items permanently", Trash.deletedMessage(1200, Locale.US))
    }
}
