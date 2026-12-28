package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.HeaderStyle
import com.markfoundry.gallery.testItem
import com.markfoundry.gallery.ui.components.ScrollLabels
import com.markfoundry.gallery.ui.components.tileDescription
import com.markfoundry.gallery.ui.dates.DateEditText
import com.markfoundry.gallery.ui.viewer.ViewerText
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * core-13: every date and time the user reads follows the phone's locale order and its 12 or 24 hour setting, and the
 * grid headers, tile labels, viewer, Info sheet and Stats agree. A fixed [PhonePatterns] stands for the phone.
 */
class DatePatternsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val shot = ZonedDateTime.of(2026, 12, 24, 18, 42, 10, 0, zone).toInstant().toEpochMilli()
    private val nowMs = ZonedDateTime.of(2026, 12, 28, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val olderMs = ZonedDateTime.of(2025, 11, 3, 9, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun headerOf(locale: Locale, ms: Long, granularity: Granularity = Granularity.DAY): Row.Header =
        Grouping.rows(listOf(testItem(1, takenMs = ms)), granularity, zone, locale, nowMs).filterIsInstance<Row.Header>().single()

    @Test
    fun aUsPhoneWritesTheMonthFirstAndAUkPhoneTheDay() = PhonePatterns.phone {
        assertEquals("Thu, Dec 24", headerOf(PhonePatterns.EN_US, shot).label)
        assertEquals("Thu, 24 Dec", headerOf(PhonePatterns.EN_GB, shot).label)
        assertEquals("Mon, Nov 3, 2025", headerOf(PhonePatterns.EN_US, olderMs).label)
        assertEquals("Mon, 3 Nov 2025", headerOf(PhonePatterns.EN_GB, olderMs).label)
        assertEquals("December 2026", headerOf(PhonePatterns.EN_US, shot, Granularity.MONTH).label)
    }

    @Test
    fun theGroupingKeysDoNotDependOnTheLanguage() = PhonePatterns.phone {
        val keys = listOf(PhonePatterns.EN_US, PhonePatterns.EN_GB, PhonePatterns.DE).map { headerOf(it, shot).key }
        assertEquals(1, keys.toSet().size)
        assertEquals(headerOf(Locale.ENGLISH, shot).day, headerOf(PhonePatterns.DE, shot).day)
    }

    @Test
    fun theHeaderStylesFollowThePhoneToo() = PhonePatterns.phone {
        val us = SectionText(PhonePatterns.EN_US, zone, nowMs)
        val h = headerOf(PhonePatterns.EN_US, olderMs)
        assertEquals(HeaderText("Mon, Nov 3, 2025", null), us.header(h, HeaderStyle.STANDARD))
        assertEquals("Nov 3, 2025", us.header(h, HeaderStyle.COMPACT).title)
        // Dot: the date in capitals, the month and day in the phone's order; the dots of "3." are dropped.
        assertEquals("NOV 3, 25", us.header(h, HeaderStyle.DOT).title)
        assertEquals("Monday, November 3, 2025, 1 item", us.header(h, HeaderStyle.DOT).spoken)
        val gb = SectionText(PhonePatterns.EN_GB, zone, nowMs)
        assertEquals("3 NOV 25", gb.header(headerOf(PhonePatterns.EN_GB, olderMs), HeaderStyle.DOT).title)
        // "3. Nov. 25" in German: the dots after the day and month are dropped.
        val de = SectionText(PhonePatterns.DE, zone, nowMs)
        assertEquals("3 NOV 25", de.header(headerOf(PhonePatterns.DE, olderMs), HeaderStyle.DOT).title)
    }

    @Test
    fun theClockFollowsThePhonesSettingNotTheLocale() = PhonePatterns.phone {
        for (locale in listOf(PhonePatterns.EN_US, PhonePatterns.EN_GB)) {
            assertEquals("18:42", ViewerText.titleTime(shot, DateSource.TAKEN, zone, locale, is24Hour = true))
            assertEquals("6:42 pm", ViewerText.titleTime(shot, DateSource.TAKEN, zone, locale, is24Hour = false).lowercase(locale))
            assertEquals("18:00", StatsText.hourLabel(18, true, locale))
            assertEquals("6:00 pm", StatsText.hourLabel(18, false, locale).lowercase(locale))
        }
    }

    @Test
    fun headersTilesViewerInfoAndStatsAgreeOnTheOrder() = PhonePatterns.phone {
        for (locale in listOf(PhonePatterns.EN_US, PhonePatterns.EN_GB, PhonePatterns.DE)) {
            val dayFirst = DatePatterns.dayFirst(locale)
            val texts = listOf(
                "header" to headerOf(locale, olderMs).label,
                "tile" to tileDescription(testItem(1, takenMs = olderMs), zone, locale),
                "viewer title" to ViewerText.titleDate(olderMs, DateSource.TAKEN, zone, locale, nowMs),
                "viewer image" to ViewerText.imageDescription(false, olderMs, DateSource.TAKEN, zone, locale, true),
                "info" to ViewerText.longDate(olderMs, zone, locale)!!,
                "title with time" to MediaFormat.title(olderMs, DateSource.TAKEN, zone, locale, true),
                "stats" to StatsText.day(LocalDate.of(2025, 11, 3).toEpochDay(), locale),
            )
            for ((name, text) in texts) {
                val day = text.indexOf('3')
                val month = text.indexOf("Nov")
                assertTrue("$name in $locale: $text", day >= 0 && month >= 0)
                assertEquals("$name in $locale says '$text'", dayFirst, day < month)
            }
            assertEquals("$locale", locale != PhonePatterns.EN_US, dayFirst)
        }
    }

    @Test
    fun theTimeAndTheDateOfOneInstantAreWrittenTheSameEverywhere() = PhonePatterns.phone {
        for (is24 in listOf(true, false)) {
            val clock = ViewerText.titleTime(shot, DateSource.TAKEN, zone, PhonePatterns.EN_US, is24)
            assertTrue(MediaFormat.title(shot, DateSource.TAKEN, zone, PhonePatterns.EN_US, is24).endsWith(clock))
            assertTrue(MediaFormat.longDate(shot, zone, PhonePatterns.EN_US, is24)!!.endsWith(clock))
            assertTrue(ViewerText.timeAndZone(shot, zone, PhonePatterns.EN_US, is24)!!.startsWith(clock))
            assertTrue(ViewerText.imageDescription(false, shot, DateSource.TAKEN, zone, PhonePatterns.EN_US, is24).endsWith(clock))
            assertTrue(DateEditText.at(shot, zone, PhonePatterns.EN_US, is24).endsWith(clock))
            assertEquals(clock, StatsText.hourLabel(18, is24, PhonePatterns.EN_US).replace(":00", ":42"))
        }
        assertEquals("Dec 24, 2026, 6:42 PM", DateEditText.at(shot, zone, PhonePatterns.EN_US, false).replace("pm", "PM"))
        assertEquals("24 Dec 2026, 18:42", DateEditText.at(shot, zone, PhonePatterns.EN_GB, true))
    }

    @Test
    fun theViewerInfoAndDotLinesKeepTheirShape() = PhonePatterns.phone {
        assertEquals("Thursday, December 24, 2026", ViewerText.longDate(shot, zone, PhonePatterns.EN_US))
        assertEquals("Thursday, 24 December 2026", ViewerText.longDate(shot, zone, PhonePatterns.EN_GB))
        assertEquals("DEC 24, 2026", ViewerText.dotDate(shot, zone, PhonePatterns.EN_US))
        assertEquals("24 DEC 2026", ViewerText.dotDate(shot, zone, PhonePatterns.EN_GB))
        assertEquals("THU / 6:42 PM / GMT+5:30", ViewerText.dotTime(shot, zone, PhonePatterns.EN_US, is24Hour = false)!!.replace("pm", "PM"))
        assertEquals("THU / 18:42 / GMT+5:30", ViewerText.dotTime(shot, zone, PhonePatterns.EN_GB, is24Hour = true))
        assertEquals("Photo, December 24, 2026, 18:42", ViewerText.imageDescription(false, shot, DateSource.TAKEN, zone, PhonePatterns.EN_US, true))
        assertEquals("Photo, Dec 24, 2026", tileDescription(testItem(1, takenMs = shot), zone, PhonePatterns.EN_US))
        assertEquals("Photo, 24 Dec 2026", tileDescription(testItem(1, takenMs = shot), zone, PhonePatterns.EN_GB))
    }

    @Test
    fun theScrollerAndTheAlbumSpanFollowThePhone() = PhonePatterns.phone {
        val item = testItem(1, takenMs = shot)
        assertEquals("Dec 2026", ScrollLabels(PhonePatterns.EN_US, zone).bubble(item, com.markfoundry.gallery.settings.SortKey.TAKEN))
        assertEquals("December 2026", ScrollLabels(PhonePatterns.EN_US, zone).spokenMonth(item, com.markfoundry.gallery.settings.SortKey.TAKEN))
    }

    @Test
    fun aRangeThatDropsTheMonthOnlyWhereTheDayComesFirst() = PhonePatterns.phone {
        val a = LocalDate.of(2026, 12, 19)
        val b = LocalDate.of(2026, 12, 21)
        assertEquals("19 to 21 Dec 2026", MemoryText(PhonePatterns.EN_GB, b).range(a, b))
        assertEquals("Dec 19 to Dec 21, 2026", MemoryText(PhonePatterns.EN_US, b).range(a, b))
        assertEquals("Dec 19 to Dec 21", MemoryText(PhonePatterns.EN_US, b).range(a, b, yearIfOther = true))
        assertEquals("Dec 24, 2026", MemoryText(PhonePatterns.EN_US, b).date(LocalDate.of(2026, 12, 24)))
        assertEquals("10 Mar to 13 Mar 2026", StatsText.dayRange(LocalDate.of(2026, 3, 10).toEpochDay(), LocalDate.of(2026, 3, 13).toEpochDay(), PhonePatterns.EN_GB))
        assertEquals("Mar 10 to Mar 13, 2026", StatsText.dayRange(LocalDate.of(2026, 3, 10).toEpochDay(), LocalDate.of(2026, 3, 13).toEpochDay(), PhonePatterns.EN_US))
    }

    @Test
    fun aPhoneWithNoAnswerOrAnUnreadableOneFallsBackToTheReferencePatterns() {
        val none = DatePatterns.Resolver { _, _ -> null }
        val broken = DatePatterns.Resolver { _, _ -> "BBBB 'unclosed" }
        val throwing = DatePatterns.Resolver { _, _ -> error("no pattern") }
        for (resolver in listOf(null, none, broken, throwing)) {
            DatePatterns.with(resolver) {
                assertEquals("Thu, 24 Dec", headerOf(Locale.UK, shot).label)
                assertEquals("18:42", ViewerText.titleTime(shot, DateSource.TAKEN, zone, Locale.UK, true))
                assertEquals("24 dec 2026, 6:42 pm", MediaFormat.title(shot, DateSource.TAKEN, zone, Locale.UK, false).lowercase(Locale.UK))
            }
        }
    }

    @Test
    fun theNoBreakSpaceBeforeAmOrPmBecomesAPlainSpace() {
        val icu = DatePatterns.Resolver { skeleton, _ -> if (skeleton == "hm") "h:mm a" else null }
        DatePatterns.with(icu) {
            val text = ViewerText.titleTime(shot, DateSource.TAKEN, zone, Locale.UK, is24Hour = false)
            assertFalse(text.contains(' '))
            assertEquals("6:42 pm", text.lowercase(Locale.UK))
        }
    }

    @Test
    fun everySkeletonHasAReferencePatternJavaTimeReads() {
        for (s in DateSkeleton.entries) {
            java.time.format.DateTimeFormatter.ofPattern(s.reference, Locale.UK)
            assertEquals(s.name, s.reference, DatePatterns.pattern(s, Locale.UK))
        }
        assertEquals(DateSkeleton.entries.size, DateSkeleton.entries.map { it.skeleton }.toSet().size)
    }

    @Test
    fun theResolverIsPutBackAfterAFixedRun() {
        val before = DatePatterns.resolver
        PhonePatterns.phone { assertEquals(PhonePatterns.resolver, DatePatterns.resolver) }
        assertEquals(before, DatePatterns.resolver)
    }
}
