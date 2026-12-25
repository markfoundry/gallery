package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraDetail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraDetailsPassTest {
    private class MemoryStore : CameraDetailStore {
        val rows = HashMap<Long, CameraDetail>()
        var puts = 0
        override fun load(): Map<Long, CameraDetail> = HashMap(rows)
        override fun put(rows: Map<Long, CameraDetail>) {
            puts++
            this.rows += rows
        }
        override fun prune(keep: Set<Long>): Int = rows.keys.filter { it !in keep }.also { gone -> gone.forEach(rows::remove) }.size
        override fun count(): Int = rows.size
        override fun clear() = rows.clear()
        override fun sizeBytes(): Long = rows.size * 100L
    }

    private fun photo(id: Long, mime: String = "image/jpeg", modified: Long = 1_000, size: Long = 5_000) = MediaItem(
        id = id, isVideo = mime.startsWith("video"), mime = mime, name = "IMG_$id", takenMs = 1_700_000_000_000L - id * 1_000, dateSource = DateSource.TAKEN,
        sizeBytes = size, width = 1, height = 1, durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = false, modifiedSec = modified,
    )

    private val library = (1L..60L).map(::photo) + photo(100, "video/mp4") + photo(101, "image/gif")

    private class Reader(val failing: Set<Long> = emptySet(), val broken: Set<Long> = emptySet()) : CameraReader {
        val read = ArrayList<Long>()
        override fun read(item: MediaItem): CameraRead? {
            read += item.id
            return when (item.id) {
                in failing -> null
                in broken -> CameraRead(null, null, null)
                else -> CameraRead("Google", "Pixel ${item.id % 3}", "lens")
            }
        }
    }

    private fun run(pass: CameraDetailsPass, items: List<MediaItem> = library, stopAfterBatches: Int? = null): Pair<CameraDetailsPass.Outcome, List<CameraDetailsPass.Progress>> {
        val seen = ArrayList<CameraDetailsPass.Progress>()
        var batches = 0
        val outcome = runBlocking {
            pass.run(items, onProgress = { seen += it; batches++ }, active = { stopAfterBatches == null || batches < stopAfterBatches })
        }
        return outcome to seen
    }

    @Test
    fun onlyPhotosThatCanHoldExifAreEligibleVideosAndGifsAreNot() {
        val pass = CameraDetailsPass(MemoryStore(), Reader())
        assertEquals(60, pass.progress(library, emptyMap()).total)
    }

    @Test
    fun aFirstPassReadsEveryPhotoOnceInBatchesAndReportsProgress() {
        val store = MemoryStore()
        val reader = Reader()
        val (outcome, seen) = run(CameraDetailsPass(store, reader, batch = 25))
        assertEquals(CameraDetailsPass.Outcome.DONE, outcome)
        assertEquals(60, store.rows.size)
        assertEquals("one write per batch", 3, store.puts)
        assertEquals(60, reader.read.size)
        assertEquals(listOf(25, 50, 60), seen.map { it.done }.filter { it % 25 == 0 || it == 60 }.distinct())
        assertTrue(seen.all { it.total == 60 })
        assertEquals(60, seen.last().done)
    }

    @Test
    fun newestPhotosAreReadFirstSoTheCameraNamesAppearEarly() {
        val reader = Reader()
        run(CameraDetailsPass(MemoryStore(), reader, batch = 25), stopAfterBatches = 1)
        // The library list is newest first by id here (lower id is newer): the first batch is the first 25 of the list.
        assertEquals((1L..25L).toList(), reader.read)
    }

    @Test
    fun aStoppedPassKeepsWhatItReadAndTheNextOneContinuesWithTheRest() {
        val store = MemoryStore()
        val first = Reader()
        val (outcome, _) = run(CameraDetailsPass(store, first, batch = 25), stopAfterBatches = 2)
        assertEquals(CameraDetailsPass.Outcome.STOPPED, outcome)
        assertEquals(50, store.rows.size)

        val second = Reader()
        val (done, seen) = run(CameraDetailsPass(store, second, batch = 25))
        assertEquals(CameraDetailsPass.Outcome.DONE, done)
        assertEquals("only the ten that were left", (51L..60L).toList(), second.read)
        assertEquals(60, store.rows.size)
        assertEquals(60, seen.last().done)
    }

    @Test
    fun aPhotoThatChangedIsReadAgainAndOthersAreNot() {
        val store = MemoryStore()
        run(CameraDetailsPass(store, Reader()))
        val edited = library.map { if (it.id == 7L) it.copy(modifiedSec = 2_000) else it }
        val again = Reader()
        run(CameraDetailsPass(store, again), edited)
        assertEquals(listOf(7L), again.read)
        assertEquals(2_000L, store.rows.getValue(7L).modifiedSec)
    }

    @Test
    fun aFileThatCannotBeOpenedNowIsTriedAgainNextTimeButNotAgainInThisPass() {
        val store = MemoryStore()
        val reader = Reader(failing = setOf(3L))
        val (outcome, _) = run(CameraDetailsPass(store, reader))
        assertEquals(CameraDetailsPass.Outcome.DONE, outcome)
        assertFalse(3L in store.rows)
        assertEquals(1, reader.read.count { it == 3L })
        val later = Reader()
        run(CameraDetailsPass(store, later))
        assertEquals(listOf(3L), later.read)
    }

    @Test
    fun aFileWithNothingReadableIsRememberedAsReadSoItNeverBlocksAPassAgain() {
        val store = MemoryStore()
        run(CameraDetailsPass(store, Reader(broken = setOf(4L))))
        val row = store.rows.getValue(4L)
        assertEquals(null, row.model)
        val later = Reader()
        run(CameraDetailsPass(store, later))
        assertTrue(later.read.isEmpty())
    }

    @Test
    fun rowsOfPhotosThatAreGoneAreDropped() {
        val store = MemoryStore()
        run(CameraDetailsPass(store, Reader()))
        run(CameraDetailsPass(store, Reader()), library.filter { it.id != 9L })
        assertFalse(9L in store.rows)
        assertEquals(59, store.rows.size)
    }

    @Test
    fun nothingToDoIsDoneAtOnceWithFullProgress() {
        val store = MemoryStore()
        run(CameraDetailsPass(store, Reader()))
        val (outcome, seen) = run(CameraDetailsPass(store, Reader()))
        assertEquals(CameraDetailsPass.Outcome.DONE, outcome)
        assertEquals(60, seen.last().done)
        assertEquals(60, seen.last().total)
    }

    @Test
    fun theProgressLineSaysWhatIsLeftInTheWordsTheScreenUses() {
        assertEquals("Reading camera details 4,200 of 15,306", CameraDetailsPass.Progress(4200, 15306).line(java.util.Locale.US))
        assertEquals(0.5f, CameraDetailsPass.Progress(50, 100).fraction, 0.001f)
        assertEquals(1f, CameraDetailsPass.Progress(0, 0).fraction, 0.001f)
    }

    @Test
    fun thePassOnlyStartsAgainWhenThePhotosItReadsChange() {
        val base = CameraDetailsPass.workKey(library)
        assertEquals("order", base, CameraDetailsPass.workKey(library.reversed()))
        assertEquals("a heart", base, CameraDetailsPass.workKey(library.map { it.copy(favorite = !it.favorite) }))
        assertEquals("a rename", base, CameraDetailsPass.workKey(library.map { it.copy(name = "x_${it.id}") }))
        assertEquals("a move", base, CameraDetailsPass.workKey(library.map { it.copy(bucket = "Other", relativePath = "Pictures/") }))
        assertEquals("a new video or gif holds no camera", base, CameraDetailsPass.workKey(library + photo(200, "video/mp4") + photo(201, "image/gif")))
        assertTrue("a new photo", base != CameraDetailsPass.workKey(library + photo(200)))
        assertTrue("a photo gone", base != CameraDetailsPass.workKey(library.drop(1)))
        assertTrue("an edited photo", base != CameraDetailsPass.workKey(library.map { if (it.id == 5L) it.copy(modifiedSec = 2_000) else it }))
        assertTrue("a resized photo", base != CameraDetailsPass.workKey(library.map { if (it.id == 5L) it.copy(sizeBytes = 9_999) else it }))
    }

    @Test
    fun theKeyOfStoredDetailsChangesWhenAnEditedPhotoIsReadAgainEvenThoughTheRowCountDoesNot() {
        val before = mapOf(5L to CameraDetail("Google", "Pixel 8", null, modifiedSec = 1_000, sizeBytes = 5_000), 6L to CameraDetail("Google", "Pixel 8", null, 1_000, 5_000))
        val after = before + (5L to CameraDetail("Google", "Pixel 8", null, modifiedSec = 2_000, sizeBytes = 6_000))
        assertEquals(before.size, after.size)
        assertTrue(CameraFingerprint.of(before) != CameraFingerprint.of(after))
        assertEquals("the same rows in any order", CameraFingerprint.of(before), CameraFingerprint.of(before.entries.reversed().associate { it.key to it.value }))
        assertTrue("one row more", CameraFingerprint.of(before) != CameraFingerprint.of(before + (7L to before.getValue(6L))))
        assertEquals("nothing stored", CameraFingerprint.of(emptyMap()), CameraFingerprint.of(emptyMap()))
    }

    @Test
    fun everyBatchIsHandedOverAfterItIsSavedSoALiveCountNeverRunsAheadOfTheStore() {
        val store = MemoryStore()
        val handed = ArrayList<Map<Long, CameraDetail>>()
        val inStoreWhenHanded = ArrayList<Int>()
        runBlocking {
            CameraDetailsPass(store, Reader(), batch = 25).run(library, onRows = { rows -> handed += rows; inStoreWhenHanded += store.rows.size })
        }
        assertEquals(listOf(25, 25, 10), handed.map { it.size })
        assertEquals("each batch was already in the store", listOf(25, 50, 60), inStoreWhenHanded)
        assertEquals(store.rows, handed.fold(emptyMap<Long, CameraDetail>()) { all, rows -> all + rows })
    }
}
