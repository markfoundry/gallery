package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.domain.MemoryFixtures.item
import com.markfoundry.gallery.domain.MemoryFixtures.ms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightsTest {
    private val t0 = ms(2026, 12, 19, 9)

    @Test
    fun aFavouriteBeatsASharperBiggerPhoto() {
        val fav = item(1, t0, favorite = true, width = 1600, height = 1200, size = 400_000)
        val big = item(2, t0, width = 8000, height = 6000, size = 24_000_000)
        assertTrue(Highlights.score(fav) > Highlights.score(big))
    }

    @Test
    fun resolutionCountsUntilTwelveMegapixels() {
        val small = item(1, t0, width = 1280, height = 960, size = 600_000)
        val mid = item(2, t0, width = 4000, height = 3000, size = 6_000_000)
        val huge = item(3, t0, width = 8000, height = 6000, size = 24_000_000)
        assertTrue(Highlights.score(mid) > Highlights.score(small))
        assertEquals(Highlights.score(mid), Highlights.score(huge), 1e-9)
    }

    @Test
    fun detailCountsAndHeifIsExpectedSmaller() {
        val flat = item(1, t0, size = 1_000_000)
        val detailed = item(2, t0, size = 6_000_000)
        assertTrue(Highlights.score(detailed) > Highlights.score(flat))
        val heif = item(3, t0, size = 3_000_000, mime = "image/heif")
        val jpeg = item(4, t0, size = 3_000_000)
        assertTrue("the same bytes mean more detail in HEIF", Highlights.score(heif) > Highlights.score(jpeg))
    }

    @Test
    fun panoramasVideosAndFileDatesScoreLower() {
        val normal = item(1, t0)
        assertTrue(Highlights.score(item(2, t0, width = 12000, height = 3000, size = 18_000_000)) < Highlights.score(normal))
        assertTrue(Highlights.score(item(3, t0, video = true)) < Highlights.score(normal))
        assertTrue(Highlights.score(item(4, t0, source = DateSource.MODIFIED)) < Highlights.score(normal))
        assertEquals("unknown size is not a crash", 0.1, Highlights.score(item(5, t0, width = 0, height = 0)), 1e-9)
    }

    @Test
    fun aBurstKeepsOnlyItsBestShot() {
        val burst = (0 until 5).map { item(10L + it, t0 + it * 400L, size = if (it == 3) 9_000_000 else 3_000_000) }
        val later = item(20, t0 + 60_000)
        val otherFolder = item(21, t0 + 500, bucket = "Edited")
        val kept = Highlights.dedupeBursts((burst + later + otherFolder).shuffled(kotlin.random.Random(1)))
        // The edited copy in another folder sits inside the burst's time but is not part of it.
        assertEquals(listOf(21L, 13L, 20L), kept.map { it.id })
        assertEquals(emptyList<Any>(), Highlights.dedupeBursts(emptyList()))
    }

    @Test
    fun picksAreSpreadOverTheWholeSpanNotBunchedOnTheBestDay() {
        // Day 1 is full of favourites; days 2 to 10 have plain photos.
        val items = (0 until 100).map { i ->
            val day = i / 10
            item(100L + i, ms(2026, 12, 1 + day, 9 + i % 10), favorite = day == 0)
        }
        val picks = Highlights.pick(items.shuffled(kotlin.random.Random(3)), 10)
        assertEquals(10, picks.size)
        assertEquals("one pick a day", (1..10).toList(), picks.map { java.time.Instant.ofEpochMilli(it.takenMs).atZone(MemoryFixtures.zone).dayOfMonth })
        assertEquals(picks.sortedWith(Memories.chronological), picks)
        assertEquals("deterministic", picks, Highlights.pick(items.reversed(), 10))
    }

    @Test
    fun picksFillEmptySlotsWithTheNextBestAndPreferPhotos() {
        // Everything happens at the two ends of the span: the middle slots are empty.
        val early = (0 until 6).map { item(1L + it, t0 + it * 60_000L) }
        val late = (0 until 6).map { item(10L + it, t0 + 86_400_000L * 3 + it * 60_000L, favorite = it == 5) }
        val picks = Highlights.pick(early + late, 6)
        assertEquals(6, picks.size)
        assertTrue(15L in picks.map { it.id })
        val videos = (0 until 4).map { item(30L + it, t0 + it * 3_600_000L, video = true, favorite = true) }
        val photos = (0 until 4).map { item(40L + it, t0 + it * 3_600_000L + 1_800_000L) }
        assertTrue("photos first when there are enough", Highlights.pick(videos + photos, 4).none { it.isVideo })
        assertEquals("all of them when asked for more", 8, Highlights.pick(videos + photos, 20).size)
        assertEquals(emptyList<Any>(), Highlights.pick(emptyList(), 5))
    }

    @Test
    fun theCoverIsTheChosenPhotoOrTheBestPhoto() {
        val video = item(1, t0, video = true, favorite = true)
        val photo = item(2, t0 + 1000)
        val better = item(3, t0 + 2000, favorite = true)
        assertEquals(3L, Highlights.cover(listOf(video, photo, better)).id)
        assertEquals("a photo over a favourite video", 2L, Highlights.cover(listOf(video, photo)).id)
        assertEquals(1L, Highlights.cover(listOf(video)).id)
        assertEquals(2L, Highlights.cover(listOf(video, photo, better), chosenId = 2).id)
        assertEquals(3L, Highlights.cover(listOf(video, photo, better), chosenId = 99).id)
        // Equal scores: the newer id, whatever the order.
        val a = item(7, t0)
        val b = item(8, t0)
        assertEquals(8L, Highlights.cover(listOf(a, b)).id)
        assertEquals(8L, Highlights.cover(listOf(b, a)).id)
    }
}
