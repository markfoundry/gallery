package com.markfoundry.gallery.backup.cloud.removal

import com.markfoundry.gallery.SourceScan
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A destination that is being forgotten is not run against: the work that applies deletes is told to stop and waited for before anything of
 * the destination is cleared, and nothing that opens the saved requests starts until the forget is over. The gate itself, then who uses it.
 */
class DeleteRunGateTest {
    @Test
    fun aHoldWaitsForTheRunThatIsInsideAndTellsItToStop() {
        val gate = DeleteRunGate()
        assertTrue(gate.enter())
        assertFalse(gate.closing)
        val told = CountDownLatch(1)
        val left = AtomicBoolean()
        val run = thread {
            // The run sees the stop at its next step, and then leaves.
            told.await(10, TimeUnit.SECONDS)
            assertTrue("a run inside is told", gate.closing)
            Thread.sleep(200)
            left.set(true)
            gate.exit()
        }
        val idle = gate.hold(10_000) { told.countDown() }
        assertTrue(idle)
        assertTrue("the hold came back only after the run had left", left.get())
        run.join()
        gate.release()
        assertFalse(gate.closing)
    }

    @Test
    fun nothingGoesInWhileAForgetHoldsTheGateAndEverythingDoesAfter() {
        val gate = DeleteRunGate()
        var stops = 0
        assertTrue("nothing inside: no wait", gate.hold(0) { stops++ })
        assertEquals("the work is cancelled even when no run is seen inside", 1, stops)
        assertFalse(gate.enter())
        assertEquals("refused", gate.within({ "refused" }) { "ran" })
        gate.release()
        assertEquals("ran", gate.within({ "refused" }) { "ran" })
        assertTrue("and it left again", gate.hold(0) {})
        gate.release()
        // A release with no hold changes nothing.
        gate.release()
        assertTrue(gate.enter())
        gate.exit()
    }

    @Test
    fun aRunThatDoesNotLeaveIsNotWaitedForForEverAndStaysShutOutUntilTheRelease() {
        val gate = DeleteRunGate()
        assertTrue(gate.enter())
        assertFalse("it did not leave in time", gate.hold(50) {})
        assertFalse("a second run cannot start meanwhile", gate.enter())
        gate.exit()
        gate.release()
        assertTrue(gate.enter())
        gate.exit()
    }

    private fun code(path: String) = SourceScan.code(SourceScan.files().first { it.first == path }.second)

    private fun body(text: String, signature: String): String {
        val at = text.indexOf(signature)
        assertTrue(signature, at >= 0)
        return text.substring(at, SourceScan.close(text, text.indexOf('{', text.indexOf(')', at))) + 1)
    }

    private fun assertInOrder(text: String, order: List<String>) {
        val at = order.map { text.indexOf(it) }
        assertTrue("each is there: ${order.zip(at)}", at.all { it >= 0 })
        assertTrue("in order: ${order.zip(at)}", at.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun stopUsingStopsTheDeleteWorkAndWaitsForItBeforeAnythingIsCleared() {
        val stores = code("backup/cloud/CloudStores.kt")
        // Stop using: held before the ledger's rows, the keys and the files go; one that did not stop forgets nothing; released whatever happened.
        val forget = body(stores, "fun forgetNow(context: Context, targetId: String?)")
        assertInOrder(
            forget,
            listOf(
                "if (!RestoreScheduler.stopAndWait(app)) return ForgetEnd.RESTORE_RUNNING",
                "try {",
                "if (!CloudDeleteScheduler.stopAndHold(app)) return ForgetEnd.DELETE_RUNNING",
                "BackupStores.ledger(app).clear(it)",
                "CloudSession.phoneRepository(app).forgetKeys()",
                "clearLocal(app)",
                "} finally {",
                "CloudDeleteScheduler.release()",
            ),
        )
        assertEquals(1, Regex("""stopAndHold\(""").findAll(forget).count())
        // A new destination: the same hold around the files that go.
        assertInOrder(body(stores, "fun forgetLocal(context: Context)"), listOf("try {", "CloudDeleteScheduler.stopAndHold(app)", "clearLocal(app)", "} finally {", "CloudDeleteScheduler.release()"))
        // The page says why nothing was forgotten, in words of its own.
        assertTrue(code("ui/backup/BackupEntry.kt").contains("CloudStores.ForgetEnd.DELETE_RUNNING -> CloudText.DELETE_DID_NOT_STOP"))

        val worker = code("backup/cloud/removal/CloudDeleteWorker.kt")
        // The hold cancels the unique work, shuts the gate and waits.
        val hold = body(worker, "fun stopAndHold(context: Context)")
        assertInOrder(hold, listOf("gate.hold(STOP_WAIT_MS)", "WorkManager.getInstance(app).cancelUniqueWork(UNIQUE).result.get()"))
        // The work goes in through the gate before it opens anything of the destination, and a run inside stops when the gate is held.
        val run = body(worker, "private fun run(app: Context)")
        assertInOrder(run, listOf("gate.within(", "val repository = CloudSession.phoneRepository(app)", "CloudDeleteStatus.notes(app, repository)", "isStopped || gate.closing", "CloudDeleteRun.once("))
        // And so does every request of a screen.
        val phone = code("backup/cloud/removal/PhoneCloudDeletes.kt")
        assertTrue(phone.contains("gate = CloudDeleteScheduler.gate,"))
        assertInOrder(phone.substring(phone.indexOf("fun <T> withWriter(")), listOf("gate.within(", "open()"))
    }

    @Test
    fun theDeleteWorkIsAskedForWhenARestoreEndsAsItIsWhenABackupDoes() {
        // The card says a delete waits for "the backup or restore" to finish: both ends ask for the work.
        val restore = code("backup/cloud/restore/RestoreWorker.kt")
        assertInOrder(restore.substring(restore.indexOf("job.runIn(")), listOf("} finally {", "CloudDeleteScheduler.ask(app)", "RestoreScheduler.inside.exit()"))
        assertEquals(1, Regex(Regex.escape("CloudDeleteScheduler.ask(app)")).findAll(restore).count())
        assertTrue(code("backup/BackupWorker.kt").contains("if (cloud != null) CloudDeleteScheduler.ask(app)"))
    }
}
