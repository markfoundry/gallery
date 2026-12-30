package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry.Fixed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long a link works (docs/WEB_SHARING.md sections 7 and 10): the choices of each tier and their bounds. */
class ShareExpiryTest {
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Test
    fun eachTierOffersItsOwnChoicesAndOneDayIsTheDefault() {
        assertEquals(listOf(Fixed.HOUR_1, Fixed.HOURS_8, Fixed.DAY_1, Fixed.DAYS_7), ShareExpiry.choices(ShareTier.PRESIGNED))
        assertEquals(listOf(Fixed.HOUR_1, Fixed.HOURS_8, Fixed.DAY_1, Fixed.DAYS_7, Fixed.DAYS_30, Fixed.DAYS_90, Fixed.YEAR_1, Fixed.NEVER), ShareExpiry.choices(ShareTier.SERVICE))
        assertEquals(Fixed.DAY_1, ShareExpiry.DEFAULT)
        assertEquals(listOf(hour, 8 * hour, day, 7 * day, 30 * day, 90 * day, 365 * day, null), Fixed.entries.map { it.durationMs })
        for (f in listOf(Fixed.DAYS_30, Fixed.DAYS_90, Fixed.YEAR_1, Fixed.NEVER)) assertFalse("$f is not for tier 1", f.allows(ShareTier.PRESIGNED))
    }

    @Test
    fun aCustomTimeIsOneMinuteToSevenDaysInTierOneAndTwoMinutesToAYearInTierTwo() {
        assertNotNull(ShareExpiry.custom(1, ShareTier.PRESIGNED))
        assertNull("a minute ends before the service's now + 60 s", ShareExpiry.custom(1, ShareTier.SERVICE))
        assertNotNull(ShareExpiry.custom(2, ShareTier.SERVICE))
        assertNotNull(ShareExpiry.custom(7 * 24 * 60, ShareTier.PRESIGNED))
        assertNull(ShareExpiry.custom(7 * 24 * 60 + 1, ShareTier.PRESIGNED))
        assertNull(ShareExpiry.custom(0, ShareTier.PRESIGNED))
        assertNull(ShareExpiry.custom(-5, ShareTier.SERVICE))
        assertNotNull(ShareExpiry.custom(365 * 24 * 60, ShareTier.SERVICE))
        assertNull(ShareExpiry.custom(365 * 24 * 60 + 1, ShareTier.SERVICE))
        val tenDays = ShareExpiry.custom(10 * 24 * 60, ShareTier.SERVICE)!!
        assertTrue(tenDays.allows(ShareTier.SERVICE))
        assertFalse("a tier 2 custom time is not taken by tier 1", tenDays.allows(ShareTier.PRESIGNED))
        assertEquals(10 * day, tenDays.durationMs)
        assertEquals("the tier 1 limit is the presigned limit", 604_800L, ShareExpiry.maxMinutes(ShareTier.PRESIGNED) * 60)
    }

    @Test
    fun theEndIsTheSecondItWasMadePlusItsTimeAndNoneForNever() {
        val now = 1_767_004_200_789L
        assertEquals(1_767_004_200_000L + day, Fixed.DAY_1.endMs(now))
        assertEquals(1_767_004_200_000L + 90 * 60_000L, ShareExpiry.custom(90, ShareTier.PRESIGNED)!!.endMs(now))
        assertEquals(0L, Fixed.NEVER.endMs(now))
        assertEquals(-1000L, ShareExpiry.second(-1))
    }
}
