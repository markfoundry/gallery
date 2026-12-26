package com.markfoundry.gallery.ui.models

import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelUi
import java.io.File
import java.util.Locale
import kotlinx.coroutines.flow.toList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRowStateTest {
    private val cutout = ModelCatalog.CUTOUT
    private val ocr = ModelCatalog.OCR
    private val clip = ModelCatalog.CLIP
    private val total = cutout.totalBytes + ocr.totalBytes + clip.totalBytes

    private fun parts(c: ModelUi, o: ModelUi, s: ModelUi) = listOf(SmartPart(cutout, c), SmartPart(ocr, o), SmartPart(clip, s))
    private val missing = ModelUi.Missing(0, 1)
    private val waiting = ModelUi.Waiting(onMobile = false)
    private val everyoneWaiting = parts(waiting, waiting, waiting)
    private val nothingHere = parts(missing, missing, missing)
    private val allReady = parts(ModelUi.Ready, ModelUi.Ready, ModelUi.Ready)

    // The pure aggregate

    @Test
    fun nothingRunningAndNothingFailedSaysNothing() {
        assertNull(SmartRows.of(nothingHere, batteryLow = false))
        assertNull(SmartRows.of(emptyList(), batteryLow = false))
        assertNull(SmartRows.of(parts(ModelUi.Ready, missing, missing), batteryLow = false))
    }

    @Test
    fun queuedWorkSaysWifiOnlyWhenThePhoneReallyLacksIt() {
        fun wait(connection: Connection, mobile: Boolean) =
            SmartRows.of(parts(ModelUi.Waiting(mobile), ModelUi.Waiting(mobile), ModelUi.Waiting(mobile)), batteryLow = false, connection = connection)!!.also {
                assertEquals(SmartRowKind.WAITING, it.kind)
            }.wait
        // Wi-Fi only: on Wi-Fi the work is merely queued (just asked for, Doze, a retry): it says it waits to start, not for Wi-Fi.
        assertEquals(SmartWait.START, wait(Connection.WIFI, mobile = false))
        assertEquals(SmartWait.WIFI, wait(Connection.MOBILE, mobile = false))
        assertEquals(SmartWait.WIFI, wait(Connection.NONE, mobile = false))
        // Mobile data allowed: only no network at all is a wait for a connection.
        assertEquals(SmartWait.CONNECTION, wait(Connection.NONE, mobile = true))
        assertEquals(SmartWait.START, wait(Connection.MOBILE, mobile = true))
        assertEquals(SmartWait.START, wait(Connection.WIFI, mobile = true))
        // One model that may not use mobile data among those that may still waits as Wi-Fi only.
        val mixed = parts(ModelUi.Waiting(true), waiting, ModelUi.Waiting(true))
        assertEquals(SmartWait.WIFI, SmartRows.of(mixed, batteryLow = false, connection = Connection.MOBILE)!!.wait)
        assertNull("only a waiting row has something to wait for", SmartRows.of(parts(ModelUi.Downloading(1, 2), waiting, waiting), batteryLow = false)!!.wait)
    }

    @Test
    fun aQueuedDownloadOnALowBatteryIsPausedNotWaitingForWifi() {
        val paused = SmartRows.of(everyoneWaiting, batteryLow = true)!!
        assertEquals(SmartRowKind.PAUSED, paused.kind)
        assertEquals(SmartRowKind.WAITING, SmartRows.of(everyoneWaiting, batteryLow = false)!!.kind)
        // A retrying one is queued too.
        assertEquals(SmartRowKind.PAUSED, SmartRows.of(parts(ModelUi.Ready, ModelUi.Retrying(1), waiting), batteryLow = true)!!.kind)
        // Nothing queued: the battery says nothing.
        assertNull(SmartRows.of(nothingHere, batteryLow = true))
    }

    @Test
    fun aRunningDownloadIsDownloadingWhateverTheBatteryReads() {
        val running = parts(ModelUi.Ready, ModelUi.Downloading(1_000_000, ocr.totalBytes), waiting)
        assertEquals(SmartRowKind.DOWNLOADING, SmartRows.of(running, batteryLow = false)!!.kind)
        assertEquals(SmartRowKind.DOWNLOADING, SmartRows.of(running, batteryLow = true)!!.kind)
    }

    @Test
    fun aDroppedConnectionKeepsSayingGettingThem() {
        val dropped = SmartRows.of(parts(ModelUi.Ready, ModelUi.Retrying(2), waiting), batteryLow = false)!!
        assertEquals(SmartRowKind.DOWNLOADING, dropped.kind)
        assertEquals(ModelsText.percent(cutout.totalBytes, total), dropped.percent)
    }

    @Test
    fun theWholeIsOneBarOverTheSumOfTheSizes() {
        val half = clip.totalBytes / 2
        val v = SmartRows.of(parts(ModelUi.Ready, ModelUi.Ready, ModelUi.Downloading(half, clip.totalBytes)), batteryLow = false)!!
        assertEquals(cutout.totalBytes + ocr.totalBytes + half, v.doneBytes)
        assertEquals(total, v.totalBytes)
        assertEquals(ModelsText.percent(v.doneBytes, total), v.percent)
        assertEquals(SmartRowKind.DOWNLOADING, v.kind)
        // Never more than the whole of a model, whatever a worker reports.
        val over = SmartRows.of(parts(ModelUi.Downloading(clip.totalBytes * 3, cutout.totalBytes), waiting, waiting), batteryLow = false)!!
        assertEquals(cutout.totalBytes, over.doneBytes)
        assertTrue(over.percent in 0..100)
    }

    @Test
    fun aFailureWaitsForTheOthersToFinishAndTheFinishedOnesStayReady() {
        val failure = ModelUi.Failed(com.markfoundry.gallery.ml.WorkFailure(com.markfoundry.gallery.ml.FailureKind.NETWORK))
        val stillRunning = SmartRows.of(parts(failure, ModelUi.Downloading(5, ocr.totalBytes), waiting), batteryLow = false)!!
        assertEquals("others still run: their progress is not hidden", SmartRowKind.DOWNLOADING, stillRunning.kind)
        val over = SmartRows.of(parts(failure, ModelUi.Ready, ModelUi.Ready), batteryLow = false)!!
        assertEquals(SmartRowKind.FAILED, over.kind)
        assertEquals(ModelsText.percent(ocr.totalBytes + clip.totalBytes, total), over.percent)
        assertEquals("only the failed one is queued again", listOf(cutout.id), SmartRows.toRetry(parts(failure, ModelUi.Ready, ModelUi.Ready)))
        assertEquals(emptyList<String>(), SmartRows.toRetry(allReady))
    }

    @Test
    fun allReadyIsReadyAtOneHundred() {
        val v = SmartRows.of(allReady, batteryLow = false)!!
        assertEquals(SmartRowKind.READY, v.kind)
        assertEquals(100, v.percent)
        assertEquals(total, v.doneBytes)
    }

    @Test
    fun modelsAlreadyHereWhenItBeganAreLeftOutOfTheSums() {
        val v = SmartRows.of(parts(ModelUi.Ready, waiting, waiting), batteryLow = false, baseline = setOf(cutout.id))!!
        assertEquals(0, v.percent)
        assertEquals(ocr.totalBytes + clip.totalBytes, v.totalBytes)
        assertNull("everything was here: nothing was downloaded", SmartRows.of(allReady, batteryLow = false, baseline = setOf(cutout.id, ocr.id, clip.id)))
    }

    @Test
    fun helpersSeeQueuedAndRunningModels() {
        assertTrue(SmartRows.running(everyoneWaiting))
        assertTrue(SmartRows.running(parts(ModelUi.Ready, ModelUi.Downloading(1, 2), missing)))
        assertTrue(SmartRows.running(parts(ModelUi.Ready, ModelUi.Retrying(1), missing)))
        assertFalse(SmartRows.running(nothingHere))
        assertFalse(SmartRows.running(allReady))
        assertTrue("the battery matters to queued models", SmartRows.needsBattery(everyoneWaiting))
        assertFalse("not to ones already running", SmartRows.needsBattery(parts(ModelUi.Downloading(1, 2), ModelUi.Ready, missing)))
    }

    // The tracker

    private fun SmartRowTracker.look(p: List<SmartPart>, battery: Boolean = false, at: Long, connection: Connection = Connection.NONE) =
        onSnapshot(p, battery, at, connection)
    private val failed = ModelUi.Failed(com.markfoundry.gallery.ml.WorkFailure(com.markfoundry.gallery.ml.FailureKind.NETWORK))

    @Test
    fun aPhoneWithEverythingOnItNeverShowsTheRow() {
        val t = SmartRowTracker()
        assertNull(t.look(allReady, at = 0))
        assertNull("not even ready: nothing was downloaded", t.look(allReady, at = 10_000))
        assertNull(t.look(nothingHere, at = 20_000))
        assertNull(t.current)
    }

    @Test
    fun theRowFollowsTheDownloadThroughEveryState() {
        val t = SmartRowTracker()
        assertEquals(SmartRowKind.WAITING, t.look(everyoneWaiting, at = 0)!!.kind)
        assertEquals(SmartRowKind.PAUSED, t.look(everyoneWaiting, battery = true, at = 10)!!.kind)
        assertEquals(SmartRowKind.WAITING, t.look(everyoneWaiting, battery = false, at = 20)!!.kind)
        assertEquals(SmartRowKind.DOWNLOADING, t.look(parts(ModelUi.Downloading(0, cutout.totalBytes), waiting, waiting), at = 30)!!.kind)
        assertEquals(SmartRowKind.FAILED, t.look(parts(ModelUi.Ready, ModelUi.Ready, failed), at = 40)!!.kind)
        assertEquals("Try again queued it", SmartRowKind.WAITING, t.look(parts(ModelUi.Ready, ModelUi.Ready, waiting), at = 50)!!.kind)
        assertEquals(SmartRowKind.READY, t.look(allReady, at = 60)!!.kind)
        t.readyShown()
        assertNull("it fades away", t.visible)
        assertNull("and does not come back by itself", t.look(allReady, at = 10_000))
    }

    @Test
    fun aDownloadAfterTheReadyRowStartsANewCount() {
        val t = SmartRowTracker()
        t.look(everyoneWaiting, at = 0)
        t.look(allReady, at = 10)
        t.readyShown()
        assertNull(t.look(allReady, at = 20))
        // Later the person deletes one model and downloads it again: the others were here, so the count begins at 0.
        val v = t.look(parts(ModelUi.Ready, ModelUi.Ready, ModelUi.Downloading(0, clip.totalBytes)), at = 30)!!
        assertEquals(SmartRowKind.DOWNLOADING, v.kind)
        assertEquals(clip.totalBytes, v.totalBytes)
        assertEquals(0, v.percent)
    }

    @Test
    fun aRestartedAppPicksUpMidDownloadWithoutCountingWhatWasAlreadyHere() {
        val t = SmartRowTracker()
        val v = t.look(parts(ModelUi.Ready, ModelUi.Downloading(0, ocr.totalBytes), waiting), at = 0)!!
        assertEquals(ocr.totalBytes + clip.totalBytes, v.totalBytes)
        assertEquals(0, v.percent)
    }

    @Test
    fun progressIsPassedOnAtMostFourTimesASecond() {
        val t = SmartRowTracker()
        t.look(parts(ModelUi.Ready, ModelUi.Ready, ModelUi.Downloading(0, clip.totalBytes)), at = 0)
        var passes = 0
        var last = t.current
        // A worker reporting every 10 ms for 3 seconds, a little further each time.
        for (i in 1..300) {
            val done = clip.totalBytes * i / 300
            t.look(parts(ModelUi.Ready, ModelUi.Ready, ModelUi.Downloading(done, clip.totalBytes)), at = i * 10L)
            if (t.current != last) {
                passes++
                last = t.current
            }
        }
        assertTrue("passes=$passes", passes <= 4 * 3 + 1)
        assertTrue("it still moves: passes=$passes", passes >= 8)
        assertEquals("the last pass is near the end", true, last!!.percent > 90)
    }

    @Test
    fun aChangeOfStateIsNeverHeldBack() {
        val t = SmartRowTracker()
        t.look(parts(ModelUi.Downloading(10, cutout.totalBytes), waiting, waiting), at = 1_000)
        // 5 ms later (inside the interval) the battery goes low: that shows at once.
        assertEquals(SmartRowKind.PAUSED, t.look(parts(waiting, waiting, waiting), battery = true, at = 1_005)!!.kind)
        assertEquals(SmartRowKind.DOWNLOADING, t.look(parts(ModelUi.Downloading(10, cutout.totalBytes), waiting, waiting), at = 1_006)!!.kind)
    }

    @Test
    fun aPercentThatDidNotMoveIsNotPassedOnAgain() {
        val t = SmartRowTracker()
        t.look(parts(ModelUi.Downloading(100, clip.totalBytes), waiting, waiting), at = 0)
        val first = t.current
        t.look(parts(ModelUi.Downloading(101, clip.totalBytes), waiting, waiting), at = 5_000)
        assertEquals("same percent: the same value", first, t.current)
    }

    @Test
    fun closingTheRowHidesItUntilTheStateChangesNotForEveryPercent() {
        val t = SmartRowTracker()
        t.look(everyoneWaiting, at = 0)
        t.look(parts(ModelUi.Downloading(0, cutout.totalBytes), waiting, waiting), at = 1_000)
        assertNotNull(t.visible)
        t.close()
        assertNull(t.visible)
        assertNotNull("the download goes on and is still known", t.current)
        for (i in 1..10) assertNull("progress does not bring it back", t.look(parts(ModelUi.Downloading(i * 1_000L, cutout.totalBytes), waiting, waiting), at = 1_000L + i * 500))
        assertEquals("the state changed", SmartRowKind.PAUSED, t.look(everyoneWaiting, battery = true, at = 9_000)!!.kind)
        // Closed again in this state, then it ends: a new state shows it again.
        t.close()
        assertNull(t.visible)
        assertEquals(SmartRowKind.FAILED, t.look(parts(ModelUi.Ready, ModelUi.Ready, failed), at = 10_000)!!.kind)
    }

    @Test
    fun aStateTheRowWasClosedInShowsAgainWhenItComesBack() {
        val t = SmartRowTracker()
        val running = parts(ModelUi.Downloading(0, cutout.totalBytes), waiting, waiting)
        t.look(running, at = 0)
        t.close()
        assertNull(t.visible)
        assertEquals("paused is a new state", SmartRowKind.PAUSED, t.look(everyoneWaiting, battery = true, at = 1_000)!!.kind)
        assertEquals("downloading again is a new state too", SmartRowKind.DOWNLOADING, t.look(running, at = 2_000)!!.kind)
    }

    @Test
    fun closingTheReadyRowEndsTheCountLikeTheHoldRunningOut() {
        val t = SmartRowTracker()
        t.look(everyoneWaiting, at = 0)
        assertEquals(SmartRowKind.READY, t.look(allReady, at = 10)!!.kind)
        t.close()
        assertNull(t.visible)
        assertNull(t.look(allReady, at = 20))
        // The next download counts from nothing: the models that were here are left out.
        val next = t.look(parts(ModelUi.Ready, ModelUi.Ready, ModelUi.Downloading(0, clip.totalBytes)), at = 30)!!
        assertEquals(clip.totalBytes, next.totalBytes)
    }

    @Test
    fun theReadyRowIsForgottenOnlyOnceItWasShown() {
        val t = SmartRowTracker()
        t.look(everyoneWaiting, at = 0)
        t.readyShown() // not ready yet: nothing happens
        assertEquals(SmartRowKind.WAITING, t.visible!!.kind)
    }

    @Test
    fun theReadyRowHoldsThroughTheEmptyLookTheWorkEndingBrings() {
        val t = SmartRowTracker()
        t.look(everyoneWaiting, at = 0)
        assertEquals(SmartRowKind.READY, t.look(allReady, at = 10)!!.kind)
        // The work is over, so the data source has nothing to look at: the row is still there for its four seconds.
        assertEquals(SmartRowKind.READY, t.look(emptyList(), at = 20)!!.kind)
        assertEquals(SmartRowKind.READY, t.look(emptyList(), at = 3_000)!!.kind)
        t.readyShown()
        assertNull(t.visible)
        assertNull(t.look(emptyList(), at = 5_000))
    }

    @Test
    fun anEmptyLookEndsARowThatWasNotReady() {
        val t = SmartRowTracker()
        t.look(parts(ModelUi.Downloading(5, cutout.totalBytes), waiting, waiting), at = 0)
        assertNull("the work was cancelled", t.look(emptyList(), at = 10))
        assertNull(t.current)
    }

    @Test
    fun aDownloadWhileTheReadyRowIsStillThereStartsANewCount() {
        val t = SmartRowTracker()
        t.look(everyoneWaiting, at = 0)
        t.look(allReady, at = 10)
        val v = t.look(parts(ModelUi.Ready, ModelUi.Ready, ModelUi.Downloading(0, clip.totalBytes)), at = 20)!!
        assertEquals(SmartRowKind.DOWNLOADING, v.kind)
        assertEquals("the models that finished before are not counted again", clip.totalBytes, v.totalBytes)
    }

    @Test
    fun modelsNobodyAskedForAreNotPartOfTheCount() {
        // "Not now" at first, later the person downloads the cut-out model alone.
        val t = SmartRowTracker()
        val half = cutout.totalBytes / 2
        val v = t.look(parts(ModelUi.Downloading(half, cutout.totalBytes), missing, missing), at = 0)!!
        assertEquals(cutout.totalBytes, v.totalBytes)
        assertEquals("its own percent, not a third of the three", ModelsText.percent(half, cutout.totalBytes), v.percent)
        assertEquals("it reaches ready on its own", SmartRowKind.READY, t.look(parts(ModelUi.Ready, missing, missing), at = 10)!!.kind)
    }

    @Test
    fun aCancelledDownloadDoesNotCountInTheNextOne() {
        val t = SmartRowTracker()
        t.look(parts(waiting, missing, missing), at = 0)
        assertNull("cancelled: nothing queued, nothing failed", t.look(nothingHere, at = 10))
        val v = t.look(parts(missing, missing, ModelUi.Downloading(0, clip.totalBytes)), at = 20)!!
        assertEquals("only the model of the new download", clip.totalBytes, v.totalBytes)
    }

    @Test
    fun aModelCancelledMidwayLeavesTheCountAndTheOthersStillReachReady() {
        val t = SmartRowTracker()
        t.look(everyoneWaiting, at = 0)
        // Smart search is cancelled in Settings while the other two go on.
        val v = t.look(parts(ModelUi.Downloading(0, cutout.totalBytes), waiting, missing), at = 10)!!
        assertEquals(cutout.totalBytes + ocr.totalBytes, v.totalBytes)
        val done = t.look(parts(ModelUi.Ready, ModelUi.Ready, missing), at = 20)!!
        assertEquals(SmartRowKind.READY, done.kind)
        assertEquals(cutout.totalBytes + ocr.totalBytes, done.totalBytes)
    }

    @Test
    fun aFailureFromAnEarlierRunShowsAfterARelaunchWithNothingRunning() {
        val t = SmartRowTracker()
        val v = t.look(parts(ModelUi.Ready, ModelUi.Ready, failed), at = 0)!!
        assertEquals(SmartRowKind.FAILED, v.kind)
        assertEquals("the finished ones were here already: only the failed one is counted", clip.totalBytes, v.totalBytes)
        assertEquals(SmartRowKind.WAITING, t.look(parts(ModelUi.Ready, ModelUi.Ready, waiting), at = 10)!!.kind)
    }

    @Test
    fun theWaitFollowsTheNetworkAndShowsAsANewWordsNotAsProgress() {
        val t = SmartRowTracker()
        assertEquals(SmartWait.START, t.look(everyoneWaiting, at = 0, connection = Connection.WIFI)!!.wait)
        assertEquals(SmartWait.WIFI, t.look(everyoneWaiting, at = 1, connection = Connection.MOBILE)!!.wait)
    }

    @Test
    fun theFeedSaysBusyOnlyWhenItChanges() = kotlinx.coroutines.runBlocking {
        fun work(phase: com.markfoundry.gallery.ml.WorkPhase) = com.markfoundry.gallery.ml.DownloadWork(phase)
        val looks = listOf(
            listOf(null, null, null),
            listOf(work(com.markfoundry.gallery.ml.WorkPhase.QUEUED), null, null),
            listOf(work(com.markfoundry.gallery.ml.WorkPhase.RUNNING), work(com.markfoundry.gallery.ml.WorkPhase.QUEUED), null),
            listOf(work(com.markfoundry.gallery.ml.WorkPhase.RUNNING), work(com.markfoundry.gallery.ml.WorkPhase.RUNNING), null),
            listOf(work(com.markfoundry.gallery.ml.WorkPhase.SUCCEEDED), work(com.markfoundry.gallery.ml.WorkPhase.SUCCEEDED), null),
        )
        val said = SmartRowFeed.busy(kotlinx.coroutines.flow.flowOf(*looks.toTypedArray())).toList()
        assertEquals("a model moving does not say it again", listOf(false, true, false), said)
    }

    @Test
    fun theTrackerHasNoTimersThreadsOrCoroutines() {
        // "No timers when nothing is downloading": the tracker is moved only by what it is given.
        val source = File("src/main/kotlin/com/markfoundry/gallery/ui/models/SmartRowState.kt").readText()
        for (forbidden in listOf("kotlinx.coroutines", "android.os.Handler", "java.util.Timer", "Thread(", "delay(", "ticker")) {
            assertFalse(forbidden, source.contains(forbidden))
        }
    }

    // The words

    @Test
    fun everyStateHasItsWords() {
        fun v(kind: SmartRowKind, percent: Int = 43, wait: SmartWait? = null) = SmartRowView(kind, percent, 75_000_000, 175_000_000, wait)
        assertEquals("Smart features wait for Wi-Fi", SmartRowText.label(v(SmartRowKind.WAITING, wait = SmartWait.WIFI)))
        assertEquals("Smart features wait for a connection", SmartRowText.label(v(SmartRowKind.WAITING, wait = SmartWait.CONNECTION)))
        assertEquals("Smart features wait to start", SmartRowText.label(v(SmartRowKind.WAITING, wait = SmartWait.START)))
        assertEquals("Getting smart features", SmartRowText.label(v(SmartRowKind.DOWNLOADING)))
        assertEquals("Paused while the battery is low", SmartRowText.label(v(SmartRowKind.PAUSED)))
        assertEquals("Smart features are ready", SmartRowText.label(v(SmartRowKind.READY)))
        assertEquals("Could not get smart features", SmartRowText.label(v(SmartRowKind.FAILED)))
        assertEquals("Try again", SmartRowText.RETRY)
        assertEquals("Hide", SmartRowText.HIDE)
        assertEquals("43%", SmartRowText.percent(v(SmartRowKind.DOWNLOADING)))
        assertEquals("43%", SmartRowText.percent(v(SmartRowKind.PAUSED)))
        for (kind in listOf(SmartRowKind.WAITING, SmartRowKind.READY, SmartRowKind.FAILED)) assertNull(kind.name, SmartRowText.percent(v(kind)))
    }

    @Test
    fun theSpokenLineChangesEveryTenPercentLikeTheModelRows() {
        fun spoken(p: Int) = SmartRowText.spoken(SmartRowView(SmartRowKind.DOWNLOADING, p, 0, 100))
        assertEquals("Getting smart features, 40 percent. Opens Downloaded models.", spoken(43))
        assertEquals(spoken(40), spoken(49))
        assertEquals("Getting smart features, 0 percent. Opens Downloaded models.", spoken(9))
        assertEquals("Smart features are ready. Opens Downloaded models.", SmartRowText.spoken(SmartRowView(SmartRowKind.READY, 100, 1, 1)))
        assertEquals("Could not get smart features. Opens Downloaded models.", SmartRowText.spoken(SmartRowView(SmartRowKind.FAILED, 10, 1, 10)))
    }

    @Test
    fun theSettingsLineSaysHowMuchOfHowMuch() {
        val v = SmartRowView(SmartRowKind.DOWNLOADING, 43, 75_000_000, 175_187_311)
        assertEquals("75.0 MB of about 175 MB", SmartRowText.groupLine(v, Locale.US))
    }

    @Test
    fun noExclamationMarksAndNoBrandName() {
        val all = listOf(
            SmartRowText.DOWNLOADING, SmartRowText.WAITING_WIFI, SmartRowText.WAITING_NETWORK, SmartRowText.WAITING_START, SmartRowText.PAUSED, SmartRowText.READY,
            SmartRowText.FAILED, SmartRowText.RETRY, SmartRowText.HIDE, SmartRowText.OPENS,
        )
        for (s in all) {
            assertFalse(s, s.contains('!'))
            assertFalse(s, s.contains("Nothing"))
        }
    }
}
