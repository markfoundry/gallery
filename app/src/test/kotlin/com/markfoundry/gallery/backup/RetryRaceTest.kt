package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEndings
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A retry must not outlive a Stop or a change of destination. The real pieces are used: the gate ([RetryGate]), the decision ([BackupEndings.afterRun]) and
 * the choice of what the page calls a retry ([BackupScheduler.retryAtOf]); WorkManager is replaced by a queue that does what its cancel does (empties what waits,
 * flags what runs as stopped). The order of events is the one of the real fault: the run ended without the bucket, its journal flush took a while, a Stop (or a
 * change) came inside that while, and only then did the worker ask for its retry.
 */
class RetryRaceTest {
    private val noBucket = BackupResult(BackupEnd.Cloud(CloudWhy.NO_CONNECTION), 0, 0, 0, 0, 0)

    /** The part of WorkManager the retry depends on. */
    private class FakeQueue {
        val waiting = mutableListOf<Pair<String, Long>>()
        val running = mutableListOf<AtomicBoolean>()

        @Synchronized fun cancelAll() {
            waiting.clear()
            running.forEach { it.set(true) }
        }

        @Synchronized fun cancelRetries() = waiting.clear()

        @Synchronized fun add(forTarget: String, minutes: Long) { waiting.add(forTarget to minutes) }

        @Synchronized fun size() = waiting.size
    }

    /** The scheduler as the app wires it: every cancel through the gate, a retry through the gate with the destination as it is now. */
    private class FakeScheduler(val queue: FakeQueue, var destination: String?) {
        val gate = RetryGate()
        fun stop() = gate.cancelling { queue.cancelAll() }
        fun cancelRetries() = gate.cancelling { queue.cancelRetries() }
        fun retryIn(minutes: Long, forTarget: String, seen: Long): Boolean = gate.enqueue(seen, forTarget, { destination }) { queue.add(forTarget, minutes) }
    }

    /** What the worker does when its run has ended: [beforeAsking] runs between the moment it read its own stopped flag and the moment it asks for the retry. */
    private fun endRun(s: FakeScheduler, seen: Long, stopped: AtomicBoolean, target: String, changed: Boolean = false, beforeAsking: () -> Unit = {}) =
        BackupEndings.afterRun(noBucket, retryIn = 2, changed = changed, stopped = stopped.get()) { minutes ->
            beforeAsking()
            s.retryIn(minutes, forTarget = target, seen = seen)
        }

    @Test
    fun aRunThatEndsWithoutTheBucketQueuesItsRetryForItsOwnDestination() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        val after = endRun(s, s.gate.cancels(), AtomicBoolean(false), "cloud:a")
        assertEquals(BackupEndings.RunAfter.RETRY_QUEUED, after)
        assertEquals(listOf("cloud:a" to 2L), s.queue.waiting)
    }

    @Test
    fun aStopInTheWhileTheRunIsEndingBeatsItsRetry() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        val stopped = AtomicBoolean(false)
        s.queue.running.add(stopped)
        val seen = s.gate.cancels()
        // The worker has read that it is not stopped; the Stop comes now; only then does it ask for the retry.
        val after = endRun(s, seen, stopped, "cloud:a", beforeAsking = { s.stop() })
        assertEquals("the retry is refused, the ending is a stop", BackupEndings.RunAfter.RETRY_REFUSED, after)
        assertEquals("nothing is left to start minutes after the Stop", 0, s.queue.size())
        assertTrue(stopped.get())
    }

    @Test
    fun aRunStoppedWhileItEndedWithoutTheBucketIsAStopWhateverTheCountOfRetriesSays() {
        // The first try of a series has no retry to ask for (the worker's count gives none), and a stopped run is still a stop, never "Could not reach the bucket".
        for (retryIn in listOf(null, 2L, 15L)) {
            val after = BackupEndings.afterRun(noBucket, retryIn = retryIn, changed = false, stopped = true) { throw AssertionError("a stopped run asked for a retry") }
            assertEquals("retry in $retryIn", BackupEndings.RunAfter.STOPPED, after)
        }
        // A run that ended without the bucket and was not stopped, and has no retry left, shows the ending.
        assertEquals(BackupEndings.RunAfter.SHOW, BackupEndings.afterRun(noBucket, retryIn = null, changed = false, stopped = false) { throw AssertionError("no retry is left") })
        // Another ending of a stopped run is shown as it was (it was reached before the stop).
        val wrongKey = BackupResult(BackupEnd.Cloud(CloudWhy.WRONG_KEY), 0, 0, 0, 0, 0)
        assertEquals(BackupEndings.RunAfter.SHOW, BackupEndings.afterRun(wrongKey, retryIn = null, changed = false, stopped = true) { throw AssertionError("not a retry") })
    }

    @Test
    fun aStopThatCameBeforeTheWorkerLooksIsSeenFromItsFlag() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        val stopped = AtomicBoolean(false)
        s.queue.running.add(stopped)
        val seen = s.gate.cancels()
        s.stop()
        var asked = false
        val after = BackupEndings.afterRun(noBucket, retryIn = 2, changed = false, stopped = stopped.get()) { asked = true; s.retryIn(2, "cloud:a", seen) }
        assertEquals(BackupEndings.RunAfter.STOPPED, after)
        assertFalse("a stopped worker asks for nothing", asked)
        assertEquals(0, s.queue.size())
    }

    @Test
    fun aRetryAskedForTheBucketIsRefusedOnceAnotherDestinationIsChosenEvenWithNoStopInBetween() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        val seen = s.gate.cancels()
        // Choosing a drive: the choice is written, and the run that was ending asks for its retry after that.
        s.destination = "saf:drive"
        val after = endRun(s, seen, AtomicBoolean(false), "cloud:a")
        assertEquals(BackupEndings.RunAfter.RETRY_REFUSED, after)
        assertEquals("it would have backed up to the drive with the bucket's rules", 0, s.queue.size())
    }

    @Test
    fun aRetryAskedForTheOldBucketIsRefusedAfterANewBucketIsSetUp() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        val seen = s.gate.cancels()
        s.destination = "cloud:b"
        assertEquals(BackupEndings.RunAfter.RETRY_REFUSED, endRun(s, seen, AtomicBoolean(false), "cloud:a"))
        assertEquals(0, s.queue.size())
        // The same run, as a worker of the new bucket would ask: accepted.
        assertEquals(BackupEndings.RunAfter.RETRY_QUEUED, endRun(s, s.gate.cancels(), AtomicBoolean(false), "cloud:b"))
        assertEquals(listOf("cloud:b" to 2L), s.queue.waiting)
    }

    @Test
    fun stopUsingAndAChosenDriveCancelTheRetryThatWaitsAndOneThatIsAskedForLater() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        val seen = s.gate.cancels()
        assertEquals(BackupEndings.RunAfter.RETRY_QUEUED, endRun(s, seen, AtomicBoolean(false), "cloud:a"))
        // The destination was forgotten: the config is changed first, the cancel comes after it.
        s.destination = null
        s.cancelRetries()
        assertEquals(0, s.queue.size())
        // A run that began before it and is still ending asks late: refused, the old count does not matter.
        assertEquals(BackupEndings.RunAfter.RETRY_REFUSED, endRun(s, seen, AtomicBoolean(false), "cloud:a"))
        assertEquals(0, s.queue.size())
    }

    @Test
    fun aRunThatStartsAfterTheStopIsNotHeldBackByIt() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        s.stop()
        val seen = s.gate.cancels()
        assertEquals("a run the user started after the Stop retries like any other", BackupEndings.RunAfter.RETRY_QUEUED, endRun(s, seen, AtomicBoolean(false), "cloud:a"))
        assertEquals(1, s.queue.size())
    }

    @Test
    fun whenTheStopAndTheRetryRaceOnTwoThreadsNothingIsLeftQueuedOnceBothAreDone() {
        repeat(400) {
            val s = FakeScheduler(FakeQueue(), "cloud:a")
            val stopped = AtomicBoolean(false)
            s.queue.running.add(stopped)
            val seen = s.gate.cancels()
            val go = CountDownLatch(1)
            val worker = Thread { go.await(); endRun(s, seen, stopped, "cloud:a") }
            val user = Thread { go.await(); s.stop() }
            worker.start(); user.start()
            go.countDown()
            worker.join(); user.join()
            assertEquals("round $it: a retry survived the Stop", 0, s.queue.size())
        }
    }

    @Test
    fun theRunsEndingIsNeverRetriedWhenItWasNotForTheBucketOrWhenTheDestinationChangedUnderIt() {
        val s = FakeScheduler(FakeQueue(), "cloud:a")
        var asked = false
        fun ask(m: Long): Boolean { asked = true; return s.retryIn(m, "cloud:a", s.gate.cancels()) }
        assertEquals(BackupEndings.RunAfter.SHOW, BackupEndings.afterRun(noBucket, retryIn = null, changed = false, stopped = false, queue = ::ask))
        assertEquals("the changed destination is not retried", BackupEndings.RunAfter.SHOW, BackupEndings.afterRun(noBucket, retryIn = 2, changed = true, stopped = false, queue = ::ask))
        assertEquals(BackupEndings.RunAfter.STOPPED, BackupEndings.afterRun(BackupResult(BackupEnd.Stopped, 1, 0, 0, 0, 0), retryIn = null, changed = false, stopped = false, queue = ::ask))
        assertFalse(asked)
    }

    @Test
    fun onlyARetryThatHasNotStartedIsTheOneThePageCallsAWaitForTheBucket() {
        val retry = setOf(BackupScheduler.TAG, BackupScheduler.TAG_RETRY)
        fun work(state: WorkInfo.State, tags: Set<String>, attempts: Int, at: Long) = BackupScheduler.RetryWork(state, tags, attempts, at)
        assertEquals(5_000L, BackupScheduler.retryAtOf(listOf(work(WorkInfo.State.ENQUEUED, retry, 0, 5_000))))
        assertEquals(
            "it reached the bucket and WorkManager's own back-off queued it again: that is not a wait for the bucket",
            0L, BackupScheduler.retryAtOf(listOf(work(WorkInfo.State.ENQUEUED, retry, 1, 9_000))),
        )
        assertEquals("work that waits for the network only", 0L, BackupScheduler.retryAtOf(listOf(work(WorkInfo.State.ENQUEUED, setOf(BackupScheduler.TAG), 0, 5_000))))
        assertEquals("a running retry", 0L, BackupScheduler.retryAtOf(listOf(work(WorkInfo.State.RUNNING, retry, 0, 5_000))))
        assertEquals("nothing queued", 0L, BackupScheduler.retryAtOf(emptyList()))
        assertEquals("a request WorkManager has no time for", 0L, BackupScheduler.retryAtOf(listOf(work(WorkInfo.State.ENQUEUED, retry, 0, Long.MAX_VALUE))))
        assertEquals(
            "the soonest of the waits that count",
            4_000L, BackupScheduler.retryAtOf(listOf(work(WorkInfo.State.ENQUEUED, retry, 2, 1_000), work(WorkInfo.State.ENQUEUED, retry, 0, 7_000), work(WorkInfo.State.ENQUEUED, retry, 0, 4_000))),
        )
    }

    @Test
    fun theStateOfTheWorkCarriesTheNextStartAndOnlyWhileNothingRuns() {
        // WorkManager cannot run in a unit test: the wiring of the state is read from the source (the function it calls is pinned below).
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val state = worker.substringAfter("fun state(context: Context): Flow<BackupWorkState>").substringBefore("/** What the page needs of a piece of work")
        assertTrue(state.contains("val startsAt = if (running != null) 0L else startsAtOf(work)"))
        assertTrue(state.contains("startsAtMs = startsAt,"))
    }

    @Test
    fun theNextStartIsTheEarliestTimeOfWorkThatWaitsWhateverItsTagAndAttemptCount() {
        val retry = setOf(BackupScheduler.TAG, BackupScheduler.TAG_RETRY)
        val plain = setOf(BackupScheduler.TAG)
        fun work(state: WorkInfo.State, tags: Set<String>, attempts: Int, at: Long) = BackupScheduler.RetryWork(state, tags, attempts, at)
        assertEquals("a slice the system ended: queued again after its back-off", 9_000L, BackupScheduler.startsAtOf(listOf(work(WorkInfo.State.ENQUEUED, plain, 3, 9_000))))
        assertEquals("the soonest of the waiting ones", 4_000L, BackupScheduler.startsAtOf(listOf(work(WorkInfo.State.ENQUEUED, plain, 1, 9_000), work(WorkInfo.State.ENQUEUED, retry, 0, 4_000))))
        assertEquals("work that runs, is over or is blocked waits for no time", 0L, BackupScheduler.startsAtOf(listOf(work(WorkInfo.State.RUNNING, plain, 1, 9_000), work(WorkInfo.State.SUCCEEDED, plain, 1, 9_000), work(WorkInfo.State.BLOCKED, plain, 0, 9_000))))
        assertEquals("a time WorkManager does not have", 0L, BackupScheduler.startsAtOf(listOf(work(WorkInfo.State.ENQUEUED, plain, 0, Long.MAX_VALUE))))
        assertEquals(0L, BackupScheduler.startsAtOf(emptyList()))
    }

    @Test
    fun theRetryLineIsDrawnAgainAtEachMinuteAndWhenItsTimePasses() {
        val now = 1_000_000L
        assertEquals("4 minutes left: the count changes in one", 60_000L, com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetryRedrawMs(now + 240_000, now))
        assertEquals("90 seconds left (says 2 minutes): says a minute in 30 s", 30_000L, com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetryRedrawMs(now + 90_000, now))
        assertEquals("20 seconds left (a minute): the line goes in 20 s", 20_000L, com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetryRedrawMs(now + 20_000, now))
        assertEquals(1L, com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetryRedrawMs(now + 1, now))
        assertNull("its time has come", com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetryRedrawMs(now, now))
        assertNull("no retry waits", com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetryRedrawMs(0, now))
        // At each of the moments it names, the text is not the one drawn before it.
        var at = now
        val end = now + 200_000
        var text = com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetry(end, at)
        while (true) {
            val wait = com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetryRedrawMs(end, at) ?: break
            at += wait
            val next = com.markfoundry.gallery.ui.backup.BackupPageText.cloudRetry(end, at)
            assertTrue("at $at the line must change from $text", next != text)
            text = next
        }
        assertNull("the line is gone when the time has come", text)
    }

    @Test
    fun turningTheMobileSwitchOffRefusesTheMobileRunsRetryAndNoOtherRuns() {
        val all = RetryGate()
        val own = RetryGate()
        val seen = all.cancels()
        val ownSeen = own.cancels()
        var queued = 0
        // The switch is turned off while a Wi-Fi run and a mobile run's ending are both about to ask for a retry.
        own.cancelling { }
        assertTrue("the Wi-Fi run keeps its retry: the switch is no Stop", all.enqueue(seen, "t", { "t" }) { queued++ })
        assertFalse("the mobile run's own is refused", all.enqueueWith(seen, own, ownSeen, "t", { "t" }) { queued++ })
        assertEquals(1, queued)
        // A Stop refuses the mobile run's retry as it does every other.
        val stopped = RetryGate()
        val quiet = RetryGate()
        val before = stopped.cancels()
        stopped.cancelling { }
        assertFalse(stopped.enqueueWith(before, quiet, quiet.cancels(), "t", { "t" }) { queued++ })
        // So does a change of destination; and with neither it is queued.
        assertFalse(RetryGate().enqueueWith(0, RetryGate(), 0, "t", { "other" }) { queued++ })
        assertTrue(RetryGate().enqueueWith(0, RetryGate(), 0, "t", { "t" }) { queued++ })
        assertEquals(2, queued)
        assertTrue("two gates, not one under two names", BackupScheduler.retryGate !== BackupScheduler.mobileGate)
        val worker = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        assertTrue(worker.contains("val mobileCancelsAtStart = BackupScheduler.mobileCancelsSeen()"))
    }
}
