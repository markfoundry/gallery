package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.data.MediaItem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The Photos grid's list as it is made and published: one value, off the main thread, the records read at most twice a second. */
class GridTimelineSourceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val local = MutableStateFlow<List<MediaItem>?>(listOf(phoneFile(1, id = 11), phoneFile(3, id = 13)))
    private val version = MutableStateFlow(0L)
    private val place = MutableStateFlow(0)
    private val hidden = MutableStateFlow<Set<String>>(emptySet())
    private val reads = AtomicInteger()
    @Volatile private var records: List<MovedItem> = emptyList()

    private val warned = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val firstTiles = java.util.concurrent.CopyOnWriteArrayList<Int>()
    @Volatile private var failing: Exception? = null
    @Volatile private var copies: Map<String, List<PhoneCopy>> = emptyMap()
    @Volatile private var unshown = 0
    private val trash = MutableStateFlow<List<MediaItem>>(emptyList())
    private val marks = MutableStateFlow(BackupMarks.NONE)
    private val marksAsked = AtomicInteger()

    private fun source() = GridTimelineSource(
        scope, local, version, place, hidden,
        records = {
            reads.incrementAndGet()
            failing?.let { throw it }
            MovedRead(records.toList(), copies, unshown = unshown)
        },
        warn = { warned += it }, onFirstTiles = { firstTiles += it }, trash = trash,
        marks = kotlinx.coroutines.flow.flow {
            marksAsked.incrementAndGet()
            emitAll(marks)
        },
    )

    @After
    fun stop() = scope.cancel()

    private fun await(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!test()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    /** The count of moved photos that cannot be shown reaches the screen, and so does what Trash holds (a tile's own file). */
    @Test
    fun theCountOfPhotosThatCannotBeShownAndTheTrashReachTheTimeline() {
        unshown = 7
        records = listOf(moved(2, media = 41, trashUntil = 99))
        val s = source()
        await("the count") { s.timeline.value.unshown == 7 }
        await("the tile") { s.timeline.value.tiles.items.size == 1 }
        assertFalse("Trash has no such file yet", s.timeline.value.tiles.items[0].cloud!!.ownFile)
        trash.value = listOf(phoneFile(2, id = 41))
        await("the tile's own file") { s.timeline.value.tiles.items.firstOrNull()?.cloud?.ownFile == true }
    }

    @Test
    fun withNothingMovedTheScreenGetsTheLibraryItselfAndIsToldToDrawAsItAlwaysDid() {
        val s = source()
        await("the records read") { reads.get() == 1 }
        Thread.sleep(100)
        val t = s.timeline.value
        assertSame(local.value, t.shown)
        assertFalse(t.active)
        assertFalse(t.showFilter)
    }

    @Test
    fun aMovedPhotoShowsAmongThePhonesAndGoesWhenRemovedOrPutBack() {
        records = listOf(moved(2, media = 12, trashUntil = 50), moved(4))
        val s = source()
        await("the moved tiles") { s.timeline.value.tiles.items.size == 2 }
        assertEquals(4, s.timeline.value.shown!!.size)
        assertTrue(s.timeline.value.active)
        assertSame("the tiles a tile's object id is looked up in are those of the list on screen", s.timeline.value.tiles, CloudTileIndex.tiles)
        hidden.value = setOf(gridId(4))
        await("the removed one gone") { s.timeline.value.tiles.items.size == 1 }
        local.value = local.value!! + phoneFile(2, id = 12)
        await("the one put back is the phone's") { s.timeline.value.tiles.items.isEmpty() }
        assertSame(local.value, s.timeline.value.shown)
    }

    @Test
    fun theFilterChoosesThePhoneTheCloudOrBothAndKeepsItsChipsWhenItShowsNothing() {
        records = listOf(moved(2))
        val s = source()
        await("the moved tile") { s.timeline.value.tiles.items.size == 1 }
        s.filter.value = GridFilter.CLOUD_ONLY
        await("cloud only") { s.timeline.value.shown?.size == 1 }
        s.filter.value = GridFilter.ON_PHONE
        await("on this phone") { s.timeline.value.shown === local.value }
        assertTrue(s.timeline.value.active)
        hidden.value = setOf(gridId(2))
        s.filter.value = GridFilter.CLOUD_ONLY
        await("an empty filter") { s.timeline.value.filter == GridFilter.CLOUD_ONLY && s.timeline.value.shown?.isEmpty() == true }
        assertTrue("the chips stay, to take the filter off again", s.timeline.value.showFilter)
    }

    @Test
    fun aMoveThatWritesARecordAFileReadsTheRecordsAtMostTwiceASecond() {
        val s = source()
        await("the first read") { reads.get() == 1 }
        val start = System.currentTimeMillis()
        // 200 records in about 400 ms.
        repeat(200) {
            records = records + moved(100 + it)
            version.value++
            Thread.sleep(2)
        }
        await("every record shown in the end") { s.timeline.value.tiles.items.size == 200 }
        val spent = System.currentTimeMillis() - start
        val allowed = 2 + (spent / GridTimelineSource.DEBOUNCE_MS).toInt()
        assertTrue("${reads.get()} reads in $spent ms", reads.get() - 1 <= allowed)
    }

    @Test
    fun anotherBucketOrRecoveryCodeReadsTheRecordsAgain() {
        records = listOf(moved(2))
        val s = source()
        await("the moved tile") { s.timeline.value.tiles.items.size == 1 }
        records = emptyList()
        place.value = 1
        await("no tile of a bucket that is no longer in use") { s.timeline.value.tiles.items.isEmpty() }
    }

    @Test
    fun aReadThatSaysWhatTheLastOneSaidPublishesNothing() {
        records = listOf(moved(2), moved(4))
        val s = source()
        await("the moved tiles") { s.timeline.value.tiles.items.size == 2 }
        val before = s.timeline.value
        val readsBefore = reads.get()
        // A check writes a record a photo: the store ticks, the records are read, and they are the tiles they were.
        repeat(3) {
            version.value++
            await("the read after the tick") { reads.get() > readsBefore + it }
            Thread.sleep(GridTimelineSource.DEBOUNCE_MS + 100)
        }
        assertSame("no new list: nothing is sorted, laid out or scanned again", before, s.timeline.value)
        assertSame(before.shown, s.timeline.value.shown)
        records = records + moved(6)
        version.value++
        await("a record that is a new tile is published") { s.timeline.value.tiles.items.size == 3 }
        assertEquals("told once, at the first list with tiles", listOf(2), firstTiles.toList())
    }

    @Test
    fun aReadThatThrowsIsNoMovedPhotoAndNeverReachesTheScreen() {
        records = listOf(moved(2))
        failing = java.io.IOException("IMG_2.jpg in DCIM")
        val s = source()
        await("the failed read") { warned.isNotEmpty() }
        assertEquals("the class of what was thrown, never its words", "read: the moved photos could not be read, IOException", warned[0])
        assertSame("the library as it is", local.value, s.timeline.value.shown)
        assertFalse(s.timeline.value.active)
        assertFalse("no tile here does not say what was moved: the read failed", s.timeline.value.read)
        // A runtime error too (the key store), and the grid follows the library all the while.
        failing = IllegalStateException("x")
        s.look()
        await("the second failed read") { warned.size == 2 }
        local.value = local.value!! + phoneFile(9, id = 19)
        await("the library is still followed") { s.timeline.value.shown?.size == 3 }
        // The next read that works shows the moved photos again.
        failing = null
        s.look()
        await("the moved tile after a read that worked") { s.timeline.value.tiles.items.size == 1 }
        assertTrue(s.timeline.value.read)
        // A read that fails while a tile is shown takes the tile away for now, and says it is not an answer (an open photo is not closed on it).
        failing = java.io.IOException("x")
        s.look()
        await("the tile gone on the failed read") { s.timeline.value.tiles.items.isEmpty() }
        assertFalse(s.timeline.value.read)
        // With none moved and a read that worked, no tile is the answer.
        failing = null
        records = emptyList()
        s.look()
        await("a read that worked") { s.timeline.value.read }
        assertTrue(s.timeline.value.tiles.items.isEmpty())
    }

    /** Back in a viewer after the process was ended: until the library is there, no tile is no answer, and the photo is not closed on it. */
    @Test
    fun withNoLibraryYetNoTileIsNoAnswer() {
        val all = local.value
        local.value = null
        records = listOf(moved(2))
        val s = source()
        await("the records read") { reads.get() >= 1 }
        Thread.sleep(100)
        assertTrue(s.timeline.value.tiles.items.isEmpty())
        assertFalse(s.timeline.value.read)
        local.value = all
        await("the tile once the library is there") { s.timeline.value.tiles.items.size == 1 }
        assertTrue(s.timeline.value.read)
    }

    @Test
    fun whenPhotosComesOnTheRecordsAreReadAgain() {
        val s = source()
        await("the first read") { reads.get() == 1 }
        // Time passed, or the recovery code is another: no store tick says so.
        records = listOf(moved(2))
        s.look()
        await("the moved tile") { s.timeline.value.tiles.items.size == 1 }
    }

    @Test
    fun aPhotoARestoreWroteBackIsThePhonesAndItsRowAloneHidesTheTile() {
        records = listOf(moved(2, media = 12))
        val s = source()
        await("the moved tile") { s.timeline.value.tiles.items.size == 1 }
        // Restored under a new library id into another folder; the ledger's row says so before the record does.
        local.value = local.value!! + phoneFile(2, id = 99, folder = "Pictures/Restored/")
        copies = mapOf(gridId(2) to listOf(PhoneCopy("Pictures/Restored/IMG_2.jpg", 2_000)))
        s.look()
        await("one photo, the phone's") { s.timeline.value.tiles.items.isEmpty() }
        assertSame(local.value, s.timeline.value.shown)
    }

    private fun marksOf(vararg backedUp: MediaItem) = BackupMarks.of(
        local.value!!,
        backedUp.associate { (it.relativePath + it.name) to com.markfoundry.sealedbucket.domain.BackupRecord(it.relativePath + it.name, it.sizeBytes, it.modifiedSec * 1000, "o/x", 1) },
    )

    /** With no "Not backed up" filter the marks are not asked for: a backup that runs lays nothing out again. */
    @Test
    fun theMarksAreNotAskedForWithoutTheNotBackedUpFilter() {
        val files = local.value!!
        marks.value = marksOf(files[0])
        val s = source()
        await("the library") { s.timeline.value.shown != null }
        Thread.sleep(200)
        assertEquals(0, marksAsked.get())
        val before = s.timeline.value
        marks.value = marksOf(files[0], files[1])
        Thread.sleep(200)
        assertSame("the marks changed and the grid's list did not", before, s.timeline.value)
    }

    /** "Not backed up" shows the phone's files with no mark and follows the marks while it is on. */
    @Test
    fun theNotBackedUpFilterFollowsTheMarks() {
        val files = local.value!!
        marks.value = marksOf(files[0], files[1])
        val s = source()
        s.filter.value = GridFilter.NOT_BACKED_UP
        await("only what is backed up is gone") { s.timeline.value.filter == GridFilter.NOT_BACKED_UP && s.timeline.value.shown?.isEmpty() == true }
        marks.value = marksOf(files[0])
        await("the file that is not backed up") { s.timeline.value.shown == listOf(files[1]) }
        assertTrue("a filter is on: the chips stay", s.timeline.value.active)
        s.filter.value = GridFilter.ALL
        await("all again") { s.timeline.value.shown === files }
    }
}
