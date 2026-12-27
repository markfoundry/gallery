package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Write to the file" and "Save a copy with this date" for one photo and for a selection (owner request 12-25). */
class FileDatesTest {
    private val dir = Files.createTempDirectory("dates").toFile()
    private val zone = ZoneId.of("Asia/Kolkata")
    private val newMs = 1_766_000_000_000L

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** The library: each original a file, a DATE_TAKEN per item, and the system's dialog. */
    private inner class Phone : DatePort {
        val files = HashMap<Long, File>()
        val taken = HashMap<Long, Long?>()
        override var canManage = true
        var answer: (List<MediaItem>) -> Boolean? = { true }
        val asks = ArrayList<Int>()
        var granted = false
        val refusedIds = HashSet<Long>()
        val failIds = HashSet<Long>()
        var libraryRefuses = false
        val inserted = ArrayList<Pair<NewCopy, ByteArray>>()
        var rewrites = 0
        private var n = 0

        fun add(item: MediaItem, bytes: ByteArray? = DateFixtures.jpeg()): MediaItem {
            if (bytes != null) files[item.id] = File(dir, "${item.id}.bin").apply { writeBytes(bytes) }
            taken[item.id] = item.takenMs
            return item
        }

        private fun mayWrite(item: MediaItem) = (canManage || granted) && item.id !in refusedIds

        override suspend fun ask(items: List<MediaItem>): Boolean? {
            asks += items.size
            val a = answer(items)
            if (a == true) {
                granted = true
                refusedIds -= items.map { it.id }.toSet()
            }
            return a
        }

        override fun temp(): File = File(dir, "temp-${n++}")
        override fun copyOriginal(item: MediaItem, to: File): Boolean = files[item.id]?.copyTo(to, overwrite = true) != null
        /**
         * ExifInterface's read, as far as the dates go: a file with DateTimeOriginal and no DateTime reports the first as the second too
         * (exifinterface 1.4.2, checked against the real one in ExifDatePatchTest).
         */
        override fun readTags(file: File): Map<String, String> {
            val own = FileSource(file).use { ExifDatePatch.read(it) }
            val original = own[ExifDateTags.ORIGINAL]
            return if (original != null && ExifDateTags.DATE_TIME !in own) own + (ExifDateTags.DATE_TIME to original) else own
        }

        /** ExifInterface's rewrite, as far as the dates go: a new EXIF block holding the merged tags, a made-up DateTime included (the file's length moves). */
        override fun rewriteTags(file: File, tags: Map<String, String?>): Boolean {
            rewrites++
            val merged = LinkedHashMap(readTags(file))
            for ((k, v) in tags) if (v == null) merged.remove(k) else merged[k] = v
            file.writeBytes(DateFixtures.jpeg(merged, dateCount = 20))
            return true
        }

        override fun pixelKey(file: File, mime: String): String? = FileSource(file).use { JpegOrientation.pixelHash(it) }

        /** What the last write said it was made from. */
        val basedOn = HashMap<Long, Fingerprint>()

        override suspend fun replace(item: MediaItem, file: File, basedOn: Fingerprint): ReplaceOutcome {
            this.basedOn[item.id] = basedOn
            if (!mayWrite(item)) return ReplaceOutcome.NeedsAccess
            if (item.id in failIds) return ReplaceOutcome.Failed(ReplaceProblem.RESTORED)
            file.copyTo(files.getValue(item.id), overwrite = true)
            return ReplaceOutcome.Replaced(item, undoable = false)
        }

        override fun dateTaken(item: MediaItem): Long? = taken[item.id]

        override fun setDateTaken(item: MediaItem, ms: Long?): Boolean {
            if (!mayWrite(item)) throw SecurityException("needs the dialog")
            if (libraryRefuses) return false
            taken[item.id] = ms
            return true
        }

        override fun insertCopy(item: MediaItem, file: File, name: String, ms: Long): NewCopy {
            val copy = NewCopy(10_000L + inserted.size, item.isVideo, name, item.relativePath, file.length())
            inserted += copy to file.readBytes()
            return copy
        }

        fun tags(id: Long) = FileSource(files.getValue(id)).use { ExifDatePatch.read(it) }
    }

    private val phone = Phone()
    private val dates = FileDates(phone, Dispatchers.Unconfined)
    private fun jpeg(id: Long) = phone.add(testItem(id))
    private fun video(id: Long) = phone.add(testItem(id, isVideo = true), bytes = ByteArray(64) { it.toByte() })

    private fun write(items: List<MediaItem>, mode: DateSaveMode = DateSaveMode.WRITE_FILE, stop: () -> Boolean = { false }, progress: (Int) -> Unit = {}) =
        runBlocking { dates.write(items.map { it to newMs }, mode, zone, stop, progress) }

    @Test
    fun aDateWriteWaitsForAnotherWriteOfTheSamePhotoAndThenReadsTheFileAsItIsAfterIt() {
        val a = jpeg(1)
        // What a turn leaves in the file (the bytes after the picture are never touched by a date write, so this survives it).
        val turned = phone.files.getValue(1).readBytes().also { it[it.size - 1] = 99 }
        val result = runBlocking {
            val inside = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val turn = launch(Dispatchers.Default) { PhotoWriteLocks.withLock(1L) { inside.complete(Unit); release.await() } }
            withTimeout(10_000) { inside.await() }
            val write = async(Dispatchers.Default) { dates.write(listOf(a to newMs), DateSaveMode.WRITE_FILE, zone, { false }, {}) }
            delay(300)
            assertFalse("the date write waits for the turn", write.isCompleted)
            // The turn finishes: the file is no longer the one that was there when the date write was asked for.
            phone.files.getValue(1).writeBytes(turned)
            release.complete(Unit)
            turn.join()
            withTimeout(10_000) { write.await() }
        }
        assertEquals(listOf(a), result.written)
        assertEquals("the dates went into the turned file, not into bytes read before it", 99.toByte(), phone.files.getValue(1).readBytes().last())
    }

    @Test
    fun aDateWriteSaysWhichBytesItWasMadeFromSoAStaleOneIsRefused() {
        val a = jpeg(1)
        val read = phone.files.getValue(1).readBytes()
        write(listOf(a))
        assertEquals("the photo as it was read, before any tag was written into the copy", Fingerprint.of(read.inputStream()), phone.basedOn.getValue(1))
    }

    @Test
    fun aCameraJpegGetsItsDatesInPlaceAndUndoPutsTheFileBackByteForByte() {
        val a = jpeg(1)
        val b = jpeg(2)
        val before = phone.files.getValue(1).readBytes()
        val out = write(listOf(a, b))
        assertEquals(listOf(a, b), out.written)
        assertEquals(0, phone.rewrites)
        // In the camera's own offset (+01:00), not the phone's.
        val want = ExifDateTags.values(newMs, ZoneOffset.of("+01:00"))
        assertTrue(ExifDateTags.holds(phone.tags(1), want))
        assertEquals("IFD0's DateTime no longer says the old date", phone.tags(1)[ExifDateTags.ORIGINAL], phone.tags(1)[ExifDateTags.DATE_TIME])
        assertEquals("+01:00", phone.tags(1)[ExifDateTags.OFFSET])
        assertEquals(newMs, ExifDateTags.instant(phone.tags(2)))
        assertEquals(before.size, phone.files.getValue(1).length().toInt())
        val undone = runBlocking { dates.undo(out.undo, zone) }
        assertEquals(DateUndoOutcome(2, 0, emptyList()), undone)
        assertArrayEquals(before, phone.files.getValue(1).readBytes())
    }

    @Test
    fun aJpegWithoutOffsetsIsRewrittenAndUndoRemovesWhatItAdded() {
        val bare = DateFixtures.CAMERA.filterKeys { !it.startsWith("Offset") }
        val a = phone.add(testItem(1), DateFixtures.jpeg(bare))
        val out = write(listOf(a))
        assertEquals(1, phone.rewrites)
        assertTrue(ExifDateTags.holds(phone.tags(1), ExifDateTags.values(newMs, zone).filterKeys { it in bare || it == ExifDateTags.OFFSET_ORIGINAL }))
        assertEquals("only the offset Android needs is added", null, phone.tags(1)[ExifDateTags.OFFSET_DIGITIZED])
        runBlocking { dates.undo(out.undo, zone) }
        assertEquals(bare, phone.tags(1))
    }

    @Test
    fun aJpegWithoutSomeOfTheDateTagsIsChangedInPlaceWithoutThemAndUndoPutsItBackByteForByte() {
        // Some cameras write no DateTime offset or no CreateDate offset: the tags the file has are written in place, none is added.
        val some = DateFixtures.CAMERA.filterKeys { it != ExifDateTags.OFFSET_DIGITIZED && it != ExifDateTags.OFFSET }
        val a = phone.add(testItem(1), DateFixtures.jpeg(some))
        val before = phone.files.getValue(1).readBytes()
        val out = write(listOf(a))
        assertEquals(listOf(a), out.written)
        assertEquals("changed in place, not rewritten", 0, phone.rewrites)
        assertEquals(some.keys, phone.tags(1).keys)
        assertEquals(newMs, ExifDateTags.instant(phone.tags(1)))
        assertEquals(phone.tags(1)[ExifDateTags.ORIGINAL], phone.tags(1)[ExifDateTags.DATE_TIME])
        assertEquals(before.size, phone.files.getValue(1).length().toInt())
        runBlocking { dates.undo(out.undo, zone) }
        assertArrayEquals("Undo is exact: the same tags, written back in place", before, phone.files.getValue(1).readBytes())
        assertEquals(0, phone.rewrites)
        // A copy with the date follows the same rule: the file's own tags, in place.
        write(listOf(a), mode = DateSaveMode.COPY)
        assertEquals(0, phone.rewrites)
        assertEquals(some.keys, ExifDatePatch.read(ArraySource(phone.inserted.single().second)).keys)
    }

    @Test
    fun aJpegWithoutDateTimeIsChangedInPlaceAndGainsNoneThoughTheReaderReportsOne() {
        // The reader reports DateTimeOriginal as DateTime for this file; the file has no DateTime entry to move, and gets none.
        val noDateTime = DateFixtures.CAMERA.filterKeys { it != ExifDateTags.DATE_TIME }
        val a = phone.add(testItem(1), DateFixtures.jpeg(noDateTime))
        val before = phone.files.getValue(1).readBytes()
        val out = write(listOf(a))
        assertEquals(listOf(a), out.written)
        assertEquals("changed in place, not rewritten", 0, phone.rewrites)
        assertEquals(noDateTime.keys, phone.tags(1).keys)
        runBlocking { dates.undo(out.undo, zone) }
        assertArrayEquals(before, phone.files.getValue(1).readBytes())
        write(listOf(a), mode = DateSaveMode.COPY)
        assertEquals(0, phone.rewrites)
        assertEquals(noDateTime.keys, ExifDatePatch.read(ArraySource(phone.inserted.single().second)).keys)
    }

    @Test
    fun aJpegWithoutDateTimeThatMustBeRewrittenGainsNoneAndNeitherDoesItsUndo() {
        // No offsets either: the write adds OffsetTimeOriginal, so the EXIF block is rewritten, and a rewrite writes in what the reader made up.
        val bare = DateFixtures.CAMERA.filterKeys { it == ExifDateTags.ORIGINAL || it == ExifDateTags.DIGITIZED }
        val a = phone.add(testItem(1), DateFixtures.jpeg(bare))
        val out = write(listOf(a))
        assertEquals(1, phone.rewrites)
        assertEquals(newMs, ExifDateTags.instant(phone.tags(1)))
        assertEquals("no DateTime, old or new, in the file", null, phone.tags(1)[ExifDateTags.DATE_TIME])
        runBlocking { dates.undo(out.undo, zone) }
        assertEquals(bare, phone.tags(1))
    }

    @Test
    fun aFileWithoutDateTimeOriginalGetsItAndItsUndoRemovesTheDateTimeTheReaderMakesUpFromIt() {
        // A WhatsApp photo or a stripped JPEG (and a PNG or WebP the same way): no date tags at all.
        val a = phone.add(testItem(1), DateFixtures.jpeg(emptyMap()))
        val out = write(listOf(a))
        assertEquals(setOf(ExifDateTags.ORIGINAL, ExifDateTags.OFFSET_ORIGINAL), phone.tags(1).keys)
        val undo = out.undo.single() as DateUndo.Tags
        assertEquals(
            "Undo names DateTime too, as it was (not there): for a PNG or WebP nothing else would keep the made-up one out",
            mapOf(ExifDateTags.ORIGINAL to null, ExifDateTags.OFFSET_ORIGINAL to null, ExifDateTags.DATE_TIME to null),
            undo.before,
        )
        runBlocking { dates.undo(out.undo, zone) }
        assertEquals(emptyMap<String, String>(), phone.tags(1))
    }

    @Test
    fun videosAndHeicChangeOnlyTheLibraryRowAndAStubbornLibraryKeepsTheDateInPhotos() {
        val v = video(3)
        val heic = phone.add(testItem(4).copy(mime = "image/heic"), bytes = ByteArray(64))
        val out = write(listOf(v, heic))
        assertEquals(2, out.libraryOnly)
        assertEquals(newMs, phone.taken[3])
        val old = testItem(3).takenMs
        runBlocking { dates.undo(out.undo, zone) }
        assertEquals(old, phone.taken[3])

        phone.libraryRefuses = true
        val kept = write(listOf(v))
        assertTrue(kept.written.isEmpty())
        assertEquals(listOf(v to newMs), kept.kept)
    }

    @Test
    fun withoutMediaManagementTheSystemIsAskedOnceForTheWholeSelection() {
        phone.canManage = false
        val items = listOf(jpeg(1), jpeg(2), video(3))
        phone.answer = { false }
        val no = write(items)
        assertEquals(listOf(3), phone.asks)
        assertEquals(3, no.declined)
        assertTrue(no.written.isEmpty())
        assertTrue(ExifDateTags.holds(phone.tags(1), DateFixtures.CAMERA))

        phone.asks.clear()
        phone.answer = { true }
        val yes = write(items)
        assertEquals(listOf(3), phone.asks)
        assertEquals(3, yes.written.size)
    }

    @Test
    fun aRequestTooBigForOneDialogIsAskedInGroupsNeverPerItem() {
        phone.canManage = false
        val items = (1L..501L).map { video(it) }
        phone.answer = { if (it.size > FolderTransfer.ASK_GROUP) null else true }
        val out = write(items)
        assertEquals(listOf(501, 500, 1), phone.asks)
        assertEquals(501, out.written.size)
    }

    @Test
    fun withMediaManagementTheItemsItRefusesAreAskedForTogetherAtTheEnd() {
        val items = listOf(jpeg(1), jpeg(2), jpeg(3))
        phone.refusedIds += setOf(1L, 3L)
        val out = write(items)
        assertEquals(listOf(2), phone.asks)
        assertEquals(setOf(1L, 2L, 3L), out.written.map { it.id }.toSet())
    }

    @Test
    fun cancelStopsBetweenItemsAndWhatWasDoneStaysDoneAndUndoable() {
        val items = (1L..5L).map { jpeg(it) }
        var seen = 0
        val out = write(items, stop = { seen >= 2 }, progress = { seen = it })
        assertTrue(out.stopped)
        assertEquals(2, out.written.size)
        assertEquals(2, out.undo.size)
        assertTrue(ExifDateTags.holds(phone.tags(3), DateFixtures.CAMERA))
    }

    @Test
    fun aFailedWriteIsCountedAndItsFileIsUntouched() {
        val a = jpeg(1)
        phone.failIds += 1L
        val before = phone.files.getValue(1).readBytes()
        val out = write(listOf(a))
        assertEquals(1, out.failed)
        assertTrue(out.undo.isEmpty())
        assertArrayEquals(before, phone.files.getValue(1).readBytes())
    }

    @Test
    fun aCopyCarriesTheDateAndTheOriginalKeepsItsOwn() {
        val a = jpeg(1)
        val v = video(2)
        val before = phone.files.getValue(1).readBytes()
        phone.canManage = false
        val out = write(listOf(a, v), mode = DateSaveMode.COPY)
        // Copies are the app's own: no dialog.
        assertTrue(phone.asks.isEmpty())
        assertArrayEquals(before, phone.files.getValue(1).readBytes())
        assertEquals(testItem(2).takenMs, phone.taken[2])
        assertEquals(listOf("IMG_1_copy.jpg", "IMG_2_copy.jpg"), out.copies.map { it.name })
        val copyTags = ExifDatePatch.read(ArraySource(phone.inserted[0].second))
        assertTrue(ExifDateTags.holds(copyTags, ExifDateTags.values(newMs, ZoneOffset.of("+01:00"))))
        // A type that keeps no date here: Photos keeps the copy's.
        assertEquals(listOf(out.copies[1] to newMs), out.copyDates)
        assertEquals(out.copies, runBlocking { dates.undo(out.undo, zone) }.copies)
    }

    @Test
    fun aWriteKeepsTheCamerasOwnOffsetSoTheWallClockMovesByTheShiftOnly() {
        // The camera wrote 18:42:05 at +01:00; the phone is at +05:30. Two days later is 16 Jul, 18:42:05, still +01:00.
        val a = jpeg(1)
        val shifted = ExifDateTags.instant(DateFixtures.CAMERA)!! + 2 * 86_400_000L
        runBlocking { dates.write(listOf(a to shifted), DateSaveMode.WRITE_FILE, zone) }
        assertEquals("2019:07:16 18:42:05", phone.tags(1)[ExifDateTags.ORIGINAL])
        assertEquals("+01:00", phone.tags(1)[ExifDateTags.OFFSET_ORIGINAL])
        runBlocking { dates.write(listOf(a to shifted), DateSaveMode.COPY, zone) }
        val copy = ExifDatePatch.read(ArraySource(phone.inserted.last().second))
        assertEquals("2019:07:16 18:42:05", copy[ExifDateTags.ORIGINAL])
        assertEquals("+01:00", copy[ExifDateTags.OFFSET_DIGITIZED])
    }

    @Test
    fun aFileThatAlreadyHoldsTheDateIsNotRewritten() {
        val a = phone.add(testItem(1), DateFixtures.jpeg(ExifDateTags.values(newMs, zone)))
        val out = write(listOf(a))
        assertEquals(listOf(a), out.written)
        assertTrue(out.undo.isEmpty())
        assertFalse(phone.rewrites > 0)
    }
}
