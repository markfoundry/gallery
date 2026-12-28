package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import com.markfoundry.gallery.backup.cloud.library.ThumbResult
import com.markfoundry.gallery.backup.cloud.library.ThumbSource
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudThumbsTest {
    private val base = CloudThumb(testId(1), 256, isPrivate = false, video = false, hasThumb = true, paper = 0x11, ink = 0x22)

    private class CountingSource(private val result: ThumbResult = ThumbResult.None, private val onCall: suspend () -> Unit = {}) : ThumbSource {
        val calls = AtomicInteger()
        val lastMetered = AtomicInteger(-1)

        override suspend fun jpeg(id: String, allowMetered: Boolean): ThumbResult {
            calls.incrementAndGet()
            lastMetered.set(if (allowMetered) 1 else 0)
            onCall()
            return result
        }
    }

    // ---- the key: what makes two tiles the same picture

    @Test
    fun theKeyIsTheSameForTheSameRequestAndDiffersInEveryPart() {
        assertEquals(base.cacheKey, base.copy().cacheKey)
        val others = listOf(
            base.copy(id = testId(2)), base.copy(sizePx = 320), base.copy(isPrivate = true), base.copy(hasThumb = false),
            base.copy(marks = CloudThumbs.MARK_PHONE), base.copy(marks = CloudThumbs.MARK_LOST), base.copy(older = 2), base.copy(older = 3),
            base.copy(paper = 0x33), base.copy(ink = 0x44),
        )
        assertEquals("every part of the request is in the key", others.size + 1, (others + base).map { it.cacheKey }.toSet().size)
    }

    @Test
    fun aNotNowTileIsNeverKeptAndTheScreensReturnAsksAgainUnderTheSameKey() {
        // Review of 28 Dec: a tile in flight when the screen went off came back "not now" (the session closed), was drawn as the placeholder and kept.
        for (why in OpenWhy.entries) assertFalse(why.name, CloudThumbs.keep(ThumbResult.Unavailable(why)))
        for (answer in listOf(ThumbResult.None, ThumbResult.Damaged, ThumbResult.Jpeg(ByteArray(4)))) assertTrue(answer.toString(), CloudThumbs.keep(answer))
        val fetcher = source("ui/cloudlib/CloudThumbFetcher.kt")
        assertTrue("the fetcher marks what is not kept", fetcher.contains("bitmap.asImage(shareable = CloudThumbs.keep(result))"))
        // The next return asks again; a kept picture is found in memory under the same key.
        assertNotEquals(base, base.copy(wake = 1))
        assertEquals(base.cacheKey, base.copy(wake = 1).cacheKey)
        val grid = source("ui/cloudlib/CloudLibraryScreen.kt")
        assertTrue("the grid's tiles carry the returns", grid.contains("val wake = rememberReturns()") && grid.contains("remember(tiles, loader, paper, ink, wake,") && grid.contains("wake = wake,"))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertEquals("every poster of the viewer carries its returns", 3, Regex("""CloudThumb\(id, POSTER_PX, [^\n]*wake = returns\)""").findAll(viewer).count())
        assertEquals(3, Regex("""remember\(id, facts, paper, ink[^)]*, returns\)""").findAll(viewer).count())
    }

    private fun source(rel: String) = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == rel }.second)

    @Test
    fun aPrivateTileNeverSharesAKeyWithASharpOne() {
        // The memory cache is looked up by key: a blurred request must not be answered by the sharp bitmap of the same item, nor the other way round.
        for (variant in listOf(base, base.copy(marks = 1, older = 2), base.copy(hasThumb = false), base.copy(video = true))) {
            assertNotEquals(variant.cacheKey, variant.copy(isPrivate = true).cacheKey)
            assertTrue(variant.copy(isPrivate = true).cacheKey.contains("~blur"))
            assertFalse(variant.cacheKey.contains("~blur"))
        }
    }

    @Test
    fun theKeyHoldsNoNameOrPath() {
        assertTrue(base.cacheKey.startsWith("cloud:" + base.id))
        assertFalse(base.cacheKey.contains("/"))
    }

    // ---- blur: a private request never returns the sharp picture

    @Test
    fun aSharpRequestGetsThePictureAndAPrivateOneOnlyItsBlur() {
        assertEquals("sharp", CloudThumbs.finished(false, "sharp") { "blur" })
        assertEquals("blur", CloudThumbs.finished(true, "sharp") { "blur" })
        assertNull(CloudThumbs.finished<String>(false, null) { "blur" })
        assertNull(CloudThumbs.finished<String>(true, null) { "blur" })
    }

    @Test
    fun aBlurThatFailsGivesNothingNeverTheSharpPicture() {
        assertNull("a blur with no result returns nothing", CloudThumbs.finished(true, "sharp") { null })
        val thrown = assertThrows(IllegalStateException::class.java) { CloudThumbs.finished(true, "sharp") { error("could not blur") } }
        assertEquals("could not blur", thrown.message)
    }

    // ---- lanes and marks

    @Test
    fun fourLanesOnAnUnmeteredNetworkAndTwoOnMobileData() {
        assertEquals(4, CloudThumbs.lanes(allowMetered = false))
        assertEquals(2, CloudThumbs.lanes(allowMetered = true))
    }

    @Test
    fun aLostItemShowsItsMarkAndNotThePhoneMark() {
        assertEquals(0, CloudThumbs.marksOf(onPhone = false, lost = false))
        assertEquals(CloudThumbs.MARK_PHONE, CloudThumbs.marksOf(onPhone = true, lost = false))
        assertEquals(CloudThumbs.MARK_LOST, CloudThumbs.marksOf(onPhone = false, lost = true))
        assertEquals(CloudThumbs.MARK_LOST, CloudThumbs.marksOf(onPhone = true, lost = true))
    }

    @Test
    fun theSizesOfThePlaceholderAndTheScale() {
        assertEquals(128, CloudThumbs.placeholderPx(512))
        assertEquals(96, CloudThumbs.placeholderPx(96))
        assertEquals(1, CloudThumbs.placeholderPx(0))
        assertEquals(0.5f, CloudThumbs.scale(640, 320), 0.0001f)
        assertEquals(1f, CloudThumbs.scale(200, 320), 0.0001f)
        assertEquals(1f, CloudThumbs.scale(0, 320), 0.0001f)
    }

    // ---- what is asked of the bucket

    /**
     * The viewer's loader follows the visit's rule; only the page whose own file the user allowed on mobile data asks for its poster over it too, so a
     * neighbouring poster is not loaded on mobile data by that page's tap. The picture is the same, so the key is too.
     */
    @Test
    fun aPicturesOwnMobileDataTapAsksWithItAndOnlyForIt() = runBlocking {
        val source = CountingSource(ThumbResult.None)
        CloudThumbs.fetch(base.copy(meteredOk = true), LaneGate(4), { true }, source, allowMetered = false)
        assertEquals(1, source.lastMetered.get())
        CloudThumbs.fetch(base, LaneGate(4), { true }, source, allowMetered = false)
        assertEquals("a neighbour: the loader's rule", 0, source.lastMetered.get())
        assertEquals(base.cacheKey, base.copy(meteredOk = true).cacheKey)
        val viewer = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/cloudlib/CloudViewer.kt" }.second)
        assertTrue("the viewer's loader takes no page's tap", viewer.contains("rememberCloudImageLoader(library.thumbs, allowMetered = false, epoch = 0, awake = awake)"))
        assertEquals("each poster carries its own page's tap", 2, Regex("""paper, ink, meteredOk = allow[,)]""").findAll(viewer).count())
    }

    @Test
    fun aRowWithNoThumbnailAsksNothing() = runBlocking {
        val source = CountingSource()
        val result = CloudThumbs.fetch(base.copy(hasThumb = false), LaneGate(4), { true }, source, false)
        assertSame(ThumbResult.None, result)
        assertEquals(0, source.calls.get())
    }

    @Test
    fun nothingIsFetchedWhileTheScreenIsOff() = runBlocking {
        val source = CountingSource()
        assertNull(CloudThumbs.fetch(base, LaneGate(4), { false }, source, false))
        assertEquals(0, source.calls.get())
    }

    @Test
    fun theBucketIsAskedForTheIdWithTheMobileDataChoice() = runBlocking {
        val jpeg = ThumbResult.Jpeg(byteArrayOf(1, 2))
        val source = CountingSource(jpeg)
        assertSame(jpeg, CloudThumbs.fetch(base, LaneGate(4), { true }, source, allowMetered = true))
        assertEquals(1, source.lastMetered.get())
        val refused = ThumbResult.Unavailable(OpenWhy.NEEDS_METERED)
        assertSame(refused, CloudThumbs.fetch(base, LaneGate(4), { true }, CountingSource(refused), allowMetered = false))
    }

    // ---- lanes: bounded, and a tile that scrolls away gives its place up

    private fun peakWith(lanes: Int, requests: Int): Int = runBlocking {
        val now = AtomicInteger()
        val peak = AtomicInteger()
        val source = CountingSource(ThumbResult.None) {
            val n = now.incrementAndGet()
            peak.accumulateAndGet(n, ::maxOf)
            delay(30)
            now.decrementAndGet()
        }
        val gate = LaneGate(lanes)
        withTimeout(10_000) { (1..requests).map { async(Dispatchers.Default) { CloudThumbs.fetch(base, gate, { true }, source, false) } }.awaitAll() }
        assertEquals(requests, source.calls.get())
        peak.get()
    }

    @Test
    fun atMostTheLanesAreAskedAtOnce() {
        assertEquals(4, peakWith(lanes = 4, requests = 16))
        assertEquals(2, peakWith(lanes = 2, requests = 12))
    }

    @Test
    fun aTileCancelledInLineNeverAsksAndLeavesTheLaneToTheNext() = runBlocking {
        val hold = CompletableDeferred<Unit>()
        val source = CountingSource(ThumbResult.None) { hold.await() }
        val gate = LaneGate(1)
        val first = async(Dispatchers.Default) { CloudThumbs.fetch(base, gate, { true }, source, false) }
        withTimeout(5_000) { while (source.calls.get() < 1) delay(5) }
        val waiting = launch(Dispatchers.Default, start = CoroutineStart.DEFAULT) { CloudThumbs.fetch(base.copy(id = testId(2)), gate, { true }, source, false) }
        delay(50)
        waiting.cancelAndJoin()
        assertEquals("the one in line was cancelled before it asked", 1, source.calls.get())
        val next = async(Dispatchers.Default) { CloudThumbs.fetch(base.copy(id = testId(3)), gate, { true }, source, false) }
        hold.complete(Unit)
        withTimeout(5_000) { first.await(); next.await() }
        assertEquals("the lane the cancelled tile never held went to the next one", 2, source.calls.get())
    }

    @Test
    fun aTileCancelledWhileAskingFreesItsLane() = runBlocking {
        val gate = LaneGate(1)
        val stuck = CompletableDeferred<Unit>()
        val slow = CountingSource(ThumbResult.None) { stuck.await() }
        val running = launch(Dispatchers.Default) { CloudThumbs.fetch(base, gate, { true }, slow, false) }
        withTimeout(5_000) { while (slow.calls.get() < 1) delay(5) }
        running.cancelAndJoin()
        val fast = CountingSource(ThumbResult.None)
        withTimeout(5_000) { CloudThumbs.fetch(base.copy(id = testId(2)), gate, { true }, fast, false) }
        assertEquals(1, fast.calls.get())
    }
}
