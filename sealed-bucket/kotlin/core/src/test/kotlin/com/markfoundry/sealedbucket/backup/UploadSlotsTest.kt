package com.markfoundry.sealedbucket.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which file starts next when several upload at once (docs/CLOUD_BACKUP.md 13.11), with the real sizes: 8 MiB parts, a lane for files under 32 MiB. */
class UploadSlotsTest {
    private val mib = 1024L * 1024
    private val part = 8 * mib
    private val photo = 5 * mib
    private val video = 900 * mib

    /** Files of [sizes], in the plan's order, each holding one 8 MiB part. */
    private fun slots(n: Int, vararg sizes: Long) = UploadSlots(n, n * part).also { s -> sizes.forEachIndexed { i, size -> s.add(i, size, part) } }

    private fun UploadSlots.takeAll(): List<Int> = generateSequence { take() }.toList()

    @Test
    fun oneSlotTakesTheFilesOneAtATimeInThePlansOrderWhateverTheirSize() {
        val s = slots(1, video, photo, video, photo)
        for (i in 0..3) {
            assertEquals(listOf(i), s.takeAll())
            s.ended(i)
        }
        assertNull(s.take())
    }

    @Test
    fun bigFilesLeaveTheLastSlotToTheSmallOnesWhileOneWaits() {
        val s = slots(3, video, video, video, photo, photo)
        assertEquals("two videos and a photo, never three videos", listOf(0, 1, 3), s.takeAll())
        s.ended(3)
        assertEquals("the photo that ended makes room for the next photo, not for the third video", listOf(4), s.takeAll())
        s.ended(4)
        assertEquals("no photo is left: the third video takes the lane", listOf(2), s.takeAll())
    }

    @Test
    fun whenNoSmallFileIsLeftBigFilesTakeEverySlot() {
        val s = slots(4, video, video, video, video, video)
        assertEquals(listOf(0, 1, 2, 3), s.takeAll())
        s.ended(2)
        assertEquals(listOf(4), s.takeAll())
    }

    @Test
    fun eachKindKeepsThePlansOrderAndTheEarlierOfTheTwoGoesFirst() {
        val s = slots(2, photo, video, photo, video, photo)
        assertEquals(listOf(0, 1), s.takeAll())
        s.ended(0)
        assertEquals("the next photo, the video behind it waits for its own slot", listOf(2), s.takeAll())
        s.ended(1)
        assertEquals(listOf(3), s.takeAll())
        s.ended(2)
        assertEquals(listOf(4), s.takeAll())
    }

    @Test
    fun aFileJustUnderTheLineIsSmallAndOneAtItIsBig() {
        val s = slots(2, UploadSlots.SMALL_BELOW, UploadSlots.SMALL_BELOW, UploadSlots.SMALL_BELOW - 1)
        assertEquals("one big file, then the small one in the lane", listOf(0, 2), s.takeAll())
    }

    @Test
    fun aFileWhosePartPassesTheBudgetRunsAloneOrBesideOneSmallFile() {
        // A file over about 75 GB has parts over 8 MiB (here the most, 64 MiB): with 3 slots the budget is 24 MiB.
        val s = UploadSlots(3, 3 * part)
        s.add(0, 600_000 * mib, 64 * mib)
        s.add(1, video, part)
        s.add(2, photo, part)
        s.add(3, photo, part)
        assertEquals("the giant starts alone, and the lane still takes one photo beside it; nothing else fits", listOf(0, 2), s.takeAll())
        s.ended(2)
        assertEquals(listOf(3), s.takeAll())
        s.ended(0)
        assertEquals(listOf(1), s.takeAll())
    }

    @Test
    fun aGiantWaitsUntilNothingElseRuns() {
        val s = UploadSlots(3, 3 * part)
        s.add(0, video, part)
        s.add(1, 600_000 * mib, 64 * mib)
        s.add(2, video, part)
        assertEquals("the giant does not fit beside the video, and the video behind it keeps its turn", listOf(0), s.takeAll())
        s.ended(0)
        assertEquals(listOf(1), s.takeAll())
        s.ended(1)
        assertEquals(listOf(2), s.takeAll())
    }

    @Test
    fun aFileThatHoldsNoMemoryStillWaitsForASlot() {
        val s = UploadSlots(2, 2 * part)
        s.add(0, video, part)
        s.add(1, video, 0)
        s.add(2, video, 0)
        assertEquals(listOf(0, 1), s.takeAll())
    }

    @Test
    fun aLimitNarrowsTheSlotsOnlyForTheAskAndNeverBelowOne() {
        val s = slots(3, photo, photo, photo, photo)
        assertEquals(listOf(0), generateSequence { s.take(1) }.toList())
        assertEquals("two in flight is over a limit of one", null, s.take(1))
        assertEquals(listOf(1), generateSequence { s.take(2) }.toList())
        assertEquals("the files' own slots are the most, whatever is asked", listOf(2), generateSequence { s.take(99) }.toList())
        s.ended(0)
        s.ended(1)
        s.ended(2)
        assertEquals("none or less is one", listOf(3), generateSequence { s.take(0) }.toList())
    }

    @Test
    fun theLaneForSmallFilesFollowsTheNarrowedCount() {
        val s = slots(3, video, video, photo)
        assertEquals("two slots: one video and the photo's lane, not two videos", listOf(0, 2), generateSequence { s.take(2) }.toList())
        s.ended(0)
        s.ended(2)
        assertEquals("one slot: the next file, whatever its size", listOf(1), generateSequence { s.take(1) }.toList())
    }

    @Test
    fun anEndThatIsNotRunningChangesNothing() {
        val s = slots(1, photo, photo)
        assertEquals(listOf(0), s.takeAll())
        s.ended(1)
        assertNull(s.take())
    }

    @Test
    fun atRandomTheSlotsTheLaneAndTheBudgetHoldAndEveryFileStarts() {
        for (seed in 1L..200L) {
            val rnd = java.util.Random(seed)
            val n = 1 + rnd.nextInt(UploadSlots.MAX)
            val budget = n * part
            val count = 1 + rnd.nextInt(40)
            val sizes = LongArray(count) {
                when (rnd.nextInt(10)) {
                    0 -> 80_000L * mib
                    in 1..3 -> (32 + rnd.nextInt(4000)) * mib
                    else -> rnd.nextInt(32 * 1024) * 1024L
                }
            }
            val memory = LongArray(count) { if (sizes[it] > 70_000L * mib) 9 * mib + rnd.nextInt(56) * mib else part }
            val s = UploadSlots(n, budget)
            for (i in 0 until count) s.add(i, sizes[i], memory[i])
            val running = LinkedHashSet<Int>()
            val started = HashSet<Int>()
            var steps = 0
            while (started.size < count || running.isNotEmpty()) {
                assertTrue("seed $seed never ends", steps++ < 10_000)
                for (i in s.takeAll()) {
                    assertTrue("seed $seed started $i twice", started.add(i))
                    running += i
                }
                val small = { i: Int -> sizes[i] < UploadSlots.SMALL_BELOW }
                assertTrue("seed $seed: ${running.size} at once with $n slots", running.size <= n)
                val smallWaiting = (0 until count).any { it !in started && small(it) }
                if (n >= 2 && smallWaiting) assertTrue("seed $seed: big files took the lane", running.count { !small(it) } <= n - 1)
                // Within the budget, or one file alone over it; either way at most one small file more (the lane's).
                val held = running.sumOf { memory[it] }
                if (running.isNotEmpty()) assertTrue("seed $seed: $held held", held <= maxOf(budget, running.maxOf { memory[it] }) + part)
                if (memory.all { it == part }) assertTrue("seed $seed: $held held with parts of 8 MiB only", held <= budget)
                assertTrue("seed $seed: nothing runs and nothing starts", running.isNotEmpty() || started.size == count)
                if (running.isNotEmpty()) {
                    val done = running.elementAt(rnd.nextInt(running.size))
                    running -= done
                    s.ended(done)
                }
            }
        }
    }
    @Test
    fun aLimitOnBigFilesHoldsThemToThatManyWhateverIsFreeAndSmallOnesAreNotCounted() {
        val s = slots(4, video, video, photo, photo, photo, video)
        assertEquals("one video, and the photos fill the rest", listOf(0, 2, 3, 4), generateSequence { s.take(4, bigLimit = 1) }.toList())
        s.ended(2); s.ended(3); s.ended(4)
        assertEquals("three slots are free and no photo waits: still no second video", null, s.take(4, bigLimit = 1))
        s.ended(0)
        assertEquals(listOf(1), generateSequence { s.take(4, bigLimit = 1) }.toList())
        assertEquals("without the limit the next one starts beside it", 5, s.take(4))
    }

    @Test
    fun underOneBigFilesGoAloneAfterEverySmallFile() {
        // Videos first in the plan, and still every photo goes before them: a run that can be cut short copies what is sure to fit first.
        val s = slots(4, video, video, photo, photo, photo, photo, photo)
        assertEquals("the photos, four at once", listOf(2, 3, 4, 5), generateSequence { s.take(4, bigLimit = 0) }.toList())
        s.ended(2)
        assertEquals("the last photo, and no video beside photos", listOf(6), generateSequence { s.take(4, bigLimit = 0) }.toList())
        s.ended(3); s.ended(4); s.ended(5)
        assertEquals("one photo is still in flight: the video waits for the line", null, s.take(4, bigLimit = 0))
        s.ended(6)
        assertEquals("then one video, alone", listOf(0), generateSequence { s.take(4, bigLimit = 0) }.toList())
        s.ended(0)
        assertEquals(listOf(1), generateSequence { s.take(4, bigLimit = 0) }.toList())
        s.ended(1)
        assertEquals(null, s.take(4, bigLimit = 0))
        // A photo that waits again (it gave its slot back) goes beside a video that is in flight, as ever: nothing ever stalls.
        val t = slots(4, video, photo)
        assertEquals(listOf(1), generateSequence { t.take(4, bigLimit = 0) }.toList())
        t.ended(1)
        assertEquals(listOf(0), generateSequence { t.take(4, bigLimit = 0) }.toList())
        t.putBack(1, 1, 1)
        assertEquals(1, t.take(4, bigLimit = 0))
        // Only videos: one at a time.
        val v = slots(2, video, video)
        assertEquals(listOf(0), generateSequence { v.take(2, bigLimit = 0) }.toList())
    }
}
