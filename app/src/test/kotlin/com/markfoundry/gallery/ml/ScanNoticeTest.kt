package com.markfoundry.gallery.ml

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "Scan now" notification and the banner while a "Scan now" waits to start. */
class ScanNoticeTest {
    private val us = Locale.US

    @Test
    fun notificationShowsCountsOnly() {
        val n = ScanNotices.of(ScanProgress(ScanPhase.RUNNING, 4120, 15312, manual = true), us)
        assertEquals("Looking through your photos", n.title)
        assertEquals("4,120 of 15,312 photos", n.text)
        assertEquals(4120, n.done)
        assertEquals(15312, n.total)
        assertFalse(n.indeterminate)
    }

    @Test
    fun beforeTheCountIsKnownTheBarIsIndeterminate() {
        val n = ScanNotices.of(ScanProgress(ScanPhase.RUNNING, manual = true), us)
        assertEquals("Getting ready", n.text)
        assertTrue(n.indeterminate)
    }

    @Test
    fun doneNeverRunsPastTheTotal() {
        val n = ScanNotices.of(ScanProgress(ScanPhase.RUNNING, 30, 20), us)
        assertEquals(20, n.done)
        assertEquals("20 of 20 photos", n.text)
    }

    @Test
    fun aQueuedScanNowSaysWhyItWaitsAndCanBeCancelled() {
        val p = ScanProgress(ScanPhase.IDLE, 10, 50)
        val waiting = ScanBanner.of(p, running = false, onlyWhileCharging = true, locale = us, waiting = true)!!
        assertEquals("Scanning 10 of 50", waiting.title)
        assertEquals("Starting. Scan now waits while the battery is low.", waiting.body)
        assertEquals(BannerAction.CANCEL, waiting.action)
        // Once it runs, it is the running "Scan now" banner with Pause.
        val running = ScanBanner.of(p.copy(phase = ScanPhase.RUNNING, manual = true), running = true, onlyWhileCharging = true, locale = us, waiting = false)!!
        assertEquals(BannerAction.PAUSE, running.action)
    }
}
