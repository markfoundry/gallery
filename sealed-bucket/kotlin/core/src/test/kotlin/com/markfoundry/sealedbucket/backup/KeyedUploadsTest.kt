package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.backup.cloud.CloudFull
import com.markfoundry.sealedbucket.backup.cloud.CloudUnavailable
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** How the run's thread decides the end of a run whose uploads run at once (docs/CLOUD_BACKUP.md 13.11), with a scripted destination and copy. */
class KeyedUploadsTest {
    private val phone = MemoryPhone()

    /** A destination that only answers what the coordinator asks of it; each test scripts [there] and the copy. */
    private class Scripted(override val uploadsAtOnce: Int, var there: (BackupSource) -> Boolean = { false }) : KeyedTarget {
        val halts = CopyOnWriteArrayList<Boolean>()
        val halted = CountDownLatch(1)
        override val id = "scripted"
        override val keepsModifiedTime = false

        override fun freeBytes(): Long? = null

        override fun list(dir: List<String>) = emptyList<TargetEntry>()

        override fun open(dir: List<String>, entry: TargetEntry): InputStream? = null

        override fun startFile(dir: List<String>, tempName: String): TargetFile = error("files go by their source")

        override fun startFile(source: BackupSource): TargetFile = error("the test copies")

        override fun delete(dir: List<String>, name: String) = false

        override fun alreadyHas(source: BackupSource) = there(source)

        override fun pathFor(source: BackupSource) = "o/${source.mediaId}"

        override fun halt(on: Boolean) {
            halts += on
            if (on) halted.countDown()
        }
    }

    private val recorded = CopyOnWriteArrayList<Long>()
    private val left = CopyOnWriteArrayList<Long>()
    private val tally = Tally()

    private fun uploads(target: KeyedTarget, control: BackupControl = BackupControl(), copy: (BackupSource, BackupControl) -> Attempt) =
        KeyedUploads(target, control, tally, { _, _ -> }, { s, shared, _, _ -> copy(s, shared) }, { recorded += it.mediaId }, { left += it.mediaId }, chunk = 16, pollMs = 20)

    private fun await(latch: CountDownLatch) = assertTrue(latch.await(10, TimeUnit.SECONDS))

    @Test
    fun theFirstEndDecidesAndWhatHaltingTheOthersMadeOfThemDoesNot() {
        val target = Scripted(2)
        val both = CountDownLatch(2)
        target.there = { s ->
            both.countDown()
            // The second file is being looked for when the first one ends the run: the halt cuts its request short.
            if (s.mediaId == 2L) {
                await(target.halted)
                throw InterruptedIOException("stopped")
            }
            false
        }
        try {
            uploads(target) { _, _ ->
                await(both)
                throw CloudUnavailable(CloudWhy.NOT_ALLOWED)
            }.run(listOf(phone.add(1), phone.add(2)))
            fail("the run should have ended")
        } catch (e: CloudUnavailable) {
            assertEquals("a withdrawn consent, not a stop", CloudWhy.NOT_ALLOWED, e.why)
        }
        assertEquals(listOf(true, false), target.halts)
    }

    @Test
    fun aFaultThatIsNoEndOfARunIsPassedOnEvenAfterAStop() {
        val target = Scripted(2)
        val both = CountDownLatch(2)
        try {
            uploads(target) { s, _ ->
                both.countDown()
                await(both)
                if (s.mediaId == 1L) return@uploads Attempt.Stopped
                await(target.halted)
                throw IllegalStateException("a bug")
            }.run(listOf(phone.add(1), phone.add(2)))
            fail("the bug should have been passed on")
        } catch (e: IllegalStateException) {
            assertEquals("a bug", e.message)
        }
    }

    @Test
    fun aFileThatFinishesAfterTheEndIsStillCountedAndRecorded() {
        val target = Scripted(2)
        val both = CountDownLatch(2)
        try {
            uploads(target) { s, _ ->
                both.countDown()
                await(both)
                if (s.mediaId == 1L) throw CloudFull()
                // Its commit was done when the bucket said it was full: the file is there.
                await(target.halted)
                Attempt.Copied(100)
            }.run(listOf(phone.add(1), phone.add(2)))
            fail("a full bucket ends the run")
        } catch (_: CloudFull) {
        }
        assertEquals(1, tally.copied)
        assertEquals(100L, tally.bytes)
        assertEquals(listOf(2L), recorded)
    }

    @Test
    fun aFaultOnTheRunsOwnThreadStillWaitsForEveryUploadAndRecordsWhatFinished() {
        val target = Scripted(2)
        val both = CountDownLatch(2)
        var reports = 0
        val uploads = KeyedUploads(
            target, BackupControl(), tally,
            report = { _, _ -> if (reports++ == 0) throw IllegalStateException("the page went away") },
            copy = { s, _, _, _ ->
                both.countDown()
                await(both)
                // The second file is still uploading when the run's own thread fails; it finishes once halted.
                if (s.mediaId == 2L) await(target.halted)
                Attempt.Copied(10)
            },
            record = { recorded += it.mediaId }, leaveAlone = { left += it.mediaId }, chunk = 16, pollMs = 20,
        )
        try {
            uploads.run(listOf(phone.add(1), phone.add(2)))
            fail("the fault should have been passed on")
        } catch (e: IllegalStateException) {
            assertEquals("the page went away", e.message)
        }
        assertEquals("the file that finished after the fault is recorded too", listOf(1L, 2L), recorded)
        assertEquals(2, tally.copied)
        assertEquals(listOf(true, false), target.halts)
    }

    @Test
    fun runReturnsOnlyOnceEveryUploadHasEndedAndLiftsTheHaltAfterThem() {
        val target = Scripted(3)
        val going = AtomicInteger()
        val all = CountDownLatch(3)
        val end = uploads(target) { s, shared ->
            going.incrementAndGet()
            all.countDown()
            await(all)
            if (s.mediaId != 1L) {
                await(target.halted)
                // An upload that is halted ends at its next chunk.
                assertTrue(shared.stop())
                assertEquals("not lifted while an upload runs", listOf(true), target.halts.toList())
            }
            going.decrementAndGet()
            Attempt.Stopped
        }.run((1L..5L).map { phone.add(it) })
        assertEquals(BackupEnd.Stopped, end)
        assertEquals(0, going.get())
        assertEquals(listOf(true, false), target.halts)
        assertEquals("the files in flight are not counted, the others never started", 0, tally.done)
    }

    @Test
    fun anInterruptOfTheRunsThreadEndsEveryUploadAndIsPassedOnOnceTheyHaveEnded() {
        val target = Scripted(3)
        val going = AtomicInteger()
        val all = CountDownLatch(3)
        var thrown: Throwable? = null
        val run = Thread {
            try {
                uploads(target) { s, _ ->
                    going.incrementAndGet()
                    all.countDown()
                    await(all)
                    await(target.halted)
                    going.decrementAndGet()
                    // The first one's commit was done when the halt came.
                    if (s.mediaId == 1L) Attempt.Copied(10) else Attempt.Stopped
                }.run((1L..5L).map { phone.add(it) })
            } catch (t: Throwable) {
                thrown = t
            }
        }
        run.start()
        await(all)
        run.interrupt()
        run.join(10_000)
        assertTrue("passed on, got $thrown", thrown is InterruptedException)
        assertEquals("every upload had ended", 0, going.get())
        assertEquals(listOf(1L), recorded)
        assertEquals(1, tally.done)
        assertEquals(listOf(true, false), target.halts)
    }

    @Test
    fun aThreadThatCannotBeMadeEndsTheRunWithoutWaitingForAnAnswerFromIt() {
        val target = Scripted(2)
        var made = 0
        val threads = ThreadFactory { r -> if (++made == 2) throw OutOfMemoryError("no thread") else Thread(r).apply { isDaemon = true } }
        var thrown: Throwable? = null
        val run = Thread {
            try {
                KeyedUploads(
                    target, BackupControl(), tally, { _, _ -> },
                    copy = { _, _, _, _ ->
                        await(target.halted)
                        Attempt.Copied(10)
                    },
                    record = { recorded += it.mediaId }, leaveAlone = { left += it.mediaId }, chunk = 16, pollMs = 20, threads = threads,
                ).run(listOf(phone.add(1), phone.add(2)))
            } catch (t: Throwable) {
                thrown = t
            }
        }.apply { isDaemon = true }
        run.start()
        run.join(10_000)
        assertFalse("the run ended", run.isAlive)
        assertTrue("passed on, got $thrown", thrown is OutOfMemoryError)
        assertEquals("the upload that had a thread finished and is recorded", listOf(1L), recorded)
        assertEquals(listOf(true, false), target.halts)
    }

    /**
     * Runs nine files with [allowed] as the host's limit; counts the most that were in flight while [wide] said the limit was lifted. The first
     * [together] files that start while it is lifted wait for each other (up to 5 s), so a slow machine cannot make the wide phase look narrower.
     */
    private fun peaks(target: Scripted, allowed: () -> Int, wide: () -> Boolean, together: Int = 0): Pair<Int, Int> {
        val running = AtomicInteger()
        val narrowPeak = AtomicInteger()
        val widePeak = AtomicInteger()
        val barrier = CountDownLatch(together)
        val end = uploads(target, BackupControl(uploadsAllowed = allowed)) { _, _ ->
            val now = running.incrementAndGet()
            val isWide = wide()
            (if (isWide) widePeak else narrowPeak).accumulateAndGet(now) { a, b -> maxOf(a, b) }
            if (isWide) {
                barrier.countDown()
                barrier.await(5, TimeUnit.SECONDS)
            } else {
                Thread.sleep(40)
            }
            // The peak is read again once the others of the phase are in: an upload that began before them is not the last to count.
            (if (isWide) widePeak else narrowPeak).accumulateAndGet(running.get()) { a, b -> maxOf(a, b) }
            running.decrementAndGet()
            Attempt.Copied(1)
        }.run((1L..9L).map { phone.add(it) })
        assertEquals(BackupEnd.Complete, end)
        assertEquals("every file was copied", (1L..9L).toList(), recorded.sorted())
        return narrowPeak.get() to widePeak.get()
    }

    @Test
    fun theHostCanNarrowTheUploadsAtOnceAndLetThemGoBackUpWhenItEnds() {
        // The target allows three; the host says one until three files are done, then lifts it.
        val (narrow, wide) = peaks(Scripted(3), allowed = { if (recorded.size >= 3) 3 else 1 }, wide = { recorded.size >= 3 }, together = 3)
        assertEquals("one at a time while the host narrows it", 1, narrow)
        assertEquals("the full three again once it does not", 3, wide)
    }

    @Test
    fun theHostNeverRaisesTheTargetsOwnCount() {
        assertEquals("a limit over the target's own changes nothing", 2, peaks(Scripted(2), allowed = { 99 }, wide = { true }, together = 2).second)
    }

    @Test
    fun aLimitOfNoneSlowsTheRunToOneAtATimeAndDoesNotEndItWithFilesUntouched() {
        // peaks() checks that the run was Complete and every file was copied.
        assertEquals(1, peaks(Scripted(3), allowed = { 0 }, wide = { false }).first)
    }

    @Test
    fun aNegativeLimitIsOneToo() {
        assertEquals(1, peaks(Scripted(3), allowed = { -4 }, wide = { false }).first)
    }

    /**
     * [files] files, the first held in flight by the test. The host's limit is 1 until [lifted] is set, then [after]. The test lifts it while
     * the first file runs, waits for many looks of the run's thread (its poll is 20 ms), and returns the files that started by then; [release] then ends the first.
     */
    private fun startedWhileTheLimitWasLifted(target: Scripted, control: (() -> Int) -> BackupControl, files: Int, after: Int = 3): Pair<List<Long>, BackupEnd> {
        val lifted = AtomicBoolean(false)
        val started = CopyOnWriteArrayList<Long>()
        val first = CountDownLatch(1)
        val release = CountDownLatch(1)
        var end: BackupEnd? = null
        var thrown: Throwable? = null
        val run = Thread {
            try {
                end = uploads(target, control { if (lifted.get()) after else 1 }) { s, _ ->
                    started += s.mediaId
                    if (s.mediaId == 1L) {
                        first.countDown()
                        await(release)
                    }
                    Attempt.Copied(1)
                }.run((1L..files.toLong()).map { phone.add(it) })
            } catch (t: Throwable) {
                thrown = t
            }
        }.apply { isDaemon = true }
        run.start()
        await(first)
        lifted.set(true)
        Thread.sleep(300)
        val whileItRan = started.toList()
        release.countDown()
        run.join(10_000)
        assertFalse("the run ended", run.isAlive)
        assertEquals(null, thrown)
        return whileItRan to checkNotNull(end)
    }

    @Test
    fun aLimitLiftedWhileAFileRunsStartsNothingUntilTheNextFileEnds() {
        // Every file start came after the pacer's check at a file end; a limit that goes up between two file ends is not such a check.
        val (whileItRan, end) = startedWhileTheLimitWasLifted(Scripted(3), { limit -> BackupControl(uploadsAllowed = limit) }, files = 5)
        assertEquals("nothing started while the first file was still in flight", listOf(1L), whileItRan)
        assertEquals(BackupEnd.Complete, end)
        assertEquals("the limit went up at the first file's end, and every file was copied", (1L..5L).toList(), recorded.sorted())
    }

    @Test
    fun aLimitLiftedWhileThePhoneSaysPauseNeverStartsAFileAndAPauseThatEndsUploadsEndsTheRun() {
        val (whileItRan, end) = startedWhileTheLimitWasLifted(Scripted(3), { limit -> BackupControl(uploadsAllowed = limit, between = { false }, pausedFor = { PauseKind.END_UPLOADS }) }, files = 5)
        assertEquals(listOf(1L), whileItRan)
        assertEquals(BackupEnd.Stopped, end)
        assertEquals("only the file in flight was copied", listOf(1L), recorded.toList())
        assertEquals(1, tally.done)
    }

    @Test
    fun aLimitLiftedWhileABatteryPauseHoldsStartsNoFileAndTheOneInFlightFinishes() {
        val (whileItRan, end) = startedWhileTheLimitWasLifted(Scripted(3), { limit -> BackupControl(uploadsAllowed = limit, between = { false }, pausedFor = { PauseKind.LET_UPLOADS_FINISH }) }, files = 5)
        assertEquals(listOf(1L), whileItRan)
        assertEquals(BackupEnd.Stopped, end)
        assertEquals(listOf(1L), recorded.toList())
    }

    /** Runs [files] files whose copies wait for [hold]; once [started] files are in flight the test calls [then], waits for the run's thread, and releases them. */
    private class Gated(val target: Scripted, val files: Int) {
        val started = CopyOnWriteArrayList<Long>()
        val hold = CountDownLatch(1)
        var end: BackupEnd? = null
        var thrown: Throwable? = null
    }

    private fun gatedRun(g: Gated, control: BackupControl, inFlight: Int, then: () -> Unit, releaseAfterMs: Long, copy: (BackupSource) -> Attempt): Gated {
        val up = CountDownLatch(inFlight)
        val run = Thread {
            try {
                g.end = uploads(g.target, control) { s, _ ->
                    g.started += s.mediaId
                    up.countDown()
                    copy(s)
                }.run((1L..g.files.toLong()).map { phone.add(it) })
            } catch (t: Throwable) {
                g.thrown = t
            }
        }.apply { isDaemon = true }
        run.start()
        await(up)
        then()
        Thread.sleep(releaseAfterMs)
        g.hold.countDown()
        run.join(10_000)
        assertFalse("the run ended", run.isAlive)
        assertEquals(null, g.thrown)
        return g
    }

    @Test
    fun aPauseTheHostCannotWaitForEndsTheRunAtOnceAndHaltsTheUploadsWithoutAFileEnding() {
        val pauses = CopyOnWriteArrayList<PauseKind?>()
        val notes = object : BackupRunNotes {
            override fun paused(kind: PauseKind?, held: Boolean) {
                pauses += kind
            }
        }
        val urgent = AtomicBoolean(false)
        val target = Scripted(3)
        val g = Gated(target, files = 6)
        // The three copies wait for the halt, which only the urgent pause can bring: no file ends before it.
        gatedRun(g, BackupControl(urgentPause = { if (urgent.get()) PauseKind.END_UPLOADS else null }, notes = notes), inFlight = 3, then = { urgent.set(true) }, releaseAfterMs = 0) {
            await(target.halted)
            Attempt.Stopped
        }
        assertEquals(BackupEnd.Stopped, g.end)
        assertEquals("no file started after it", listOf(1L, 2L, 3L), g.started.sorted())
        assertEquals(listOf(PauseKind.END_UPLOADS), pauses.toList())
        assertEquals(listOf(true, false), target.halts)
    }

    @Test
    fun aPauseThatLetsTheUploadsFinishStartsNoFileAtOnceAndDoesNotHaltThem() {
        val urgent = AtomicBoolean(false)
        val target = Scripted(3)
        val g = Gated(target, files = 6)
        gatedRun(g, BackupControl(urgentPause = { if (urgent.get()) PauseKind.LET_UPLOADS_FINISH else null }), inFlight = 3, then = { urgent.set(true) }, releaseAfterMs = 300) {
            await(g.hold)
            Attempt.Copied(1)
        }
        assertEquals(BackupEnd.Stopped, g.end)
        assertEquals("the three in flight finished, none started after the pause", listOf(1L, 2L, 3L), g.started.sorted())
        assertEquals(listOf(1L, 2L, 3L), recorded.sorted())
        assertTrue("nothing was halted", target.halts.isEmpty())
    }

    /**
     * Four files on three slots: the first ends at once and the pacer says to leave the phone alone for the battery (the uploads in flight finish),
     * the other two are long (they wait for the halt or for the test). Once that pause is on record the host answers [answer] to the urgent check.
     */
    private fun batteryThenUrgent(target: Scripted, answer: PauseKind, pauses: CopyOnWriteArrayList<PauseKind?>, releaseAfterMs: Long): Gated {
        val urgent = AtomicReference<PauseKind?>(null)
        val batterySeen = CountDownLatch(1)
        val notes = object : BackupRunNotes {
            override fun paused(kind: PauseKind?, held: Boolean) {
                pauses += kind
                if (kind == PauseKind.LET_UPLOADS_FINISH) batterySeen.countDown()
            }
        }
        val g = Gated(target, files = 4)
        val control = BackupControl(between = { false }, pausedFor = { PauseKind.LET_UPLOADS_FINISH }, urgentPause = { urgent.get() }, notes = notes)
        return gatedRun(g, control, inFlight = 3, then = { await(batterySeen); urgent.set(answer) }, releaseAfterMs = releaseAfterMs) { s ->
            if (s.mediaId != 1L) {
                // A long upload: it ends when the run halts it, or when the test lets it go.
                target.halted.await(5, TimeUnit.SECONDS)
                g.hold.await(5, TimeUnit.SECONDS)
            }
            Attempt.Copied(1)
        }
    }

    @Test
    fun aMemoryShortageEndsTheUploadsThatABatteryPauseLeftToFinish() {
        val pauses = CopyOnWriteArrayList<PauseKind?>()
        val target = Scripted(3)
        val g = batteryThenUrgent(target, PauseKind.END_UPLOADS, pauses, releaseAfterMs = 0)
        assertEquals(BackupEnd.Stopped, g.end)
        assertEquals("the battery's pause, then the memory's", listOf(PauseKind.LET_UPLOADS_FINISH, PauseKind.END_UPLOADS), pauses.toList())
        assertEquals("the uploads in flight were halted, not left to run to their end", listOf(true, false), target.halts)
        assertEquals("no file started after the pauses", listOf(1L, 2L, 3L), g.started.sorted())
    }

    @Test
    fun aRepeatedLetThemFinishWhilePausedIsNotALineEverySecond() {
        val pauses = CopyOnWriteArrayList<PauseKind?>()
        val target = Scripted(3)
        val g = batteryThenUrgent(target, PauseKind.LET_UPLOADS_FINISH, pauses, releaseAfterMs = 300)
        assertEquals(BackupEnd.Stopped, g.end)
        assertEquals("one line for the pause, however often the host says the same", listOf(PauseKind.LET_UPLOADS_FINISH), pauses.toList())
        assertTrue("nothing was halted", target.halts.isEmpty())
        assertEquals(listOf(1L, 2L, 3L), recorded.sorted())
    }

    @Test
    fun aPauseTheHostCannotWaitForIsNotAskedOnceEveryFileHasStarted() {
        val urgent = AtomicBoolean(false)
        val target = Scripted(3)
        val g = Gated(target, files = 2)
        gatedRun(g, BackupControl(urgentPause = { if (urgent.get()) PauseKind.END_UPLOADS else null }), inFlight = 2, then = { urgent.set(true) }, releaseAfterMs = 300) {
            await(g.hold)
            Attempt.Copied(1)
        }
        assertEquals("the last files in flight are left to finish: nothing is waiting to start", BackupEnd.Complete, g.end)
        assertEquals(listOf(1L, 2L), recorded.sorted())
    }

    @Test
    fun theLogIsToldWhenTheLimitChangesAndNotWhenItDoesNot() {
        val limits = CopyOnWriteArrayList<Pair<Int, Int>>()
        val notes = object : BackupRunNotes {
            override fun uploadsLimit(allowed: Int, usual: Int) {
                limits += allowed to usual
            }
        }
        // One at a time from the start; the host lifts it, and the run goes up at the end of the second file.
        val end = uploads(Scripted(3), BackupControl(uploadsAllowed = { if (recorded.size >= 2) 3 else 1 }, notes = notes)) { _, _ -> Attempt.Copied(1) }
            .run((1L..6L).map { phone.add(it) })
        assertEquals(BackupEnd.Complete, end)
        assertEquals(listOf(1 to 3, 3 to 3), limits.toList())
        limits.clear()
        recorded.clear()
        uploads(Scripted(3), BackupControl(notes = notes)) { _, _ -> Attempt.Copied(1) }.run((11L..16L).map { phone.add(it) })
        assertTrue("a limit that never changes says nothing", limits.isEmpty())
    }

    @Test
    fun thePacerIsAskedAfterEveryFileButTheLast() {
        var asked = 0
        val end = uploads(Scripted(2), BackupControl(between = { asked++ < 10 })) { _, _ -> Attempt.Copied(10) }.run((1L..4L).map { phone.add(it) })
        assertEquals(BackupEnd.Complete, end)
        assertEquals(3, asked)
        assertEquals(4, tally.copied)
    }

    @Test
    fun aPacerThatSaysToLeaveThePhoneAloneEndsTheRunAtThatFile() {
        val target = Scripted(1)
        val end = uploads(target, BackupControl(between = { false }, pausedFor = { PauseKind.LET_UPLOADS_FINISH })) { _, _ -> Attempt.Copied(10) }.run((1L..4L).map { phone.add(it) })
        assertEquals(BackupEnd.Stopped, end)
        assertEquals(1, tally.done)
        assertEquals("nothing was in flight to halt", emptyList<Boolean>(), target.halts)
    }

    @Test
    fun aPauseThatLetsUploadsFinishLetsTheOnesInFlightFinishAndAnyOtherEndsThem() {
        for (kind in PauseKind.entries + null) {
            recorded.clear()
            val target = Scripted(2)
            val asked = CountDownLatch(1)
            val started = CopyOnWriteArrayList<Long>()
            val finishes = kind == PauseKind.LET_UPLOADS_FINISH
            val end = KeyedUploads(
                target, BackupControl(between = { asked.countDown(); false }, pausedFor = { kind }), Tally(), { _, _ -> },
                copy = { s, shared, _, _ ->
                    started += s.mediaId
                    // The second file is half way up when the pacer is asked after the first.
                    if (s.mediaId == 2L) {
                        await(asked)
                        if (!finishes) await(target.halted)
                    }
                    if (shared.stop()) Attempt.Stopped else Attempt.Copied(10)
                },
                record = { recorded += it.mediaId }, leaveAlone = {}, chunk = 16, pollMs = 20,
            ).run((1L..4L).map { phone.add(it) })
            assertEquals("$kind", BackupEnd.Stopped, end)
            assertEquals("$kind: no file started after the pause", setOf(1L, 2L), started.toSet())
            if (finishes) {
                assertEquals("$kind: the one in flight finished", listOf(1L, 2L), recorded)
                assertEquals("$kind: nothing was halted", emptyList<Boolean>(), target.halts)
            } else {
                assertEquals("$kind: the one in flight was ended", listOf(1L), recorded)
                assertEquals("$kind", listOf(true, false), target.halts)
            }
        }
    }

    @Test
    fun aPacerThatSaysNoForAStopOrTheVaultHoldStillEndsTheUploadsInFlight() {
        for (byHold in listOf(false, true)) {
            recorded.clear()
            val target = Scripted(2)
            var ended = false
            val control = BackupControl(
                stop = { !byHold && ended },
                hold = { byHold && ended },
                between = {
                    ended = true
                    false
                },
            )
            val end = KeyedUploads(
                target, control, Tally(), { _, _ -> },
                copy = { s, _, _, _ ->
                    if (s.mediaId == 2L) {
                        await(target.halted)
                        if (byHold) Attempt.Held else Attempt.Stopped
                    } else {
                        Attempt.Copied(10)
                    }
                },
                record = { recorded += it.mediaId }, leaveAlone = {}, chunk = 16, pollMs = 20,
            ).run((1L..3L).map { phone.add(it) })
            assertEquals(if (byHold) BackupEnd.Held else BackupEnd.Stopped, end)
            assertEquals(listOf(1L), recorded)
            assertEquals(listOf(true, false), target.halts)
        }
    }

    @Test
    fun aFileFoundInTheBucketIsRecordedAndNotCopied() {
        val copies = AtomicInteger()
        val end = uploads(Scripted(2) { it.mediaId == 2L }) { _, _ ->
            copies.incrementAndGet()
            Attempt.Copied(10)
        }.run((1L..3L).map { phone.add(it) })
        assertEquals(BackupEnd.Complete, end)
        assertEquals(2, copies.get())
        assertEquals(1, tally.already)
        assertEquals(2, tally.copied)
        assertEquals(setOf(1L, 2L, 3L), recorded.toSet())
    }

    @Test
    fun oneAtATimeAFileAsBigAsOneThatWasTooBigIsLeftAloneWithoutATry() {
        val tried = CopyOnWriteArrayList<Long>()
        val sources = listOf(phone.add(1, size = 500), phone.add(2, size = 700), phone.add(3, size = 100))
        uploads(Scripted(1)) { s, _ ->
            tried += s.mediaId
            if (s.sizeBytes >= 500) Attempt.TooBig else Attempt.Copied(s.sizeBytes)
        }.run(sources)
        assertEquals(listOf(1L, 3L), tried)
        assertEquals(listOf(1L, 2L), left)
        assertEquals(1, tally.copied)
    }
}
