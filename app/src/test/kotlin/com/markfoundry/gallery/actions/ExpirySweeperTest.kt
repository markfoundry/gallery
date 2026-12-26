package com.markfoundry.gallery.actions

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The timer that deletes each kept original an hour after it was made: it waits for a busy photo instead of skipping it, and goes on to the next. */
class ExpirySweeperTest {
    private val dir = Files.createTempDirectory("expiry").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The clock the backups read: real time plus a jump, so a note made before the jump ends a moment after it. */
    @Volatile
    private var jump = 0L
    private val clockReads = AtomicInteger()

    /** The next read of the clock throws once (a photo whose original cannot be handled, whatever the user the tests run as). */
    private val clockFailsOnce = AtomicBoolean(false)
    private fun clock(): Long {
        clockReads.incrementAndGet()
        if (clockFailsOnce.compareAndSet(true, false)) throw IllegalStateException("the clock failed")
        return System.currentTimeMillis() + jump
    }
    private val backups = OriginalBackups(File(dir, "originals")) { clock() }

    /** An hour less 300 ms passes. */
    private fun almostAnHourLater() {
        jump = OriginalBackups.KEEP_MS - 300
    }

    @After
    fun cleanUp() {
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun kept(id: Long) {
        backups.prepare(id)!!.writeBytes(ByteArray(10) { it.toByte() })
        val fp = Fingerprint.of(backups.pendingFile(id))
        backups.begin(BackupNote(id, false, "image/jpeg", "a.jpg", "DCIM/", fp, fp, BackupState.WRITING, 0))
        backups.keep(id)
    }

    /** A keep the app died in: the pending copy is the kept file and the note still says WRITING. */
    private fun interruptedKeep(id: Long) {
        kept(id)
        backups.begin(backups.note(id)!!)
    }

    @Test
    fun anInterruptedKeepGoesWhenItsHourEndsToo() = runBlocking {
        interruptedKeep(3)
        assertTrue("a write note that holds the original starts the timer", ExpirySweeper(scope, ::clock, graceMs = 10).arm(backups))
        almostAnHourLater()
        withTimeout(10_000) { while (backups.keptFile(3).exists()) delay(20) }
        assertFalse(backups.keptFile(3).exists())
        assertNull(backups.note(3))
    }

    @Test
    fun anOriginalThatCannotBeRemovedIsTriedAgainLaterNotEveryFewSeconds() = runBlocking {
        // A keep that was interrupted whose kept file is not what the note names: nothing settles it, and it stays due.
        interruptedKeep(4)
        backups.keptFile(4).writeBytes(byteArrayOf(9, 9, 9))
        jump = OriginalBackups.KEEP_MS + 1_000
        val looks = AtomicInteger()
        ExpirySweeper(scope, { looks.incrementAndGet(); clock() }, graceMs = 10, stuckRetryMs = 400).arm(backups)
        val before = clockReads.get()
        delay(1_300)
        assertTrue("it stays due", backups.keptFile(4).exists() && backups.nextExpiryMs() != null)
        assertTrue("about one look at once and one every 400 ms, not one every 10 ms: ${looks.get()}", looks.get() in 1..8)
        // Every sweep of the folder reads the clock of the notes: a loop with no wait at all would read it thousands of times.
        assertTrue("the folder is swept a few times, not in a busy loop: ${clockReads.get() - before} reads", clockReads.get() - before < 200)
    }

    @Test
    fun aPhotoWhoseOriginalCannotBeReadDoesNotStopTheSweepOfTheOthers() = runBlocking {
        interruptedKeep(3)
        kept(4)
        jump = OriginalBackups.KEEP_MS + 1_000
        // The first photo of the sweep (3) fails on its first read of the clock; the second (4) is swept as usual.
        clockFailsOnce.set(true)
        ExpirySweeper.sweepOnce(backups)
        assertFalse("the other original goes", backups.keptFile(4).exists())
        assertTrue("the one that failed stays for a later try", backups.keptFile(3).exists())
    }

    @Test
    fun aSweepThatIsCancelledWhileItWaitsForAPhotoIsCancelledNotSwallowed() = runBlocking {
        kept(8)
        kept(9)
        jump = OriginalBackups.KEEP_MS + 1_000
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(8) { inside.complete(Unit); release.await() } }
        withTimeout(10_000) { inside.await() }
        var returned = false
        val sweep = launch(Dispatchers.Default) {
            ExpirySweeper.sweepOnce(backups)
            returned = true
        }
        delay(300)
        sweep.cancel()
        sweep.join()
        release.complete(Unit)
        holder.join()
        assertFalse("the cancel reaches the caller: a sweep does not go on as if nothing happened", returned)
        assertTrue("a cancelled sweep deletes nothing more", backups.keptFile(9).exists())
    }

    @Test
    fun aJobThatIsStoppedPassesTheStopOnInsteadOfSchedulingItselfAgain() = runBlocking {
        kept(8)
        kept(9)
        jump = OriginalBackups.KEEP_MS + 1_000
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(8) { inside.complete(Unit); release.await() } }
        withTimeout(10_000) { inside.await() }
        var returned = false
        val job = launch(Dispatchers.Default) {
            ExpirySweeper.sweepForJob(backups, clock())
            returned = true
        }
        delay(300)
        job.cancel()
        job.join()
        release.complete(Unit)
        holder.join()
        assertFalse("a stopped job does not carry on to schedule the next one", returned)
    }

    @Test
    fun aJobReportsWhetherAnOriginalIsStillDueAfterItsSweep() = runBlocking {
        kept(4)
        jump = OriginalBackups.KEEP_MS + 1_000
        assertFalse("the original is gone", ExpirySweeper.sweepForJob(backups, clock()))
        jump = 0
        interruptedKeep(5)
        backups.keptFile(5).writeBytes(byteArrayOf(9, 9, 9))
        jump = OriginalBackups.KEEP_MS + 1_000
        assertTrue("one nothing can settle is still due", ExpirySweeper.sweepForJob(backups, clock()))
    }

    @Test
    fun aWriteNoteWithoutItsPendingCopyThatKeepsNothingIsNotOnTheTimer() {
        kept(5)
        val note = backups.note(5)!!
        backups.begin(note.copy(older = note, keep = false))
        assertNull("nothing it holds is the earlier original of a pending copy", backups.nextExpiryMs())
    }

    @Test
    fun theTimersScopeLogsAFailureInsteadOfHandingItToTheThread() = runBlocking {
        val reached = CopyOnWriteArrayList<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> reached += e }
        try {
            val timer = ExpirySweeper.processScope()
            timer.launch { throw IllegalStateException("a failure nobody handles") }.join()
            delay(100)
            assertTrue("an exception nobody handles ends the app: $reached", reached.isEmpty())
            timer.cancel()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun withNothingKeptThereIsNothingToWaitFor() {
        assertNull(backups.nextExpiryMs())
        assertFalse("nothing is started for nothing kept", ExpirySweeper(scope, ::clock, graceMs = 10).arm(backups))
    }

    @Test
    fun armingWithAKeptOriginalStartsTheTimer() {
        kept(5)
        assertTrue(ExpirySweeper(scope, ::clock, graceMs = 10).arm(backups))
    }

    @Test
    fun oneSweepDeletesOnlyWhatIsPastItsHour() = runBlocking {
        kept(6)
        ExpirySweeper.sweepOnce(backups)
        assertTrue("not yet an hour old", backups.keptFile(6).isFile)
        almostAnHourLater()
        delay(400)
        ExpirySweeper.sweepOnce(backups)
        assertFalse(backups.keptFile(6).exists())
    }

    @Test
    fun aKeptOriginalGoesWhenItsHourEnds() = runBlocking {
        kept(1)
        almostAnHourLater()
        assertTrue(backups.keptFile(1).isFile)
        ExpirySweeper(scope, ::clock, graceMs = 10).arm(backups)
        withTimeout(10_000) { while (backups.keptFile(1).exists()) delay(20) }
        assertFalse(backups.keptFile(1).exists())
    }

    @Test
    fun aPhotoAnotherWriteHoldsGoesAsSoonAsTheWriteLetsGo() = runBlocking {
        kept(2)
        almostAnHourLater()
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(2) { inside.complete(Unit); release.await() } }
        withTimeout(10_000) { inside.await() }
        ExpirySweeper(scope, ::clock, graceMs = 10).arm(backups)
        delay(1_200)
        // The hour ended while the write held the photo: the original is still there (nothing deletes it under a write)...
        assertTrue(backups.keptFile(2).exists())
        release.complete(Unit)
        holder.join()
        // ... and goes as soon as the write lets go, with no later wake-up needed.
        withTimeout(10_000) { while (backups.keptFile(2).exists()) delay(20) }
        assertFalse(backups.keptFile(2).exists())
    }
}
