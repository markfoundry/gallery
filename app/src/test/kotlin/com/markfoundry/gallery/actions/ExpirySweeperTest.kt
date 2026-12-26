package com.markfoundry.gallery.actions

import java.io.File
import java.nio.file.Files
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
    private fun clock() = System.currentTimeMillis() + jump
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
        delay(1_300)
        assertTrue("it stays due", backups.keptFile(4).exists() && backups.nextExpiryMs() != null)
        assertTrue("about one look at once and one every 400 ms, not one every 10 ms: ${looks.get()}", looks.get() in 1..8)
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
