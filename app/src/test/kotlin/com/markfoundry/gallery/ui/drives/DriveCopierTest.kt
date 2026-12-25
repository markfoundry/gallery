package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.data.drive.DriveCopy
import com.markfoundry.gallery.data.drive.DriveEntry
import com.markfoundry.gallery.data.drive.DriveKind
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The copy loop itself, with the phone's library and the drive replaced by fakes. */
class DriveCopierTest {
    private fun photo(n: Int, size: Long = 100) = DriveEntry("1234-ABCD:DCIM/IMG_$n.jpg", "IMG_$n.jpg", "image/jpeg", size, 1_000L * n, DriveKind.PHOTO)

    private fun video(n: Int) = DriveEntry("1234-ABCD:DCIM/CLIP_$n.mp4", "CLIP_$n.mp4", "video/mp4", 5_000, 1_000L * n, DriveKind.VIDEO)

    private class Phone(val already: List<DriveCopy.PhoneFile> = emptyList(), val failing: Set<String> = emptySet()) : PhoneLibrary {
        val written = mutableListOf<String>()
        val foldersTried = mutableListOf<List<String>>()
        var whileReading: (String) -> Unit = {}
        var afterWrite: (String) -> Unit = {}

        override fun onPhone(folderName: String) = already

        override fun insert(entry: DriveEntry, folders: List<String>, source: () -> InputStream?): Boolean {
            foldersTried += folders
            if (entry.name in failing) return false
            val input = source() ?: return false
            return try {
                val buffer = ByteArray(10)
                var total = 0L
                input.use {
                    while (true) {
                        whileReading(entry.name)
                        val n = it.read(buffer)
                        if (n < 0) break
                        total += n
                    }
                }
                if (entry.sizeBytes >= 0 && total != entry.sizeBytes) false else written.add(entry.name).also { afterWrite(entry.name) }
            } catch (e: IOException) {
                false
            }
        }
    }

    private fun drive(entry: DriveEntry): InputStream = ByteArrayInputStream(ByteArray(entry.sizeBytes.toInt()))

    private fun copy(phone: PhoneLibrary, selected: List<DriveEntry>, stopped: () -> Boolean = { false }, tally: CopyTally = CopyTally(), progress: (Int, Int) -> Unit = { _, _ -> }) =
        runBlocking { DriveCopier.copy(phone, ::drive, "Goa trip", selected, stopped, progress, tally) }

    @Test
    fun everyPhotoAndVideoIsCopiedIntoTheFolderNamedLikeTheDriveFolder() {
        val phone = Phone()
        val out = copy(phone, listOf(photo(1), video(2), photo(3)))
        assertEquals(CopyOutcome(3, 0, 0, "Pictures/Goa trip/", false), out)
        assertEquals(listOf("IMG_1.jpg", "CLIP_2.mp4", "IMG_3.jpg"), phone.written)
        assertEquals("a video may fall back to Movies", listOf("Pictures/Goa trip/", "Movies/Goa trip/"), phone.foldersTried[1])
    }

    @Test
    fun filesAlreadyOnThePhoneAreSkippedNotCopiedAgain() {
        val phone = Phone(already = listOf(DriveCopy.PhoneFile("Pictures/Goa trip/", "IMG_1.jpg", 100)))
        val out = copy(phone, listOf(photo(1), photo(2)))
        assertEquals(1, out.copied)
        assertEquals(1, out.skipped)
        assertEquals(listOf("IMG_2.jpg"), phone.written)
    }

    @Test
    fun aFileThatCannotBeCopiedIsCountedAndTheOthersGoOn() {
        val phone = Phone(failing = setOf("IMG_2.jpg"))
        val out = copy(phone, listOf(photo(1), photo(2), photo(3)))
        assertEquals(2, out.copied)
        assertEquals(1, out.failed)
        assertFalse(out.stopped)
    }

    @Test
    fun aFileOfTheWrongLengthIsAFailureNotACopy() {
        val short = photo(1, size = 100).copy(sizeBytes = 200)
        // The drive gives 200 bytes (drive() reads the entry's size), the phone expects it too: make the library disagree.
        val phone = Phone()
        val out = runBlocking { DriveCopier.copy(phone, { ByteArrayInputStream(ByteArray(150)) }, "Goa trip", listOf(short), { false }, { _, _ -> }) }
        assertEquals(0, out.copied)
        assertEquals(1, out.failed)
    }

    @Test
    fun aStopBetweenFilesEndsTheCopyWithWhatWasDone() {
        val phone = Phone()
        var stop = false
        phone.afterWrite = { if (it == "IMG_1.jpg") stop = true }
        val out = copy(phone, listOf(photo(1), photo(2), photo(3)), stopped = { stop })
        assertTrue(out.stopped)
        assertEquals(1, out.copied)
        assertEquals(listOf("IMG_1.jpg"), phone.written)
    }

    @Test
    fun aStopWhileAFileIsBeingReadCutsItAndCountsNeitherCopiedNorFailed() {
        val phone = Phone()
        var stop = false
        phone.whileReading = { if (it == "IMG_2.jpg") stop = true }
        val tally = CopyTally()
        val out = copy(phone, listOf(photo(1), photo(2), photo(3)), stopped = { stop }, tally = tally)
        assertTrue(out.stopped)
        assertEquals(1, out.copied)
        assertEquals(0, out.failed)
        assertEquals(listOf("IMG_1.jpg"), phone.written)
    }

    @Test
    fun progressTellsHowFarItIs() {
        val seen = mutableListOf<Pair<Int, Int>>()
        copy(Phone(), listOf(photo(1), photo(2)), progress = { d, t -> seen += d to t })
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), seen)
    }

    @Test
    fun aCancelledCopyStillSaysWhatItDoneThroughItsTally() = runBlocking<Unit> {
        val phone = Phone()
        val second = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        phone.whileReading = {
            if (it == "IMG_2.jpg") {
                second.complete(Unit)
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
        val tally = CopyTally()
        val job = launch { DriveCopier.copy(phone, ::drive, "Goa trip", listOf(photo(1), photo(2), photo(3)), { false }, { _, _ -> }, tally) }
        withTimeout(5_000) { second.await() }
        job.cancel()
        release.countDown()
        withTimeout(5_000) { job.join() }
        assertEquals(1, tally.copied)
        assertEquals(0, tally.failed)
        assertEquals(listOf("IMG_1.jpg"), phone.written)
    }
}
