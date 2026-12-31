package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy.DAY_MS
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy.HOUR_MS
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The sealed copies of originals on this phone (docs/CLOUD_BACKUP.md section 13.9): exact offsets in a sparse file, a map that is only a hint, an index
 * written beside and renamed, and what goes when (the [CachePolicy] rules at every write and sweep). The store never decrypts: its bytes here are any
 * bytes of the right lengths; that a changed one is a miss is [CloudChunks]'s check (CloudChunksTest, CloudOriginalsTest).
 */
class SealedStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root by lazy { File(tmp.newFolder(), "cache/cloud-media") }
    private val stamp = "s".repeat(64)
    private var clock = 1_800_000_000_000L
    private var cap = 64L * 1024 * 1024
    private var free = 50L * 1024 * 1024 * 1024
    private val c = CloudChunks.CHUNK
    private val step = c + CloudFormat.TAG

    private fun store(s: String = stamp) = SealedStore(root, s, { cap }, { free }, { clock })

    private fun id(n: Int) = "%064x".format(n)

    private fun lengthOf(plain: Long) = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, plain)

    private fun head(n: Int) = Random(n).nextBytes(CloudChunks.HEAD)

    private fun sealed(n: Int, i: Long, objectLength: Long) = Random(n * 7919 + i.toInt()).nextBytes(SealedStore.sealedLength(objectLength, i))

    private fun files() = File(root, stamp).listFiles()?.map { it.name }?.toSet() ?: emptySet()

    /** An object of [chunks] whole chunks, with its head and [kept] of its chunks kept. */
    private fun put(s: SealedStore, n: Int, chunks: Int, kept: Iterable<Long> = 0L until chunks, takenMs: Long = clock - 400 * DAY_MS): Long {
        val length = lengthOf(chunks.toLong() * c)
        assertTrue(s.putHead(id(n), head(n), length, takenMs))
        for (i in kept) assertTrue("chunk $i of $n", s.putChunk(id(n), i, sealed(n, i, length), 0, SealedStore.sealedLength(length, i)))
        return length
    }

    @Test
    fun eachChunkIsKeptAtItsOwnOffsetAndTheBytesAreCountedFromTheMapNotTheFile() {
        val s = store()
        val length = lengthOf(10L * c - 5)
        assertTrue(s.putHead(id(1), head(1), length, 0))
        val last = sealed(1, 9, length)
        assertEquals("the last chunk is shorter", c - 5 + CloudFormat.TAG, last.size)
        assertTrue(s.putChunk(id(1), 9, last, 0, last.size))
        val five = sealed(1, 5, length)
        // From the middle of a buffer, as a window hands it.
        val window = ByteArray(7) + five + ByteArray(3)
        assertTrue(s.putChunk(id(1), 5, window, 7, five.size))
        val file = RandomAccessFile(File(File(root, stamp), id(1)), "r")
        file.use { f ->
            assertEquals("the object's own length: nothing past its last byte", length, f.length())
            val at = ByteArray(step)
            f.seek(CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, 5))
            f.readFully(at)
            assertArrayEquals("chunk 5 at the offset the bucket has it", five, at)
            val h = ByteArray(CloudChunks.HEAD)
            f.seek(0)
            f.readFully(h)
            assertArrayEquals(head(1), h)
        }
        assertArrayEquals(head(1), s.head(id(1), length))
        assertArrayEquals(five, s.chunk(id(1), 5))
        assertArrayEquals(last, s.chunk(id(1), 9))
        assertEquals(listOf(5L, 9L), (0L until 10).filter { s.has(id(1), it) })
        assertNull("not kept", s.chunk(id(1), 4))
        assertEquals(SavedCopies(1, CloudChunks.HEAD + step.toLong() + last.size), s.saved())
        // Only the object's files and the index.
        assertEquals(setOf(id(1), id(1) + ".map", SealedStore.INDEX), files())
    }

    @Test
    fun aFourGibibyteObjectKeepsItsLastChunksAtOffsetsPastTwoToTheThirtySecondAndCountsOnlyThem() {
        val s = store()
        val size = 4L * 1024 * 1024 * 1024 + 123
        val length = lengthOf(size)
        assertTrue(s.putHead(id(2), head(2), length, 0))
        for (i in listOf(2047L, 2048L, 4095L, 4096L)) {
            val b = sealed(2, i, length)
            assertTrue(s.putChunk(id(2), i, b, 0, b.size))
            assertArrayEquals("chunk $i", b, s.chunk(id(2), i))
        }
        assertEquals(123 + CloudFormat.TAG, SealedStore.sealedLength(length, 4096))
        assertEquals(CloudChunks.HEAD + 3L * step + 123 + CloudFormat.TAG, s.saved().bytes)
        RandomAccessFile(File(File(root, stamp), id(2)), "r").use { f ->
            assertEquals(length, f.length())
            assertTrue(length > (1L shl 32))
            val b = ByteArray(step)
            f.seek(CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, 4095))
            f.readFully(b)
            assertArrayEquals(sealed(2, 4095, length), b)
        }
        // And after a restart, from the map.
        val again = store()
        assertEquals(s.saved(), again.saved())
        assertArrayEquals(sealed(2, 4096, length), again.chunk(id(2), 4096))
    }

    @Test
    fun aChunkOfAnotherLengthOrWithoutAHeadIsNotKept() {
        val s = store()
        val length = lengthOf(3L * c)
        assertFalse("no head kept", s.putChunk(id(3), 0, ByteArray(step), 0, step))
        assertTrue(s.putHead(id(3), head(3), length, 0))
        assertFalse(s.putChunk(id(3), 0, ByteArray(step), 0, step - 1))
        assertFalse(s.putChunk(id(3), 3, ByteArray(step), 0, step))
        assertFalse(s.putChunk(id(3), -1, ByteArray(step), 0, step))
        assertTrue(s.putChunk(id(3), 2, ByteArray(step), 0, step))
        assertNull("a head of another length is not this object's", s.head(id(3), length + step))
    }

    @Test
    fun aNewHeadTakesEverythingKeptUnderTheOldOneAway() {
        val s = store()
        val length = put(s, 4, chunks = 3)
        assertEquals(3, (0L until 3).count { s.has(id(4), it) })
        // The bucket's object was made again (another salt): its old chunks are not its new head's.
        assertTrue(s.putHead(id(4), head(40), length, 0))
        assertArrayEquals(head(40), s.head(id(4), length))
        assertEquals(0, (0L until 3).count { s.has(id(4), it) })
        assertEquals(SavedCopies(1, CloudChunks.HEAD.toLong()), s.saved())
        assertEquals("the old chunks take no room on the phone any more", CloudChunks.HEAD.toLong(), File(File(root, stamp), id(4)).length())
    }

    @Test
    fun theMapIsOnlyAHintATornWriteOrAFileAndroidTookBackIsAMiss() {
        val s = store()
        val length = put(s, 5, chunks = 4)
        val dir = File(root, stamp)
        // A kill after the data and before the map: the map from before is what the next process finds.
        val mapBefore = File(dir, id(5) + ".map").readBytes()
        assertTrue(s.putHead(id(6), head(6), length, 0))
        val beforeChunk = File(dir, id(6) + ".map").readBytes()
        assertTrue(s.putChunk(id(6), 1, sealed(6, 1, length), 0, step))
        File(dir, id(6) + ".map").writeBytes(beforeChunk)
        val next = store()
        assertFalse("the chunk the map does not name is not believed", next.has(id(6), 1))
        assertTrue(next.hasHead(id(6), length))
        // A file cut short (Android, a full disk): that chunk and every one past the end are misses, and the map is corrected.
        RandomAccessFile(File(dir, id(5)), "rw").use { it.setLength(CloudFormat.chunkStart(CloudFormat.KIND_ORIGINAL, 2) + 10) }
        assertNull(next.chunk(id(5), 2))
        assertNull(next.chunk(id(5), 3))
        assertFalse(next.has(id(5), 2))
        assertArrayEquals("what is still there is", sealed(5, 1, length), next.chunk(id(5), 1))
        assertFalse(File(dir, id(5) + ".map").readBytes().contentEquals(mapBefore))
        // The data file gone: the head is a miss and nothing of it is kept.
        File(dir, id(5)).delete()
        assertNull(next.head(id(5), length))
        assertFalse(next.hasHead(id(5), length))
        assertFalse(File(dir, id(5) + ".map").exists())
        // A map gone or damaged: the next process keeps nothing of that object.
        File(dir, id(6) + ".map").writeBytes(byteArrayOf(1, 2, 3))
        assertFalse(store().hasHead(id(6), length))
        assertFalse("its files went", File(dir, id(6)).exists())
        // The whole folder taken back while the store is in use: misses, and the next write makes it again.
        val s2 = store()
        put(s2, 7, chunks = 2)
        root.deleteRecursively()
        assertNull(s2.chunk(id(7), 0))
        assertNull(s2.head(id(7), lengthOf(2L * c)))
        put(s2, 8, chunks = 1)
        assertTrue(File(File(root, stamp), id(8)).isFile)
    }

    @Test
    fun theIndexComesBackAfterARestartAndADamagedOneKeepsNothing() {
        val s = store()
        put(s, 1, chunks = 2, takenMs = clock - DAY_MS)
        val openedAt = clock
        clock += HOUR_MS
        put(s, 2, chunks = 1)
        val text = File(File(root, stamp), SealedStore.INDEX).readText()
        assertTrue(text.startsWith("sealed-store 1\n"))
        assertTrue("$text", text.lines().any { it.startsWith(id(1) + " ${openedAt - DAY_MS} $openedAt ") })
        // Nothing but ids, numbers and the version line.
        assertTrue(text.lines().drop(1).filter { it.isNotEmpty() }.all { Regex("[0-9a-f]{64}( [0-9]+){4}").matches(it) })
        val again = store()
        assertEquals(s.saved(), again.saved())
        // The day after the first was opened: it is of the last week (taken a day before), so it stays for a week; the second goes after its day.
        clock = openedAt + DAY_MS + 2 * HOUR_MS
        again.sweep()
        assertTrue(again.hasHead(id(1), lengthOf(2L * c)))
        assertFalse(again.hasHead(id(2), lengthOf(1L * c)))
        // A damaged index: nothing is believed, and every file goes.
        File(File(root, stamp), SealedStore.INDEX).writeText("not an index")
        val damaged = store()
        assertEquals(SavedCopies(0, 0), damaged.saved())
        assertEquals(setOf<String>(), files() - SealedStore.INDEX)
    }

    @Test
    fun anObjectWhoseFileWentOrWhoseLengthsDisagreeIsNotKeptByTheNextProcess() {
        val s = store()
        put(s, 1, chunks = 2)
        put(s, 2, chunks = 1)
        val dir = File(root, stamp)
        File(dir, id(1)).delete()
        val index = File(dir, SealedStore.INDEX)
        val l2 = lengthOf(1L * c)
        assertTrue(index.readText().contains(" $l2\n"))
        index.writeText(index.readText().replace(" $l2\n", " ${l2 + 1}\n"))
        val after = store()
        assertFalse(after.hasHead(id(1), lengthOf(2L * c)))
        assertFalse(after.hasHead(id(2), l2))
        assertFalse(after.hasHead(id(2), l2 + 1))
        assertEquals(SavedCopies(0, 0), after.saved())
    }

    @Test
    fun filesNoIndexNamesAndWritesAKillCutGoAtFirstUse() {
        val s = store()
        put(s, 1, chunks = 1)
        val dir = File(root, stamp)
        File(dir, "index.tmp").writeText("half")
        File(dir, id(1) + ".map.tmp").writeText("half")
        File(dir, id(9)).writeBytes(ByteArray(10))
        File(dir, id(9) + ".map").writeBytes(ByteArray(10))
        File(dir, "something").writeBytes(ByteArray(10))
        store().saved()
        assertEquals(setOf(id(1), id(1) + ".map", SealedStore.INDEX), files())
    }

    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    private fun shared(s: String) = SealedStore.of(root, s, { cap }, { free }, { clock })

    @Test
    fun aSweepAtStartSweepsEveryStampOnItsOwnAndRemovesNoneOfTheOthers() {
        // An earlier process kept copies under two stamps (no key is at hand at app start, so none is known to be the one in use).
        put(store(a), 1, chunks = 1)
        clock += 2 * HOUR_MS
        put(store(b), 2, chunks = 2)
        assertTrue("a store's first use leaves the other stamps alone", File(root, "$a/${id(1)}").isFile)
        clock += DAY_MS - HOUR_MS
        SealedStore.sweepAll(root, { cap }, { free }, { clock })
        assertFalse("past its day", File(root, "$a/${id(1)}").exists())
        assertTrue("within its day, under another stamp", File(root, "$b/${id(2)}").isFile)
        assertEquals(SavedCopies(1, CloudChunks.HEAD + 2L * step), shared(b).saved())
        assertEquals(SavedCopies(0, 0), shared(a).saved())
    }

    @Test
    fun aVisitClaimsItsStampTheOthersGoAndTheirStoresKeepNothingMore() {
        val old = shared(a)
        put(old, 1, chunks = 1)
        val now = shared(b)
        put(now, 2, chunks = 1)
        File(root, "stray").writeText("x")
        SealedStore.dropOthers(root, b)
        assertEquals(setOf(b), root.list()!!.toSet())
        assertTrue(now.hasHead(id(2), lengthOf(c.toLong())))
        assertFalse("a dropped stamp's store keeps nothing more", old.putHead(id(3), head(3), lengthOf(c.toLong()), 0))
        assertEquals(setOf(b), root.list()!!.toSet())
        assertFalse("the next of that stamp is a store of its own", old === shared(a))
        assertTrue(now === shared(b))
    }

    @Test
    fun clearEmptiesOneStoreAndClearAllEveryStampAndBothKeepAgainFromTheNextOpen() {
        val x = shared(a)
        put(x, 1, chunks = 1)
        val y = shared(b)
        put(y, 2, chunks = 2)
        x.clear()
        assertEquals(SavedCopies(0, 0), x.saved())
        assertFalse(File(root, a).exists())
        assertTrue("one store's clear leaves another stamp's copies", y.hasHead(id(2), lengthOf(2L * c)) && File(root, "$b/${id(2)}").isFile)
        put(x, 1, chunks = 1)
        File(root, "c".repeat(64)).mkdirs()
        SealedStore.clearAll(root)
        assertFalse(root.exists())
        assertEquals(SavedCopies(0, 0), x.saved())
        assertEquals(SavedCopies(0, 0), y.saved())
        assertFalse("nothing is kept for an object whose head went with the clear", y.putChunk(id(2), 0, ByteArray(step), 0, step))
        put(y, 3, chunks = 1)
        assertEquals(1, y.saved().items)
        assertTrue("the stores stay the ones in use", y === shared(b))
    }

    @Test
    fun forgetAllLeavesNothingAndAStoreStillOpenWritesNothingBack() {
        val s = shared(stamp)
        put(s, 1, chunks = 1)
        val lease = s.open(id(1))
        SealedStore.forgetAll(root)
        assertFalse(root.exists())
        // A video closed after Stop using: its close sweeps, and the sweep saves no index of the forgotten destination.
        lease.close()
        assertFalse(root.exists())
        assertFalse(s.putHead(id(2), head(2), lengthOf(c.toLong()), 0))
        assertFalse(s.putChunk(id(1), 0, ByteArray(step), 0, step))
        s.sweep()
        assertFalse("nothing of the forgotten destination is written again", root.exists())
        assertEquals(SavedCopies(0, 0), s.saved())
        val next = shared(stamp)
        assertFalse(next === s)
        put(next, 3, chunks = 1)
        assertEquals(1, next.saved().items)
    }

    @Test
    fun aSweepRemovesWhatExpiredButNeverWhatIsOpen() {
        val s = store()
        put(s, 1, chunks = 1)
        put(s, 2, chunks = 1)
        put(s, 3, chunks = 1, takenMs = clock - HOUR_MS)
        val lease = s.open(id(2))
        clock += DAY_MS
        s.sweep()
        assertFalse("a day after its last open", s.hasHead(id(1), lengthOf(c.toLong())))
        assertTrue("open now", s.hasHead(id(2), lengthOf(c.toLong())))
        assertTrue("of the last week", s.hasHead(id(3), lengthOf(c.toLong())))
        assertFalse(File(File(root, stamp), id(1)).exists())
        // Closed: it counts as opened then, so it stays a day more.
        lease.close()
        lease.close()
        clock += DAY_MS - 1
        s.sweep()
        assertTrue(s.hasHead(id(2), lengthOf(c.toLong())))
        clock += 1
        s.sweep()
        assertFalse(s.hasHead(id(2), lengthOf(c.toLong())))
        // Two opens of one object: it stays until both are closed.
        put(s, 4, chunks = 1)
        val x = s.open(id(4))
        val y = s.open(id(4))
        clock += 3 * DAY_MS
        x.close()
        assertTrue(s.hasHead(id(4), lengthOf(c.toLong())))
        y.close()
        clock += DAY_MS
        s.sweep()
        assertFalse(s.hasHead(id(4), lengthOf(c.toLong())))
    }

    @Test
    fun aWriteOverTheCapMakesRoomInThePoliciesOrderAndOneThatCannotFitIsNotKept() {
        cap = CloudChunks.HEAD * 3L + 6L * step
        val s = store()
        put(s, 1, chunks = 2)
        clock += HOUR_MS
        put(s, 2, chunks = 2)
        clock += HOUR_MS
        val videoLength = lengthOf(8L * c)
        val lease = s.open(id(3))
        assertTrue(s.putHead(id(3), head(3), videoLength, 0))
        // Room for the video's first two chunks: the first object (opened earliest) goes.
        assertTrue(s.putChunk(id(3), 0, sealed(3, 0, videoLength), 0, step))
        assertTrue(s.putChunk(id(3), 1, sealed(3, 1, videoLength), 0, step))
        assertTrue(s.putChunk(id(3), 2, sealed(3, 2, videoLength), 0, step))
        assertFalse(s.hasHead(id(1), lengthOf(2L * c)))
        assertTrue(s.hasHead(id(2), lengthOf(2L * c)))
        // More: the second goes too, then the open video alone is at the cap and the next chunk is not kept (it is served from memory).
        for (i in 3L..5L) assertTrue(s.putChunk(id(3), i, sealed(3, i, videoLength), 0, step))
        assertFalse(s.hasHead(id(2), lengthOf(2L * c)))
        assertFalse("past the cap with nothing else to let go", s.putChunk(id(3), 6, sealed(3, 6, videoLength), 0, step))
        assertTrue(s.saved().bytes <= cap)
        lease.close()
        // A lower cap (the owner's choice) holds at the next sweep.
        cap = CloudChunks.HEAD.toLong()
        s.sweep()
        assertEquals(SavedCopies(0, 0), s.saved())
    }

    @Test
    fun nothingIsKeptThatWouldLeaveThePhoneItsLastGigabyte() {
        free = CachePolicy.RESERVE_BYTES + CloudChunks.HEAD + step - 1
        val s = store()
        val length = lengthOf(2L * c)
        assertTrue(s.putHead(id(1), head(1), length, 0))
        free -= CloudChunks.HEAD
        assertFalse("one byte short", s.putChunk(id(1), 0, sealed(1, 0, length), 0, step))
        free += 1
        assertTrue(s.putChunk(id(1), 0, sealed(1, 0, length), 0, step))
        // The phone filled up since: nothing new, and a sweep gives back what is over the line.
        free = CachePolicy.RESERVE_BYTES - step - 1
        assertFalse(s.putHead(id(2), head(2), length, 0))
        assertTrue(s.hasHead(id(1), length))
        s.sweep()
        assertEquals(SavedCopies(0, 0), s.saved())
    }

    /**
     * One round per chunk, started together at a barrier: the writer puts chunk i while four readers read it (kept or not yet: whole or none),
     * the chunk before it (kept in an earlier round: always there, and whole while another chunk is written beside it) and the chunk after it
     * (not kept yet: never there). Every answer is decided by the rounds, none by which thread ran first: the test this replaces let the
     * readers run freely and asked that some read had found a chunk, which no read had when the readers finished before the first put.
     */
    @Test
    fun readersAndAWriterOfOneObjectAtOnceSeeWholeChunksOrNone() {
        val s = store()
        val chunks = 48
        val readers = 4
        val length = lengthOf(chunks.toLong() * c)
        assertTrue(s.putHead(id(1), head(1), length, 0))
        val pool = Executors.newFixedThreadPool(readers + 1)
        val wrong = AtomicInteger()
        val seen = AtomicInteger()
        val missing = AtomicInteger()
        val early = AtomicInteger()
        val refused = AtomicInteger()
        // The bytes of the round's chunk and of the one before, made once per round before anyone starts it.
        val round = AtomicInteger(-1)
        val now = AtomicReference<ByteArray>()
        val before = AtomicReference<ByteArray?>()
        val barrier = CyclicBarrier(readers + 1) {
            before.set(now.get())
            now.set(sealed(1, round.incrementAndGet().toLong(), length))
        }
        // A thread that fails ends the others at once (they are interrupted at the barrier), and its failure is the test's.
        fun task(work: (Long) -> Unit) = pool.submit {
            try {
                for (i in 0L until chunks) {
                    barrier.await()
                    work(i)
                }
            } catch (t: Throwable) {
                pool.shutdownNow()
                throw t
            }
        }
        try {
            val tasks = ArrayList<Future<*>>()
            tasks += task { i -> if (!s.putChunk(id(1), i, now.get(), 0, step)) refused.incrementAndGet() }
            repeat(readers) {
                tasks += task { i ->
                    s.chunk(id(1), i)?.let { got -> if (!got.contentEquals(now.get())) wrong.incrementAndGet() }
                    if (i > 0) {
                        val got = s.chunk(id(1), i - 1)
                        if (got == null) missing.incrementAndGet() else {
                            seen.incrementAndGet()
                            if (!got.contentEquals(before.get())) wrong.incrementAndGet()
                        }
                    }
                    if (i + 1 < chunks && s.chunk(id(1), i + 1) != null) early.incrementAndGet()
                }
            }
            // No answer depends on this time: it only ends a run that hangs.
            for (t in tasks) t.get(10, TimeUnit.MINUTES)
        } finally {
            pool.shutdownNow()
        }
        assertEquals("a chunk read is the chunk put, whole", 0, wrong.get())
        assertEquals("every put was kept", 0, refused.get())
        assertEquals("a kept chunk is there for every reader while another is written", 0, missing.get())
        assertEquals("no chunk is there before it is put", 0, early.get())
        assertEquals(readers * (chunks - 1), seen.get())
        assertEquals(chunks, (0L until chunks).count { s.has(id(1), it) })
        for (i in 0L until chunks) assertArrayEquals("chunk $i", sealed(1, i, length), s.chunk(id(1), i))
    }

    @Test
    fun theCountsAreForTheScreensAndTheStoreOfAPlaceIsOnePerProcess() {
        val s = store()
        put(s, 1, chunks = 2)
        put(s, 2, chunks = 1)
        assertEquals(SavedCopies(2, 2L * CloudChunks.HEAD + 3L * step), s.saved())
        val one = SealedStore.of(root, stamp, { cap }, { free })
        assertTrue(one === SealedStore.of(root, stamp, { 0 }, { 0 }))
        assertFalse(one === SealedStore.of(root, "c".repeat(64), { cap }, { free }))
    }

    @Test
    fun aClockSetBackNeverKeepsACopyForWeeksInThisProcessOrTheNext() {
        // Opened while the clock ran 30 days ahead, then the clock was set right.
        val right = clock
        clock = right + 30 * DAY_MS
        val s = store()
        put(s, 1, chunks = 1)
        put(store(b), 2, chunks = 1)
        clock = right
        // This process: the last open counts as now, and goes a day later, not 31 days later.
        s.sweep()
        clock = right + DAY_MS - 1
        s.sweep()
        assertTrue(s.hasHead(id(1), lengthOf(c.toLong())))
        clock = right + DAY_MS
        s.sweep()
        assertFalse(s.hasHead(id(1), lengthOf(c.toLong())))
        // The next process, which reads the time from the index: the same.
        clock = right
        val next = store(b)
        assertEquals(1, next.saved().items)
        clock = right + DAY_MS
        next.sweep()
        assertEquals(SavedCopies(0, 0), next.saved())
    }

    @Test
    fun aSweepThatChangesNothingWritesNothingAndAnOpenIsWrittenDown() {
        val s = store()
        put(s, 1, chunks = 1)
        val index = File(File(root, stamp), SealedStore.INDEX)
        assertTrue(index.delete())
        // A lease of an object the store does not keep (a video whose head it could not keep), then a sweep: nothing changed.
        s.open(id(9)).close()
        s.sweep()
        assertFalse("nothing changed: the index is not written again", index.exists())
        clock += HOUR_MS
        s.open(id(1)).close()
        assertTrue("an open of a kept object is", index.isFile)
        assertTrue(index.readText().contains("${id(1)} ") && index.readText().contains(" $clock "))
    }

    @Test
    fun theIndexFollowsWhatIsKeptTheTimeSetRightWhatWentAndWhatTheNextProcessFoundGone() {
        val index = File(File(root, stamp), SealedStore.INDEX)
        // The clock set back: the corrected time is written down, so the next process does not start the day again from its own now.
        val right = clock
        clock = right + 30 * DAY_MS
        put(store(), 1, chunks = 1)
        clock = right
        store().sweep()
        assertTrue(index.readText(), index.readText().lines().any { it.startsWith(id(1) + " ") && it.split(' ')[2] == "$right" })
        clock = right + DAY_MS
        val later = store()
        later.sweep()
        assertEquals(SavedCopies(0, 0), later.saved())
        assertFalse("what went is not in the index", index.readText().contains(id(1)))
        // An object whose map Android took back: the next process writes an index without it.
        put(later, 2, chunks = 1)
        File(File(root, stamp), id(2) + ".map").delete()
        store().sweep()
        assertFalse(index.readText().contains(id(2)))
    }

    @Test
    fun aReaderOfAnOlderHeadDropsNothingOfTheHeadKeptNow() {
        val s = store()
        val length = put(s, 1, chunks = 2)
        val old = head(1).copyOf(CloudFormat.HEADER)
        // The object was read again under a new head, and its first chunk kept again.
        assertTrue(s.putHead(id(1), head(11), length, 0))
        assertTrue(s.putChunk(id(1), 0, sealed(11, 0, length), 0, step))
        s.dropChunk(id(1), 0, old)
        assertTrue("the new head's chunk stays", s.has(id(1), 0))
        s.dropChunk(id(1), 0, head(11).copyOf(CloudFormat.HEADER))
        assertFalse("one under the head kept now goes", s.has(id(1), 0))
    }

    /** [op] runs while a test waits where its folders are deleted: the registry must be free then (a session asks it for its store under its own lock). */
    private fun registryIsFreeWhileDeleting(op: () -> Unit) {
        val deleting = CountDownLatch(1)
        val go = CountDownLatch(1)
        SealedStore.emptying = {
            deleting.countDown()
            go.await(10, TimeUnit.SECONDS)
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val running = pool.submit(op)
            assertTrue(deleting.await(5, TimeUnit.SECONDS))
            val got = pool.submit<SealedStore> { shared("d".repeat(64)) }
            assertTrue("the registry is not held while folders are deleted", runCatching { got.get(2, TimeUnit.SECONDS) }.isSuccess)
            go.countDown()
            running.get(5, TimeUnit.SECONDS)
        } finally {
            go.countDown()
            SealedStore.emptying = null
            pool.shutdownNow()
        }
    }

    @Test
    fun foldersAreSetAsideUnderTheRegistrysLockAndDeletedAfterIt() {
        put(shared(a), 1, chunks = 1)
        put(shared(b), 2, chunks = 1)
        registryIsFreeWhileDeleting { SealedStore.dropOthers(root, b) }
        assertEquals("nothing set aside is left", setOf(b), root.list()!!.toSet())
        put(shared(a), 3, chunks = 1)
        registryIsFreeWhileDeleting { SealedStore.clearAll(root) }
        assertFalse(root.exists())
        put(shared(b), 4, chunks = 1)
        registryIsFreeWhileDeleting { SealedStore.forgetAll(root) }
        assertFalse(root.exists())
    }

    @Test
    fun clearingForgettingAndDroppingNeverHoldTheRegistryWhileAStoreIsBusy() {
        val ops = listOf<() -> Unit>({ SealedStore.dropOthers(root, b) }, { SealedStore.clearAll(root) }, { SealedStore.forgetAll(root) })
        for ((n, op) in ops.withIndex()) {
            val busy = shared(a)
            val length = put(busy, 1, chunks = 1)
            // The store's lock is held (its first load reads every map, a sweep): the op waits for it, never with the registry's lock.
            val held = CountDownLatch(1)
            val writeNow = CountDownLatch(1)
            val written = CountDownLatch(1)
            val go = CountDownLatch(1)
            var wrote: Boolean? = null
            val holder = thread {
                synchronized(busy) {
                    held.countDown()
                    // A write while the op waits: a forgotten store takes none, a cleared one is emptied of it after.
                    writeNow.await(10, TimeUnit.SECONDS)
                    wrote = busy.putHead(id(5), head(5), length, 0)
                    written.countDown()
                    go.await(10, TimeUnit.SECONDS)
                }
            }
            val pool = Executors.newSingleThreadExecutor()
            try {
                assertTrue(held.await(5, TimeUnit.SECONDS))
                val running = thread { op() }
                val until = System.currentTimeMillis() + 5_000
                while (running.state != Thread.State.BLOCKED && System.currentTimeMillis() < until) Thread.sleep(5)
                assertEquals("op $n waits for the busy store", Thread.State.BLOCKED, running.state)
                val got = pool.submit<SealedStore> { shared("d".repeat(64)) }
                assertTrue("op $n: the registry is free meanwhile", runCatching { got.get(2, TimeUnit.SECONDS) }.isSuccess)
                writeNow.countDown()
                assertTrue(written.await(5, TimeUnit.SECONDS))
                assertEquals("op $n: only a clear's store writes on", n == 1, wrote)
                go.countDown()
                running.join(5_000)
                assertFalse(running.isAlive)
                assertEquals("op $n: and keeps nothing of it", SavedCopies(0, 0), busy.saved())
            } finally {
                go.countDown()
                holder.join(5_000)
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun aFolderThatWouldNotMoveAsideIsDeletedAfterTheRegistrysLock() {
        put(shared(b), 2, chunks = 1)
        // Copies a killed process left under another stamp, with no store in this process.
        val other = File(root, "c".repeat(64)).apply { mkdirs() }
        File(other, id(1)).writeBytes(ByteArray(10))
        val killed = File(root, ".gone-9/" + a).apply { mkdirs() }
        var during = false
        SealedStore.renaming = { _, _ -> false }
        SealedStore.emptying = { during = other.exists() }
        try {
            SealedStore.dropOthers(root, b)
        } finally {
            SealedStore.renaming = { from, to -> from.renameTo(to) }
            SealedStore.emptying = null
        }
        assertTrue("not deleted under the lock", during)
        assertFalse("deleted after it", other.exists())
        assertFalse("with what a killed process left", killed.parentFile!!.exists())
        assertTrue(File(root, "$b/${id(2)}").isFile)
    }

    @Test
    fun whatAnotherCallOfThisProcessIsStillSettingAsideIsNeverDeletedUnderIt() {
        put(shared(a), 1, chunks = 1)
        val killed = File(root, ".gone-123/$b").apply { mkdirs() }
        // A clear stopped where it deletes: what it set aside is still there.
        val first = AtomicBoolean(true)
        val deleting = CountDownLatch(1)
        val go = CountDownLatch(1)
        SealedStore.emptying = {
            if (first.getAndSet(false)) {
                deleting.countDown()
                go.await(10, TimeUnit.SECONDS)
            }
        }
        try {
            val clearing = thread { SealedStore.clearAll(root) }
            assertTrue(deleting.await(5, TimeUnit.SECONDS))
            val aside = root.listFiles()!!.single { it.name.startsWith(".gone-") && it.name != ".gone-123" }
            assertTrue(File(aside, a).isDirectory)
            SealedStore.sweepAll(root, { cap }, { free }, { clock })
            SealedStore.dropOthers(root, b)
            assertTrue("this process's own is left to the call that made it", aside.isDirectory)
            assertFalse("another process's goes", killed.parentFile!!.exists())
            go.countDown()
            clearing.join(5_000)
            assertFalse(aside.exists())
        } finally {
            go.countDown()
            SealedStore.emptying = null
        }
    }

    @Test
    fun aForgottenStoresOldViewerDeletesNothingTheNewStoreOfItsStampKeeps() {
        val old = shared(stamp)
        val length = put(old, 1, chunks = 2)
        val lease = old.open(id(1))
        SealedStore.forgetAll(root)
        // Stop using, then the same bucket and code set up again: the same stamp, a new store, which keeps id 1 again.
        val fresh = shared(stamp)
        assertFalse(fresh === old)
        put(fresh, 1, chunks = 2)
        val dir = File(root, stamp)
        // The old viewer goes on: it reads the head again, drops chunks, forgets, sweeps, closes.
        assertFalse(old.putHead(id(1), head(1), length, 0))
        old.dropChunk(id(1), 0)
        old.dropChunk(id(1), 1, head(1).copyOf(CloudFormat.HEADER))
        old.forget(id(1))
        old.sweep()
        lease.close()
        assertTrue(File(dir, id(1)).isFile && File(dir, id(1) + ".map").isFile)
        assertTrue(fresh.has(id(1), 0) && fresh.has(id(1), 1))
        assertEquals("the next process reads it as kept", 1, store().saved().items)
    }

    @Test
    fun aWriteInFlightAtStopUsingLeavesNoFileAndNoFolderBehind() {
        val s = shared(stamp)
        val length = lengthOf(c.toLong())
        // Stop using runs while the write is past its check: the store is forgotten and its folder moved aside before the write makes it again.
        var forgetting: Thread? = null
        SealedStore.writing = {
            SealedStore.writing = null
            forgetting = thread { SealedStore.forgetAll(root) }
            val until = System.currentTimeMillis() + 5_000
            while (forgetting!!.state != Thread.State.BLOCKED && System.currentTimeMillis() < until) Thread.sleep(5)
        }
        try {
            assertFalse(s.putHead(id(1), head(1), length, 0))
        } finally {
            SealedStore.writing = null
        }
        forgetting!!.join(5_000)
        assertFalse("no sealed file and no folder of the forgotten destination", File(root, stamp).exists())
        assertFalse(root.exists())
        // The same, while a new store of the same stamp (set up again at once) keeps that id: its file is not this write's, and stays.
        val old = shared(stamp)
        var fresh: SealedStore? = null
        SealedStore.writing = {
            SealedStore.writing = null
            forgetting = thread { SealedStore.forgetAll(root) }
            val until = System.currentTimeMillis() + 5_000
            while (forgetting!!.state != Thread.State.BLOCKED && System.currentTimeMillis() < until) Thread.sleep(5)
            fresh = shared(stamp).also { put(it, 1, chunks = 1) }
        }
        try {
            assertFalse(old.putHead(id(1), head(1), length, 0))
        } finally {
            SealedStore.writing = null
        }
        forgetting!!.join(5_000)
        assertTrue(File(File(root, stamp), id(1)).isFile)
        assertTrue(fresh!!.has(id(1), 0))
        // A chunk in flight: not kept, and nothing left of it.
        SealedStore.forgetAll(root)
        val playing = shared(stamp)
        val two = put(playing, 2, chunks = 2, kept = emptyList())
        SealedStore.writing = {
            SealedStore.writing = null
            forgetting = thread { SealedStore.forgetAll(root) }
            val until = System.currentTimeMillis() + 5_000
            while (forgetting!!.state != Thread.State.BLOCKED && System.currentTimeMillis() < until) Thread.sleep(5)
        }
        try {
            assertFalse(playing.putChunk(id(2), 1, sealed(2, 1, two), 0, SealedStore.sealedLength(two, 1)))
        } finally {
            SealedStore.writing = null
        }
        forgetting!!.join(5_000)
        assertFalse(root.exists())
    }

    @Test
    fun aStoreForgottenBeforeItsFirstUseLoadsAndMovesNothingOfTheNewStore() {
        val old = shared(stamp)
        // The old store is busy (its lock held) while Stop using forgets it; a new store of the same stamp keeps copies meanwhile, one being written.
        val held = CountDownLatch(1)
        val loadNow = CountDownLatch(1)
        val loaded = CountDownLatch(1)
        val holder = thread {
            synchronized(old) {
                held.countDown()
                loadNow.await(10, TimeUnit.SECONDS)
                old.saved()
                loaded.countDown()
            }
        }
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS))
            val forgetting = thread { SealedStore.forgetAll(root) }
            val until = System.currentTimeMillis() + 5_000
            while (forgetting.state != Thread.State.BLOCKED && System.currentTimeMillis() < until) Thread.sleep(5)
            assertEquals(Thread.State.BLOCKED, forgetting.state)
            val fresh = shared(stamp)
            put(fresh, 1, chunks = 1)
            val dir = File(root, stamp)
            // The new store writing id 2: its data first, its map and index line after.
            val writing = File(dir, id(2)).apply { writeBytes(ByteArray(10)) }
            loadNow.countDown()
            assertTrue(loaded.await(5, TimeUnit.SECONDS))
            forgetting.join(5_000)
            assertFalse(forgetting.isAlive)
            assertTrue("the forgotten store's late first load deletes nothing", writing.isFile)
            assertTrue("and its emptying moves nothing", File(dir, id(1)).isFile)
            assertEquals(1, fresh.saved().items)
        } finally {
            loadNow.countDown()
            holder.join(5_000)
        }
    }

    @Test
    fun whatAKilledProcessLeftSetAsideGoesAtTheStartSweep() {
        put(shared(b), 2, chunks = 1)
        val left = File(root, ".gone-123/" + a).apply { mkdirs() }
        File(left, id(1)).writeBytes(ByteArray(10))
        SealedStore.sweepAll(root, { cap }, { free }, { clock })
        assertEquals(1, shared(b).saved().items)
        assertEquals(setOf(b), root.list()!!.toSet())
    }

    @Test
    fun theCountsAreWhatIsKeptNowAndWhatIsPastItsTimeGoesAtTheCountNeverWhileOpen() {
        val s = shared(stamp)
        put(s, 1, chunks = 1)
        put(s, 2, chunks = 1)
        val lease = s.open(id(2))
        clock += DAY_MS
        assertEquals("both past their day, the one open now still kept", SavedCopies(1, CloudChunks.HEAD + step.toLong()), SealedStore.savedOf(root, stamp, { cap }, { free }, { clock }))
        assertFalse(File(File(root, stamp), id(1)).exists())
        // Its close is an open: a day from now.
        lease.close()
        assertEquals(1, SealedStore.savedOf(root, stamp, { cap }, { free }, { clock }).items)
        clock += DAY_MS
        assertEquals(SavedCopies(0, 0), SealedStore.savedOf(root, stamp, { cap }, { free }, { clock }))
    }

    @Test
    fun theCountsAreTheDestinationInUseOnlyAndAnotherKeysCopiesGoWhenCounted() {
        val old = shared(a)
        put(old, 1, chunks = 1)
        put(shared(b), 2, chunks = 2)
        assertEquals(SavedCopies(1, CloudChunks.HEAD + 2L * step), SealedStore.savedOf(root, b, { cap }, { free }, { clock }))
        assertFalse("the other key's copies went", File(root, a).exists())
        assertFalse(old.putHead(id(3), head(3), lengthOf(c.toLong()), 0))
    }
}
