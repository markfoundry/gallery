package com.markfoundry.gallery.cloudgrid

import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbResult
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The previews of moved photos are kept best effort: a pass is bounded, and it can always be ended. */
class MovePreviewsTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Source(val none: Set<String> = emptySet(), val down: Set<String> = emptySet(), val throwAt: String? = null, val stallAt: String? = null) : PreviewSource {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var closed = 0
        val atOnce = java.util.concurrent.atomic.AtomicInteger()
        var most = 0

        override suspend fun keep(objectId: String): PreviewEnd {
            asked += objectId
            synchronized(this) { most = maxOf(most, atOnce.incrementAndGet()) }
            try {
                if (objectId == throwAt) throw java.io.IOException("IMG_1.jpg")
                if (objectId == stallAt) kotlinx.coroutines.awaitCancellation()
                kotlinx.coroutines.delay(5)
                return when (objectId) {
                    in none -> PreviewEnd.NONE
                    in down -> PreviewEnd.DOWN
                    else -> PreviewEnd.KEPT
                }
            } finally {
                atOnce.decrementAndGet()
            }
        }

        override fun close() {
            closed++
        }
    }

    private fun <T> go(block: suspend () -> T): T = runBlocking { withTimeout(30_000) { block() } }

    private fun ids(range: IntRange) = range.map(::gridId)

    @Test
    fun eachPreviewIsAskedForOnceAFewAtATimeAndTheSessionIsClosed() {
        val source = Source(none = setOf(gridId(2)))
        val warned = ArrayList<String>()
        val kept = go { MovePreviews({ source }, { warned += it }, unmetered = { true }).keep(ids(1..40)) }
        assertEquals(39, kept)
        assertEquals(ids(1..40).sorted(), source.asked.sorted())
        assertTrue("more than one at a time, never more than the store's lanes: ${source.most}", source.most in 2..MovePreviews.AT_ONCE)
        assertEquals(1, source.closed)
        assertEquals("counts only", listOf("keep: 39 of 40 previews kept"), warned)
    }

    /** A backup makes no thumbnail of some files (a RAW): any number of those in a row is no reason to leave the rest. */
    @Test
    fun photosWithNoPreviewInTheBucketDoNotEndThePass() {
        val source = Source(none = ids(1..20).toSet())
        assertEquals(5, go { MovePreviews({ source }, atOnce = 1, unmetered = { true }).keep(ids(1..25)) })
        assertEquals(25, source.asked.size)
    }

    @Test
    fun aBucketThatCannotBeAskedIsLeftAfterAFewPhotosWhateverCameBetween() {
        val down = Source(down = ids(1..40).toSet())
        assertEquals(0, go { MovePreviews({ down }, atOnce = 1, unmetered = { true }).keep(ids(1..40)) })
        assertEquals("not forty requests to a bucket that does not answer", MovePreviews.MAX_DOWN, down.asked.size)
        assertEquals(1, down.closed)
        // One that answered between two that did not does not start the count again.
        val crawling = Source(down = setOf(gridId(1), gridId(3), gridId(5)))
        assertEquals(2, go { MovePreviews({ crawling }, atOnce = 1, unmetered = { true }).keep(ids(1..40)) })
        assertEquals(5, crawling.asked.size)
    }

    /** Wi-Fi died after the move: a fetch that never answers costs the pass its time limit and no more, and the session is closed. */
    @Test
    fun aStoreThatStallsEndsAtTheTimeLimit() {
        val stalled = Source(stallAt = gridId(2))
        val warned = ArrayList<String>()
        val start = System.nanoTime()
        val kept = go { MovePreviews({ stalled }, { warned += it }, limitMs = 300, atOnce = 1, unmetered = { true }).keep(ids(1..9)) }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(1, kept)
        assertTrue("ended at the limit, not at the fetch: $ms ms", ms in 250..5_000)
        assertEquals(listOf(gridId(1), gridId(2)), stalled.asked.toList())
        assertEquals(1, stalled.closed)
        assertEquals(listOf("keep: left at the time limit", "keep: 1 of 9 previews kept"), warned)
    }

    /**
     * A fetch as the real one is: a blocking read on a thread, which no cancel reaches and only closing the session ends. Each KEPT
     * writes a file in [folder], as the thumbnail store does.
     */
    private class Blocking(val blockAt: Set<String>, val folder: java.io.File? = null) : PreviewSource {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val shut = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.atomic.AtomicInteger()

        override suspend fun keep(objectId: String): PreviewEnd = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            asked += objectId
            if (shut.count == 0L) return@withContext PreviewEnd.DOWN
            // Bounded, so a pass that does not close its session fails its test instead of hanging it.
            if (objectId in blockAt) return@withContext if (shut.await(8, java.util.concurrent.TimeUnit.SECONDS)) PreviewEnd.DOWN else PreviewEnd.KEPT
            folder?.let {
                it.mkdirs()
                java.io.File(it, objectId).writeText("x")
            }
            PreviewEnd.KEPT
        }

        override fun close() {
            closed.incrementAndGet()
            shut.countDown()
        }
    }

    private fun ms(since: Long) = (System.nanoTime() - since) / 1_000_000

    /** Wi-Fi died with requests out: the limit closes the session, which ends them, and the pass is back at the limit, not at the sockets' own. */
    @Test
    fun aFetchBlockedInAThreadIsEndedByClosingTheSessionAtTheLimit() {
        val stuck = Blocking(blockAt = setOf(gridId(2), gridId(3)))
        val warned = ArrayList<String>()
        val start = System.nanoTime()
        val kept = go { MovePreviews({ stuck }, { warned += it }, limitMs = 300, atOnce = 2, unmetered = { true }).keep(ids(1..9)) }
        assertEquals(1, kept)
        assertTrue("back at the limit: ${ms(start)} ms", ms(start) in 250..4_000)
        assertEquals("closed once, by the limit", 1, stuck.closed.get())
        assertEquals("no fetch after the limit", 3, stuck.asked.size)
        assertEquals("keep: left at the time limit", warned[0])
    }

    /** A pass cancelled from outside closes its session at once too, before it waits for what is out. */
    @Test
    fun aPassCancelledFromOutsideClosesItsSessionFirst() {
        val stuck = Blocking(blockAt = setOf(gridId(1)))
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val job = scope.launch { MovePreviews({ stuck }, atOnce = 1, unmetered = { true }).keep(ids(1..9)) }
        while (stuck.asked.isEmpty()) Thread.sleep(5)
        val start = System.nanoTime()
        go { job.cancelAndJoin() }
        assertTrue("ended by the close, not by the fetch: ${ms(start)} ms", ms(start) < 4_000)
        assertEquals(1, stuck.closed.get())
        assertEquals(1, stuck.asked.size)
    }

    /** Stop using in the middle of a pass: no further request, and no preview written after it returned, into a folder that is gone. */
    @Test
    fun stopUsingEndsAPassAndTheOneThatWaitedAndNoPreviewIsWrittenAfter() {
        val folder = java.io.File(tmp.root, "cloud-thumbs")
        val first = Blocking(blockAt = setOf(gridId(3)), folder = folder)
        var secondOpened = 0
        val passes = PreviewPasses()
        passes.start(ids(1..9)) { MovePreviews({ first }, atOnce = 1, unmetered = { true }) }
        passes.start(ids(11..19)) { MovePreviews({ secondOpened++; Blocking(emptySet(), folder) }, unmetered = { true }) }
        while (first.asked.size < 3) Thread.sleep(5)
        assertEquals("one pass at a time: the second waits", 0, secondOpened)
        val start = System.nanoTime()
        passes.stop()
        assertTrue("stopped by closing: ${ms(start)} ms", ms(start) < 4_000)
        assertEquals(1, first.closed.get())
        // The bucket's caches go now, as Stop using does next.
        assertTrue(folder.deleteRecursively())
        Thread.sleep(300)
        assertFalse("nothing writes a preview back", folder.exists())
        assertEquals("no further request", 3, first.asked.size)
        assertEquals("the pass that waited never opened a session", 0, secondOpened)
        // And a pass after it runs as ever.
        val later = Blocking(emptySet())
        go { passes.start(ids(1..2)) { MovePreviews({ later }, unmetered = { true }) }.join() }
        assertEquals(2, later.asked.size)
    }

    @Test
    fun twoPassesNeverRunAtOnce() {
        val live = java.util.concurrent.atomic.AtomicInteger()
        var most = 0
        fun source() = object : PreviewSource {
            init {
                synchronized(live) { most = maxOf(most, live.incrementAndGet()) }
            }

            override suspend fun keep(objectId: String): PreviewEnd {
                kotlinx.coroutines.delay(5)
                return PreviewEnd.KEPT
            }

            override fun close() {
                live.decrementAndGet()
            }
        }
        val passes = PreviewPasses()
        val jobs = (1..3).map { passes.start(ids(1..8)) { MovePreviews({ source() }, unmetered = { true }) } }
        go { jobs.forEach { it.join() } }
        assertEquals(1, most)
    }

    /** Tiles that drew "not saved on this phone" before their preview was there are told to ask again: as a pass goes, and at its end. */
    @Test
    fun theTilesAreToldWhenPreviewsWereKept() {
        var told = 0
        assertEquals(50, go { MovePreviews({ Source() }, atOnce = 1, onKept = { told++ }, unmetered = { true }).keep(ids(1..50)) })
        assertEquals("at 24, at 48 and at the end", 3, told)
        told = 0
        go { MovePreviews({ Source(none = ids(1..5).toSet()) }, onKept = { told++ }, unmetered = { true }).keep(ids(1..5)) }
        assertEquals("none kept: no tile has a new picture", 0, told)
    }

    @Test
    fun nothingItThrowsLeavesItAndNoSessionMeansNoPreview() {
        val warned = ArrayList<String>()
        val broken = Source(throwAt = gridId(2))
        assertEquals(1, go { MovePreviews({ broken }, { warned += it }, atOnce = 1, unmetered = { true }).keep(ids(1..3)) })
        assertEquals(1, broken.closed)
        assertEquals("the class, never the words", "keep: the previews could not be kept, IOException", warned[0])
        assertEquals(0, go { MovePreviews({ null }, unmetered = { true }).keep(ids(1..1)) })
        assertEquals(0, go { MovePreviews({ throw IllegalStateException("no key") }, unmetered = { true }).keep(ids(1..1)) })
        var opened = 0
        assertEquals("no photo to keep one of: no session is opened", 0, go { MovePreviews({ opened++; Source() }, unmetered = { true }).keep(emptyList()) })
        assertEquals(0, opened)
    }

    /** The thumbnail store keeps nothing on a nearly full phone: no session is opened, and a phone that fills up mid-pass ends it. */
    @Test
    fun aPhoneWithNoRoomAsksTheBucketForNothing() {
        val warned = ArrayList<String>()
        var opened = 0
        val kept = go { MovePreviews({ opened++; Source() }, { warned += it }, room = { false }, unmetered = { true }).keep(ids(1..2)) }
        assertEquals(0, kept)
        assertEquals(0, opened)
        assertEquals(listOf("keep: no room on this phone to keep 2 previews"), warned)
        val filling = Source()
        assertEquals(3, go { MovePreviews({ filling }, room = { filling.asked.size < 3 }, atOnce = 1, unmetered = { true }).keep(ids(1..9)) })
    }

    /** A pass nobody told about the network takes it for not Wi-Fi: wiring that is dropped fetches nothing, instead of fetching on mobile data. */
    @Test
    fun aPassThatIsNotToldTheNetworkIsWiFiFetchesNothing() {
        val source = Source()
        assertEquals(0, go { MovePreviews({ source }, atOnce = 1).keep(ids(1..9)) })
        assertTrue(source.asked.isEmpty())
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
        val text = java.io.File(main, "cloudgrid/MovePreviews.kt").readText()
        assertTrue("the phone's pass is not Wi-Fi by default either", "onNone: (String) -> Unit = {}, unmetered: () -> Boolean = { false }): MovePreviews {" in text)
        assertTrue(Regex("onNone = onNone, unmetered = unmetered\\b").containsMatchIn(text))
    }

    /** Wi-Fi went and mobile data took over in the middle of a pass: no further preview is fetched. */
    @Test
    fun aNetworkThatTurnsMeteredMidPassEndsIt() {
        val source = Source()
        assertEquals(3, go { MovePreviews({ source }, atOnce = 1, unmetered = { source.asked.size < 3 }).keep(ids(1..9)) })
        assertEquals(3, source.asked.size)
        // Text only: the real fetch is also told never to use a metered link, which the thumbnail store checks itself for each one.
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "app/src/main/kotlin/com/markfoundry/gallery") }.first { it.isDirectory }
        assertTrue("visit.thumbs.jpeg(objectId, allowMetered = false)" in java.io.File(main, "cloudgrid/MovePreviews.kt").readText())
    }

    @Test
    fun onlyABucketThatCouldNotBeAskedCountsAgainstThePass() {
        assertEquals(PreviewEnd.KEPT, MovePreviews.endOf(ThumbResult.Jpeg(ByteArray(1))))
        assertEquals(PreviewEnd.NONE, MovePreviews.endOf(ThumbResult.None))
        assertEquals(PreviewEnd.NONE, MovePreviews.endOf(ThumbResult.Damaged))
        assertEquals(PreviewEnd.DOWN, MovePreviews.endOf(ThumbResult.Unavailable(OpenWhy.CLOSED)))
    }
}
