package com.markfoundry.gallery.cloudgrid

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The previews of the photos Free up space moved are fetched only when asked, on Wi-Fi, one pass at a time, and only those that are missing. */
class PreviewKeeperTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ids(range: IntRange) = range.map(::gridId)

    private class Bucket(val none: Set<String> = emptySet(), val gate: CountDownLatch? = null) {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val opened = java.util.concurrent.atomic.AtomicInteger()
        val kept: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        fun source(): PreviewSource {
            opened.incrementAndGet()
            val shut = CountDownLatch(1)
            return object : PreviewSource {
                override suspend fun keep(objectId: String): PreviewEnd = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    asked += objectId
                    if (shut.count == 0L) return@withContext PreviewEnd.DOWN
                    if (gate != null) {
                        // A fetch out on the network: ended by the session closing, or by the test.
                        while (gate.count > 0 && shut.count > 0) shut.await(10, TimeUnit.MILLISECONDS)
                        if (shut.count == 0L) return@withContext PreviewEnd.DOWN
                    }
                    if (objectId in none) return@withContext PreviewEnd.NONE
                    kept += objectId
                    PreviewEnd.KEPT
                }

                override fun close() = shut.countDown()
            }
        }
    }

    private var clock = 0L
    private var wifi = true
    private var wanted = (1..6).map { moved(it) }
    private val passes = PreviewPasses()

    private fun keeper(bucket: Bucket) = PreviewKeeper(
        wanted = { wanted }, kept = { KeptPreviews(bucket.kept.toSet(), bucket.kept.size * PreviewKeeper.ABOUT_BYTES) }, unmetered = { wifi },
        passes = passes, previews = { onNone -> MovePreviews({ bucket.source() }, onNone = onNone, atOnce = 1, unmetered = { true }) }, nowMs = { clock },
    )

    private fun settle(test: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!test()) {
            assertTrue("timed out", System.currentTimeMillis() < end)
            Thread.sleep(5)
        }
    }

    @Test
    fun aPassAsksForWhatIsMissingAndOnlyOnWiFiAndNeverTwiceAtOnce() {
        val bucket = Bucket(none = setOf(gridId(2)))
        bucket.kept += gridId(1)
        val k = keeper(bucket)
        wifi = false
        assertFalse("mobile data or offline: no session, no request", k.kick())
        assertEquals(0, bucket.opened.get())
        wifi = true
        assertTrue(k.kick())
        settle { bucket.kept.size == 5 }
        assertEquals("not the one already kept", ids(2..6).toSet(), bucket.asked.toSet())
        // Straight after a pass a kick does nothing (a pass that got little is not run again and again), and nothing runs by itself.
        settle { !k.kick() }
        Thread.sleep(200)
        assertEquals(1, bucket.opened.get())
        clock += PreviewKeeper.GAP_MS
        // All that is left has no preview in the bucket, which is remembered: no session is opened to ask for it again.
        assertTrue(k.kick())
        Thread.sleep(200)
        assertEquals(1, bucket.opened.get())
        // Free up space moved more: the next ask fetches those.
        wanted = wanted + moved(7)
        clock += PreviewKeeper.GAP_MS
        settle { k.kick() }
        settle { gridId(7) in bucket.kept }
        assertEquals(listOf(gridId(7)), bucket.asked.drop(5))
    }

    @Test
    fun aKickWhileAPassRunsDoesNothingAndStopUsingEndsItAndLeavesTheKeeperUsable() {
        val gate = CountDownLatch(1)
        val bucket = Bucket(gate = gate)
        val k = keeper(bucket)
        assertTrue(k.kick())
        settle { bucket.asked.size == 1 }
        assertFalse("one pass at a time", k.kick())
        passes.stop()
        k.forget()
        assertEquals("no request after Stop using", 1, bucket.asked.size)
        assertTrue(bucket.kept.isEmpty())
        // Another bucket set up later: the keeper works again.
        gate.countDown()
        clock += PreviewKeeper.GAP_MS
        settle { k.kick() }
        settle { bucket.kept.size == 6 }
    }

    @Test
    fun aTileOnScreenWithNoPictureAsksForOneButNotForEveryTile() {
        val bucket = Bucket()
        val k = keeper(bucket)
        // An ask that could not start a pass (no Wi-Fi) does not use up the minute.
        wifi = false
        k.missed(gridId(5))
        k.missed(gridId(3))
        assertEquals(0, bucket.opened.get())
        wifi = true
        k.missed(gridId(4))
        settle { bucket.kept.size == 6 }
        assertEquals("the tiles that were on screen first, the latest first", listOf(gridId(4), gridId(3), gridId(5)), bucket.asked.take(3))
        // A pass started: for a minute a tile with no picture starts none.
        wanted = wanted + moved(7) + moved(8)
        clock += PreviewKeeper.MISS_GAP_MS - 1
        k.missed(gridId(7))
        Thread.sleep(150)
        assertFalse(gridId(7) in bucket.asked)
        clock += 1
        k.missed(gridId(8))
        settle { gridId(8) in bucket.kept }
    }

    /** Tiles that come on screen with no picture while a pass runs are not left for a later ask: one pass for them follows at once. */
    @Test
    fun tilesMissedWhileAPassRunsGetAPassOfTheirOwnStraightAfterIt() {
        val gate = CountDownLatch(1)
        val bucket = Bucket(gate = gate)
        val k = keeper(bucket)
        wanted = (1..3).map { moved(it) }
        assertTrue(k.kick())
        settle { bucket.asked.size == 1 }
        // Free up space moved two more while the pass was out, and their tiles are on screen.
        wanted = wanted + moved(8) + moved(9)
        k.missed(gridId(9))
        k.missed(gridId(8))
        gate.countDown()
        settle { bucket.kept.size == 5 }
        assertEquals("first the plan, then the two tiles, latest first", ids(1..3) + listOf(gridId(8), gridId(9)), bucket.asked.toList())
        assertEquals("a pass of its own", 2, bucket.opened.get())
        Thread.sleep(150)
        assertEquals("and no more than that", 2, bucket.opened.get())
    }

    /** A photo still in this phone's Trash draws its own thumbnail, so its preview is not fetched, unless its tile asked for one after all. */
    @Test
    fun aPhotoStillInTrashIsNotFetchedUnlessItsTileAsked() {
        val items = listOf(moved(1, trashUntil = 99), moved(2), moved(3, trashUntil = 99))
        val nothing = KeptPreviews(emptySet(), 0)
        assertEquals(listOf(gridId(2)), PreviewKeeper.plan(items, nothing, emptySet(), emptyList()))
        assertEquals("Trash was emptied under it: the tile asked", listOf(gridId(3), gridId(2)), PreviewKeeper.plan(items, nothing, emptySet(), listOf(gridId(3))))
    }

    @Test
    fun thePlanIsTheMissedThenTheNewestWhileTheFolderHasRoom() {
        val items = (1..6).map { moved(it) } + moved(9).copy(lost = true)
        val none = setOf(gridId(6))
        val kept = KeptPreviews(setOf(gridId(1)), 0)
        // moved(n) was taken n days before the newest: 2 is the newest that is missing.
        assertEquals(listOf(gridId(5), gridId(2), gridId(3), gridId(4)), PreviewKeeper.plan(items, kept, none, missed = listOf(gridId(1), gridId(5))))
        assertEquals("room for two more", listOf(gridId(5), gridId(2), gridId(3)), PreviewKeeper.plan(items, kept, none, listOf(gridId(5)), fillBytes = 2 * PreviewKeeper.ABOUT_BYTES))
        val full = KeptPreviews(setOf(gridId(1)), PreviewKeeper.FILL_BYTES)
        assertEquals("a full folder: only what is on screen, which the store makes room for", listOf(gridId(5)), PreviewKeeper.plan(items, full, none, listOf(gridId(5))))
        assertEquals(emptyList<String>(), PreviewKeeper.plan(items, full, none, emptyList()))
        assertEquals(2, PreviewKeeper.plan(items, kept, none, emptyList(), max = 2).size)
        assertEquals("a lost photo has no copy to show, one object is asked for once", listOf(gridId(2)), PreviewKeeper.plan(listOf(moved(2), moved(2), moved(9).copy(lost = true)), KeptPreviews(emptySet(), 0), emptySet(), emptyList()))
    }

    @Test
    fun whatIsKeptIsReadFromTheFolderNamesAlone() {
        val root = tmp.newFolder("cloud-thumbs")
        val stamp = File(root, "stamp-1").apply { mkdirs() }
        File(stamp, gridId(1)).writeBytes(ByteArray(10))
        File(stamp, gridId(2)).writeBytes(ByteArray(5))
        File(stamp, "recent").writeText("x")
        File(stamp, gridId(3) + ".7.tmp").writeBytes(ByteArray(3))
        File(root, "note").writeText("x")
        val kept = KeptPreviews.read(root)
        assertEquals(setOf(gridId(1), gridId(2)), kept.ids)
        assertEquals(15L, kept.bytes)
        assertEquals(0, KeptPreviews.read(File(root, "none")).ids.size)
    }
}
