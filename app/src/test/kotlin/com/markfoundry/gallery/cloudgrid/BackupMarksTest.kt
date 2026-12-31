package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.domain.BackupRecord
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The backup marks of the Photos grid: a file is marked only when the ledger has it as it is now, by the rule Free up space uses. */
class BackupMarksTest {
    private fun file(id: Long, name: String = "IMG_$id.jpg", folder: String = "DCIM/Camera/", size: Long = id * 1_000) =
        testItem(id, name = name, sizeBytes = size).copy(relativePath = folder)

    /** The ledger row a backup wrote for [item] under [key], copied at [atMs]. */
    private fun row(item: MediaItem, key: String = item.relativePath + item.name, atMs: Long = 5_000, path: String = "o/abc") =
        key to BackupRecord(key, item.sizeBytes, item.modifiedSec * 1000, path, atMs)

    @Test
    fun aFileTheLedgerHasAsItIsNowIsMarked() {
        val a = file(1)
        val b = file(2)
        val marks = BackupMarks.of(listOf(a, b), mapOf(row(a)))
        assertTrue(marks.active)
        assertTrue(marks.has(1))
        assertFalse("never backed up", marks.has(2))
        assertNull(marks.at(2))
    }

    @Test
    fun theMarkKnowsWhenTheFileWasCopied() {
        val a = file(1)
        assertEquals(77L, BackupMarks.of(listOf(a), mapOf(row(a, atMs = 77))).at(1))
    }

    @Test
    fun theFilterListIsThePhonesFilesWithNoMark() {
        val a = file(1)
        val b = file(2)
        assertEquals(listOf(b), BackupMarks.of(listOf(a, b), mapOf(row(a))).notBackedUp(listOf(a, b)))
    }

    /** The chip's count: the files a backup could take that have no mark. Not the marked ones, not a file in Trash, not a copy in the backup's own folder. */
    @Test
    fun theCountIsOfTheFilesABackupCouldTakeThatHaveNoMark() {
        val a = file(1)
        val b = file(2)
        val c = file(3)
        assertEquals(2, BackupMarks.of(listOf(a, b, c), mapOf(row(a))).notBackedUp)
        assertEquals(0, BackupMarks.of(listOf(a), mapOf(row(a))).notBackedUp)
        assertEquals("an edited file counts again", 1, BackupMarks.of(listOf(a.copy(sizeBytes = 5)), mapOf(row(a))).notBackedUp)
        assertEquals("a file in Trash does not", 1, BackupMarks.of(listOf(a.copy(expiresSec = 9), b, c), mapOf(row(c))).notBackedUp)
    }

    @Test
    fun aFileOfAnotherSizeHasNoMarkUntilItIsBackedUpAgain() {
        val a = file(1)
        assertFalse(BackupMarks.of(listOf(a.copy(sizeBytes = a.sizeBytes + 1)), mapOf(row(a))).has(1))
        assertTrue(BackupMarks.of(listOf(a), mapOf(row(a))).has(1))
    }

    @Test
    fun aFileModifiedSinceHasNoMarkUntilItIsBackedUpAgain() {
        val a = file(1)
        assertFalse(BackupMarks.of(listOf(a.copy(modifiedSec = a.modifiedSec + 1)), mapOf(row(a))).has(1))
    }

    @Test
    fun aRowWithNoCopyPathIsNoCopy() {
        val a = file(1)
        assertFalse(BackupMarks.of(listOf(a), mapOf(row(a, path = " "))).has(1))
        assertFalse(BackupMarks.of(listOf(a), mapOf(row(a, path = ""))).has(1))
    }

    @Test
    fun aRenamedOrMovedFileIsNotTheFileTheLedgerHas() {
        val a = file(1)
        val ledger = mapOf(row(a))
        assertFalse("renamed", BackupMarks.of(listOf(a.copy(name = "IMG_1 (1).jpg")), ledger).has(1))
        assertFalse("another folder", BackupMarks.of(listOf(a.copy(relativePath = "Pictures/")), ledger).has(1))
    }

    /** Two files of one folder and name (the phone and a memory card): a backup keys each `key#id`, and so do the marks. */
    @Test
    fun twinsAreEachAskedUnderTheirOwnKey() {
        val phone = file(1, name = "IMG_7.jpg", size = 100)
        val card = file(2, name = "IMG_7.jpg", size = 200)
        val key = "DCIM/Camera/IMG_7.jpg"
        val both = listOf(phone, card)
        val onlyPhone = BackupMarks.of(both, mapOf(row(phone, key = "$key#1")))
        assertTrue(onlyPhone.has(1))
        assertFalse("the twin is not backed up", onlyPhone.has(2))
        // A row under the plain key is from before the twin came: it is neither file's row now, as a backup run sees it.
        val plain = BackupMarks.of(both, mapOf(row(phone)))
        assertFalse(plain.has(1) || plain.has(2))
        // Alone again, the plain key is the file's.
        assertTrue(BackupMarks.of(listOf(phone), mapOf(row(phone))).has(1))
        assertFalse("and its key#id row is not", BackupMarks.of(listOf(phone), mapOf(row(phone, key = "$key#1"))).has(1))
    }

    @Test
    fun aFileInTrashAndAPhotoThatIsOnlyInTheCloudHaveNoMarkAndAreNotInTheFilter() {
        val trashed = file(1).copy(expiresSec = 99)
        val cloudOnly = file(2).copy(id = -5, cloud = com.markfoundry.gallery.data.CloudPart())
        val kept = file(3)
        val ledger = mapOf(row(trashed), row(cloudOnly), row(kept))
        val marks = BackupMarks.of(listOf(trashed, cloudOnly, kept), ledger)
        assertFalse(marks.has(1))
        assertFalse(marks.has(-5))
        assertTrue(marks.has(3))
        assertFalse(marks.applies(trashed) || marks.applies(cloudOnly))
        assertTrue(marks.applies(kept))
        assertEquals(emptyList<MediaItem>(), marks.notBackedUp(listOf(trashed, cloudOnly, kept)))
    }

    /** Every folder is asked: the marks do not depend on which folders the backup takes now. */
    @Test
    fun aFileBackedUpBeforeItsFolderWasTakenOffTheListKeepsItsMark() {
        val a = file(1, folder = "Pictures/Scans/")
        assertTrue(BackupMarks.of(listOf(a), mapOf(row(a))).has(1))
    }

    /** The backup's own folder on this phone holds copies, never files to back up. */
    @Test
    fun aCopyInTheBackupsOwnFolderIsNeverMarked() {
        val copy = file(2, folder = "Backup/2026/")
        assertFalse(BackupMarks.of(listOf(copy), mapOf(row(copy)), insideFolder = "Backup").has(2))
    }

    @Test
    fun withNoDestinationThereIsNoMarkAndNoCount() {
        assertFalse(BackupMarks.NONE.active)
        assertFalse(BackupMarks.NONE.has(1))
        assertEquals(0, BackupMarks.NONE.notBackedUp)
    }

    @Test
    fun withNoDestinationTheFilterHoldsNothingBack() {
        val list = listOf(file(1))
        assertSame("the list itself", list, BackupMarks.NONE.notBackedUp(list))
    }

    @Test
    fun withNoDestinationTheQuestionHasNoAnswer() {
        assertFalse(BackupMarks.NONE.applies(file(1)))
    }

    @Test
    fun equalMarksAreEqualAndAnyDifferenceIsNot() {
        val a = file(1)
        val b = file(2)
        assertEquals(BackupMarks.of(listOf(a, b), mapOf(row(a))), BackupMarks.of(listOf(a, b), mapOf(row(a))))
        assertNotEquals(BackupMarks.of(listOf(a, b), mapOf(row(a))), BackupMarks.of(listOf(a, b), mapOf(row(a), row(b))))
        assertNotEquals(BackupMarks.NONE, BackupMarks.UNKNOWN)
        assertNotEquals("an empty library that was read is not a library nothing is known of", BackupMarks.of(emptyList(), emptyMap()), BackupMarks.UNKNOWN)
    }

    // ------------------------------------------------------------------------------------------------------- a copy the bucket lost

    @Test
    fun aFileWhoseCopyTheBucketLostHasNoMarkAndCountsAsNotBackedUp() {
        val a = file(1)
        val b = file(2)
        val ledger = mapOf(row(a, path = "o/aa"), row(b, path = "o/bb"))
        val marks = BackupMarks.of(listOf(a, b), ledger, lost = setOf("aa"))
        assertFalse("its copy is gone from the bucket: no tick", marks.has(1))
        assertNull(marks.at(1))
        assertTrue("the other file's copy is there", marks.has(2))
        assertEquals(1, marks.notBackedUp)
        assertEquals("and it is in the Not backed up filter", listOf(a), marks.notBackedUp(listOf(a, b)))
        assertTrue("with nothing lost both are marked", BackupMarks.of(listOf(a, b), ledger).has(1))
    }

    @Test
    fun whileNothingIsKnownNothingIsCountedListedOrAnswered() {
        val a = file(1)
        assertTrue("the chip stays", BackupMarks.UNKNOWN.active)
        assertEquals(0, BackupMarks.UNKNOWN.notBackedUp)
        assertEquals("the filter lists what the chip counts: nothing", emptyList<MediaItem>(), BackupMarks.UNKNOWN.notBackedUp(listOf(a)))
        assertFalse("and Info has no line", BackupMarks.UNKNOWN.applies(a))
    }

    // ---------------------------------------------------------------------------------------------------------------- the source

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val local = MutableStateFlow<List<MediaItem>?>(listOf(file(1), file(2)))
    private val place = MutableStateFlow(MarksPlace("cloud"))
    private val ticks = MutableStateFlow(0L)
    private val reads = AtomicInteger()
    private val warned = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var ledger: Map<String, BackupRecord> = mapOf(row(file(1)))
    @Volatile private var failing: Exception? = null
    @Volatile private var lost: Set<String> = emptySet()
    @Volatile private var lostFailing: Exception? = null
    private val lostTicks = MutableStateFlow(0L)

    private fun source() = BackupMarksSource(scope, local, place, ticks, rows = { target ->
        assertEquals("cloud", target)
        reads.incrementAndGet()
        failing?.let { throw it }
        ledger
    }, lost = {
        lostFailing?.let { throw it }
        lost
    }, lostChanged = lostTicks, warn = { warned += it })

    @After
    fun stop() = scope.cancel()

    private fun await(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!test()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    /** Collects the marks (the source runs only while somebody does) and counts what was published. */
    private fun watch(s: BackupMarksSource): AtomicInteger {
        val published = AtomicInteger()
        scope.launch { s.marks.collect { published.incrementAndGet() } }
        return published
    }

    @Test
    fun theMarksFollowTheLibraryWithoutReadingTheLedgerAgain() {
        val s = source()
        watch(s)
        await("the first marks") { s.marks.value.has(1) }
        assertFalse(s.marks.value.has(2))
        assertEquals(1, reads.get())
        // The file was edited: the library changes, the rows held are asked again, the ledger is not.
        local.value = listOf(file(1).copy(sizeBytes = 9), file(2))
        await("the edit") { !s.marks.value.has(1) }
        assertEquals("the rows are read for a change of the ledger, not of the library", 1, reads.get())
    }

    @Test
    fun aRunThatWritesARowAFileIsAHandfulOfReads() {
        val s = source()
        val published = watch(s)
        await("the first marks") { s.marks.value.has(1) }
        ledger = mapOf(row(file(1)), row(file(2)))
        repeat(500) {
            ticks.value++
            Thread.sleep(1)
        }
        await("the second file") { s.marks.value.has(2) }
        Thread.sleep(300)
        assertTrue("500 rows written, ${reads.get()} reads", reads.get() <= 3)
        assertTrue("and the tiles were told at most once a read, ${published.get()} times", published.get() <= 4)
    }

    @Test
    fun aReadThatChangesNothingPublishesNothing() {
        val s = source()
        val published = watch(s)
        await("the first marks") { s.marks.value.has(1) }
        Thread.sleep(100)
        val before = published.get()
        val first = s.marks.value
        // The library changes in a way no mark depends on (a favourite): the marks are made again and are equal, so no tile is told.
        local.value = listOf(file(1), file(2).copy(favorite = true))
        Thread.sleep(300)
        assertSame(first, s.marks.value)
        assertEquals(before, published.get())
    }

    @Test
    fun withNoCloudDestinationNothingIsReadAndSettingOneUpStartsTheMarks() {
        place.value = MarksPlace(null)
        val s = source()
        watch(s)
        Thread.sleep(300)
        assertSame(BackupMarks.NONE, s.marks.value)
        assertEquals("no destination: the ledger is not opened", 0, reads.get())
        place.value = MarksPlace("cloud")
        await("the marks") { s.marks.value.has(1) }
        place.value = MarksPlace(null)
        await("none again") { !s.marks.value.active }
    }

    @Test
    fun nobodyWatchingMeansNothingIsRead() {
        val s = source()
        Thread.sleep(300)
        assertEquals(0, reads.get())
        assertSame(BackupMarks.NONE, s.marks.value)
    }

    @Test
    fun aLedgerThatCannotBeReadIsNoMarkAndNothingIsCalledNotBackedUp() {
        failing = java.io.IOException("x")
        val s = source()
        watch(s)
        await("a destination with nothing known") { s.marks.value.active }
        assertFalse(s.marks.value.has(1))
        assertEquals("nothing is called not backed up from a read that failed", 0, s.marks.value.notBackedUp)
        failing = null
        ticks.value++
        await("the marks after the next read") { s.marks.value.has(1) }
    }

    @Test
    fun aCheckThatFindsACopyMissingTakesTheMarkAwayWithoutALedgerWrite() {
        ledger = mapOf(row(file(1), path = "o/aa"), row(file(2), path = "o/bb"))
        val s = source()
        watch(s)
        await("both marks") { s.marks.value.has(1) && s.marks.value.has(2) }
        val before = reads.get()
        // The bucket's check writes its list and no ledger row: only the list's own counter moves.
        lost = setOf("aa")
        lostTicks.value++
        await("the mark of the lost copy to go") { !s.marks.value.has(1) }
        assertTrue(s.marks.value.has(2))
        assertEquals(1, s.marks.value.notBackedUp)
        assertTrue("the rows and the list were read again", reads.get() > before)
        // The next backup uploads it again and the list forgets it.
        lost = emptySet()
        lostTicks.value++
        await("the mark to come back") { s.marks.value.has(1) }
    }

    @Test
    fun aLostListThatCannotBeReadIsNoMarkAtAll() {
        lostFailing = java.io.IOException("x")
        val s = source()
        watch(s)
        await("a destination with nothing known") { s.marks.value.active }
        Thread.sleep(200)
        assertFalse("a tick is not shown on rows alone", s.marks.value.has(1))
        assertEquals(emptyList<MediaItem>(), s.marks.value.notBackedUp(local.value!!))
    }

    @Test
    fun onlyTheClassOfAReadErrorIsLogged() {
        failing = java.io.IOException("DCIM/Camera/IMG_1.jpg")
        val s = source()
        watch(s)
        await("the warning") { warned.isNotEmpty() }
        assertEquals("marks: the backup's rows could not be read, IOException", warned[0])
    }

    /** The cost of making the marks, off the main thread: 20,000 files against 20,000 rows. */
    @Test
    fun makingTheMarksOfALargeLibraryIsCheap() {
        val items = (1L..20_000L).map { file(it) }
        val rows = items.filter { it.id % 2 == 0L }.associate { row(it) }
        var best = Long.MAX_VALUE
        var marks = BackupMarks.NONE
        repeat(7) {
            val t = System.nanoTime()
            marks = BackupMarks.of(items, rows)
            best = minOf(best, System.nanoTime() - t)
        }
        assertEquals(10_000, marks.size)
        assertEquals(10_000, marks.notBackedUp)
        assertTrue("making the marks took ${best / 1_000_000} ms", best < 400_000_000L)
        // A tile's question is one lookup: a million of them.
        val t = System.nanoTime()
        var hits = 0
        repeat(50) { for (item in items) if (marks.has(item.id)) hits++ }
        val lookups = System.nanoTime() - t
        assertEquals(500_000, hits)
        assertTrue("a million lookups took ${lookups / 1_000_000} ms", lookups < 1_000_000_000L)
    }
}
