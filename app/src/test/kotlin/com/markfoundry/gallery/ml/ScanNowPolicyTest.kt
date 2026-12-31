package com.markfoundry.gallery.ml

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.ml.ScanNowPolicy.Work
import com.markfoundry.gallery.ml.ocr.LiveTextScheduler
import com.markfoundry.gallery.ml.smart.SmartScheduler
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Scan now" asked again while one is queued or running changes nothing; only a changed charging choice replaces a waiting one. */
class ScanNowPolicyTest {
    private val running = Work(running = true, waiting = false, onlyWhileCharging = true)
    private val waitsForCharger = Work(running = false, waiting = true, onlyWhileCharging = true)
    private val waitsAnyway = Work(running = false, waiting = true, onlyWhileCharging = false)
    private val ended = Work(running = false, waiting = false, onlyWhileCharging = true)

    @Test
    fun nothingQueuedStartsANewOne() {
        assertEquals(ExistingWork.REPLACE, ScanNowPolicy.existing(emptyList(), true))
        assertEquals(ExistingWork.REPLACE, ScanNowPolicy.existing(listOf(ended), true))
    }

    @Test
    fun aRunningPassIsKeptWhateverTheChoice() {
        assertEquals(ExistingWork.KEEP, ScanNowPolicy.existing(listOf(running), true))
        assertEquals(ExistingWork.KEEP, ScanNowPolicy.existing(listOf(running), false))
    }

    @Test
    fun aWaitingOneIsKeptForTheSameChoiceSoItsWaitIsNotWiped() {
        // Review 12-31: the pages asked on every visit and each ask replaced the request, which started the pass again at once.
        assertEquals(ExistingWork.KEEP, ScanNowPolicy.existing(listOf(waitsForCharger), true))
        assertEquals(ExistingWork.KEEP, ScanNowPolicy.existing(listOf(waitsAnyway), false))
    }

    @Test
    fun aWaitingOneIsReplacedWhenTheChargingChoiceChanged() {
        assertEquals(ExistingWork.REPLACE, ScanNowPolicy.existing(listOf(waitsForCharger), false))
        assertEquals(ExistingWork.REPLACE, ScanNowPolicy.existing(listOf(waitsAnyway), true))
    }

    @Test
    fun aPageQueuesAgainOnlyForAWaitingOneUnderTheOtherChoice() {
        assertTrue(ScanNowPolicy.chargingChanged(listOf(waitsForCharger), false))
        assertFalse(ScanNowPolicy.chargingChanged(listOf(waitsForCharger), true))
        assertFalse("nothing queued: a visit to the page must not start a scan", ScanNowPolicy.chargingChanged(emptyList(), true))
        assertFalse(ScanNowPolicy.chargingChanged(listOf(ended), false))
        assertFalse(ScanNowPolicy.chargingChanged(listOf(running), false))
    }

    @Test
    fun thePagesNeverAskForAScanWhenTheyAreShownOnlyOnATap() {
        for (rel in listOf("ui/settings/LiveTextPage.kt", "ui/settings/SmartSearchPage.kt")) {
            val src = SourceScan.code(File(SourceScan.main, rel))
            val sync = src.substringAfter("LaunchedEffect(settings.").substringBefore("\n}\n")
            assertTrue("$rel: the effect follows the charging choice", "Scheduler.followCharging(context, settings." in sync)
            assertFalse("$rel: the effect queues a scan each time the page is shown", "scanNow(" in sync)
        }
    }

    @Test
    fun aStopByTheSystemGetsTheBackoffOfTheScanNowRequest() {
        // WorkManager 2.11 starts work the system stopped again at once unless the request says a stop counts as a try.
        assertEquals(true, LiveTextScheduler.nowRequest(true).workSpec.backOffOnSystemInterruptions)
        assertEquals(true, SmartScheduler.nowRequest(false).workSpec.backOffOnSystemInterruptions)
        assertTrue(LiveTextScheduler.nowRequest(true).workSpec.constraints.requiresCharging())
        assertFalse(SmartScheduler.nowRequest(false).workSpec.constraints.requiresCharging())
    }

    @Test
    fun everyOneTimeScanRequestThatCanBeRunAgainCountsASystemStopAsATry() {
        for (rel in listOf("ml/ScanWorker.kt", "ml/smart/SmartScanWorker.kt", "ml/ocr/LiveTextWorker.kt")) {
            val src = SourceScan.code(File(SourceScan.main, rel))
            val backoffs = Regex("""\.setBackoffCriteria\(""").findAll(src).count()
            assertEquals("$rel: the Scan now and the catch-up request", 2, backoffs)
            assertEquals("$rel: each back-off also covers a stop by the system", backoffs, Regex("""\.setBackoffCriteria\([^\n]*\n\s*\.setBackoffForSystemInterruptions\(\)""").findAll(src).count())
        }
    }
}
