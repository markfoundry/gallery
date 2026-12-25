package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.data.drive.DriveCopy
import com.markfoundry.gallery.data.drive.DriveCopyRequest
import com.markfoundry.gallery.data.drive.DriveEntry
import com.markfoundry.gallery.data.drive.DriveKind
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Copy to phone" belongs to the app, not to the folder screen: nothing here is tied to a screen at all. The job runs the
 * real [DriveCopier] over a fake phone library, so what the screens are told is what a copy really did.
 */
class DriveCopyJobTest {
    private fun photo(n: Int) = DriveEntry("1234-ABCD:DCIM/IMG_$n.jpg", "IMG_$n.jpg", "image/jpeg", 100, 1_000L * n, DriveKind.PHOTO)

    private class Phone(val already: List<DriveCopy.PhoneFile> = emptyList(), val onWrite: (String) -> Unit = {}) : PhoneLibrary {
        val written = mutableListOf<String>()

        override fun onPhone(folderName: String) = already

        override fun insert(entry: DriveEntry, folders: List<String>, source: () -> InputStream?): Boolean {
            val input = source() ?: return false
            return try {
                onWrite(entry.name)
                input.use { it.readBytes() }
                written.add(entry.name)
            } catch (e: IOException) {
                false
            }
        }
    }

    private fun run(selected: List<DriveEntry>, phone: PhoneLibrary, onCancelled: () -> CopyOutcome? = { null }, tally: CopyTally = CopyTally()) = runBlocking {
        DriveCopyJob.execute(selected.size, onCancelled) { stopped, progress ->
            DriveCopier.copy(phone, { ByteArrayInputStream(ByteArray(it.sizeBytes.toInt())) }, "Trips", selected, stopped, progress, tally)
        }
    }

    @After
    fun clean() {
        DriveCopyJob.resultShown()
    }

    @Test
    fun aCopyRunsWithNoScreenAndLeavesItsResultForTheNextOne() {
        val phone = Phone()
        run(listOf(photo(1), photo(2), photo(3)), phone)
        assertNull(DriveCopyJob.state.value)
        assertEquals("Copied 3 files to Pictures/Trips", DriveCopyJob.result.value)
        assertEquals(3, phone.written.size)
        DriveCopyJob.resultShown()
        assertNull(DriveCopyJob.result.value)
    }

    @Test
    fun theStateFollowsTheCopyFileByFile() = runBlocking<Unit> {
        val seen = mutableListOf<CopyState?>()
        val phone = Phone(onWrite = { seen += DriveCopyJob.state.value })
        run(listOf(photo(1), photo(2)), phone)
        assertEquals(listOf(CopyState(0, 2), CopyState(1, 2)), seen)
    }

    @Test
    fun filesAlreadyOnThePhoneAreToldInTheResult() {
        val phone = Phone(already = listOf(DriveCopy.PhoneFile("Pictures/Trips/", "IMG_1.jpg", 100)))
        run(listOf(photo(1), photo(2)), phone)
        assertEquals("Copied 1 file to Pictures/Trips, 1 was already there", DriveCopyJob.result.value)
    }

    @Test
    fun stopReachesTheCopyAsAStopRequestAndTheResultSaysStopped() {
        val phone = Phone(onWrite = { if (it == "IMG_2.jpg") DriveCopyJob.stop() })
        run(listOf(photo(1), photo(2), photo(3)), phone)
        assertEquals("Stopped. Copied 1 file to Pictures/Trips", DriveCopyJob.result.value)
        assertEquals(listOf("IMG_1.jpg"), phone.written)
        assertNull("a stopped copy frees the job", DriveCopyJob.state.value)
    }

    @Test
    fun aCopyThatIsCancelledUnderItStillSaysWhatItDid() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val tally = CopyTally()
        val job = launch {
            DriveCopyJob.execute(3, onCancelled = { tally.outcome("Pictures/Trips/", stopped = true) }) { stopped, progress ->
                DriveCopier.copy(
                    Phone(onWrite = { if (it == "IMG_2.jpg") { gate.complete(Unit); Thread.sleep(200) } }),
                    { ByteArrayInputStream(ByteArray(100)) }, "Trips", listOf(photo(1), photo(2), photo(3)), stopped, progress, tally,
                )
            }
        }
        withTimeout(5_000) { gate.await() }
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertEquals("Stopped. Copied 1 file to Pictures/Trips", DriveCopyJob.result.value)
        assertNull(DriveCopyJob.state.value)
    }

    @Test
    fun aCopyTheSystemStoppedSaysNothingBecauseTheWorkRunsAgain() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val job = launch {
            DriveCopyJob.execute(3, onCancelled = { CopyOutcome(1, 0, 0, "Pictures/Trips/", true) }, willRetry = { true }) { _, _ ->
                gate.complete(Unit)
                delay(60_000)
                CopyOutcome(3, 0, 0, "Pictures/Trips/", false)
            }
        }
        withTimeout(5_000) { gate.await() }
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertNull("not \"Stopped\": the copy is about to go on", DriveCopyJob.result.value)
        assertNull(DriveCopyJob.state.value)
    }

    private class Queue(val busy: Boolean = false, val fails: Boolean = false) : CopyQueue {
        var queued: DriveCopyRequest? = null

        override fun busy() = busy

        override fun enqueue(request: DriveCopyRequest) {
            if (fails) throw IllegalStateException("no work manager")
            queued = request
        }
    }

    @Test
    fun aCopyThatIsStillGoingIsNotHiddenWhenAnotherIsAskedFor() {
        // The system started the earlier one again after the app was closed: its card stays, and the new press is told so.
        assertTrue(DriveCopyJob.claim(2))
        val queue = Queue(busy = true)
        DriveCopyJob.handOver(queue, "tree", "Trips", listOf(photo(1), photo(2)))
        assertEquals(CopyState(0, 2), DriveCopyJob.state.value)
        assertEquals("A copy is still going. Try again when it is done.", DriveCopyJob.result.value)
        assertNull("nothing new was queued", queue.queued)
        // The going copy shows its own progress over the claim, whether or not it had begun.
        runBlocking { DriveCopyJob.execute(5) { _, progress -> progress(2, 5); CopyOutcome(5, 0, 0, "Pictures/Trips/", false) } }
        assertNull(DriveCopyJob.state.value)
    }

    @Test
    fun aHandOverThatWorkManagerRefusesFreesTheJobAndSaysSo() {
        assertTrue(DriveCopyJob.claim(2))
        DriveCopyJob.handOver(Queue(fails = true), "tree", "Trips", listOf(photo(1), photo(2)))
        assertNull(DriveCopyJob.state.value)
        assertEquals("Could not copy 2 files", DriveCopyJob.result.value)
    }

    @Test
    fun aHandOverQueuesTheRequestOnce() {
        assertTrue(DriveCopyJob.claim(1))
        val queue = Queue()
        DriveCopyJob.handOver(queue, "tree", "Trips", listOf(photo(1)))
        assertEquals(listOf("IMG_1.jpg"), queue.queued!!.entries.map { it.name })
        assertEquals("the card stays until the work reports", CopyState(0, 1), DriveCopyJob.state.value)
        runBlocking { DriveCopyJob.execute(1) { _, _ -> CopyOutcome(1, 0, 0, "Pictures/Trips/", false) } }
    }

    @Test
    fun aCopyThatThrowsStillFreesTheJob() {
        runBlocking { DriveCopyJob.execute(2) { _, _ -> error("boom") } }
        assertEquals("Could not copy 2 files", DriveCopyJob.result.value)
        assertNull(DriveCopyJob.state.value)
    }

    @Test
    fun theJobIsFreeForTheNextCopyAfterEachEnding() {
        run(listOf(photo(1)), Phone())
        run(listOf(photo(2)), Phone())
        assertEquals("Copied 1 file to Pictures/Trips", DriveCopyJob.result.value)
    }
}
